package com.savewave.app.remote

import com.savewave.app.player.PlaybackEngineState
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanSyncCrypto
import com.savewave.app.sync.LanSyncProtocol
import com.savewave.app.time.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class RemoteTrackDto(
    val id: String,
    val artist: String,
    val title: String,
    val durationSec: Long
)

@Serializable
data class RemoteStateDto(
    val currentTrackId: String? = null,
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

@Serializable
internal data class RemoteLoginReq(val pin: String = "")

@Serializable
internal data class RemoteControlReq(val action: String = "", val trackId: String? = null)

data class LanWebRemoteStatus(
    val running: Boolean = false,
    val url: String = "",
    val pin: String = "",
    val lockedOut: Boolean = false
)

/**
 * Pure-JVM LAN Web Remote & browser player server (for iPhone/iPad/desktop browsers on same Wi-Fi).
 * Hardened with Host-header DNS-rebinding defense, Origin CSRF check, 6-digit PIN + 5-attempt lockout,
 * HttpOnly SameSite=Strict session cookies, and DB-only track streaming with Range 206 support.
 */
class LanWebRemoteServer(
    private val stateProvider: () -> PlaybackEngineState,
    private val tracksProvider: () -> List<RemoteTrackDto>,
    private val trackFileProvider: (String) -> File?,
    private val allowedRootsProvider: () -> List<File>,
    private val onControlCommand: (action: String, trackId: String?) -> Unit,
    private val clock: Clock = Clock.System,
    private val onStatusChanged: ((LanWebRemoteStatus) -> Unit)? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val sessions = ConcurrentHashMap<String, Long>()
    private val ipFailures = ConcurrentHashMap<String, Int>()
    private val globalFailures = AtomicInteger(0)

    @Volatile
    private var currentPin: String = ""
    @Volatile
    private var pinExpiresAtMs: Long = 0L
    @Volatile
    private var advertisedIp: String? = null

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun currentStatus(): LanWebRemoteStatus {
        val port = listeningPort
        val ip = advertisedIp
        val url = if (running.get() && port > 0 && ip != null) "http://$ip:$port" else ""
        return LanWebRemoteStatus(
            running = running.get() && port > 0,
            url = url,
            pin = currentPin,
            lockedOut = globalFailures.get() >= MAX_FAILS
        )
    }

    fun start(): LanWebRemoteStatus = synchronized(lock) {
        if (running.get() && listeningPort > 0) return currentStatus()
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", 0))
        }
        val localPool = ThreadPoolExecutor(
            3,
            8,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(16),
            ThreadPoolExecutor.AbortPolicy()
        )
        advertisedIp = LanDiscovery.findLocalLanIpv4() ?: "127.0.0.1"
        currentPin = LanSyncCrypto.generatePin6()
        pinExpiresAtMs = clock.nowMs() + PIN_TTL_MS
        globalFailures.set(0)
        ipFailures.clear()
        sessions.clear()
        serverSocket = ss
        pool = localPool
        running.set(true)
        acceptThread = Thread({
            while (running.get() && !ss.isClosed) {
                val client = try { ss.accept() } catch (_: Throwable) { break }
                if (!running.get() || localPool.isShutdown) {
                    runCatching { client.close() }
                    break
                }
                runCatching { client.soTimeout = 15_000 }
                activeSockets.add(client)
                try {
                    localPool.execute { handleClient(client) }
                } catch (_: RejectedExecutionException) {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }, "TuneArkWebRemote").apply {
            isDaemon = true
            start()
        }
        return currentStatus().also { onStatusChanged?.invoke(it) }
    }

    fun stop() = synchronized(lock) {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        val t = acceptThread
        acceptThread = null
        if (t != null && t != Thread.currentThread()) runCatching { t.join(500L) }
        runCatching { pool?.shutdownNow() }
        pool = null
        activeSockets.toList().forEach { s -> runCatching { s.close() } }
        activeSockets.clear()
        sessions.clear()
        currentPin = ""
        onStatusChanged?.invoke(currentStatus())
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val inp = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            val reqLine = readAsciiLine(inp, 2048) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) {
                writeText(out, 400, "Bad Request", "Bad Request")
                return
            }
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')
            val headers = LinkedHashMap<String, String>()
            while (headers.size < 48) {
                val h = readAsciiLine(inp, 4096) ?: break
                if (h.isEmpty()) break
                val colon = h.indexOf(':')
                if (colon > 0) {
                    headers[h.substring(0, colon).trim().lowercase()] = h.substring(colon + 1).trim()
                }
            }

            if (!isAllowedHostHeader(headers["host"])) {
                writeText(out, 403, "Forbidden", "Invalid Host")
                return
            }
            if (method == "POST" && !isAllowedOriginHeader(headers["origin"])) {
                writeText(out, 403, "Forbidden", "Invalid Origin")
                return
            }

            when {
                method == "GET" && rawPath == "/" -> {
                    val bytes = LanWebRemoteHtml.PAGE.toByteArray(Charsets.UTF_8)
                    writeBytes(out, 200, "OK", "text/html; charset=utf-8", bytes)
                }
                method == "POST" && rawPath == "/api/login" -> handleLogin(socket, inp, headers, out)
                else -> {
                    val sid = extractSessionCookie(headers["cookie"])
                    if (!isSessionValid(sid)) {
                        writeText(out, 401, "Unauthorized", "Unauthorized")
                        return
                    }
                    when {
                        method == "GET" && rawPath == "/api/state" -> {
                            val st = stateProvider()
                            val dto = RemoteStateDto(st.currentTrackId, st.title, st.artist, st.isPlaying, st.positionMs, st.durationMs)
                            writeText(out, 200, "OK", json.encodeToString(dto), "application/json; charset=utf-8")
                        }
                        method == "GET" && rawPath == "/api/tracks" -> {
                            val body = json.encodeToString(tracksProvider())
                            writeText(out, 200, "OK", body, "application/json; charset=utf-8")
                        }
                        method == "POST" && rawPath == "/api/control" -> handleControl(inp, headers, out)
                        (method == "GET" || method == "HEAD") && rawPath.startsWith("/api/stream/") -> {
                            val trackId = java.net.URLDecoder.decode(rawPath.removePrefix("/api/stream/"), "UTF-8")
                            handleStream(method, trackId, headers["range"], out)
                        }
                        else -> writeText(out, 404, "Not Found", "Not Found")
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            activeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun handleLogin(socket: Socket, inp: BufferedInputStream, headers: Map<String, String>, out: BufferedOutputStream) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        if (globalFailures.get() >= MAX_FAILS || (ipFailures[remoteIp] ?: 0) >= MAX_FAILS || clock.nowMs() > pinExpiresAtMs) {
            writeText(out, 429, "Too Many Requests", "PIN истёк или заблокирован")
            return
        }
        val body = readBodyBounded(inp, headers["content-length"], 1024) ?: run {
            writeText(out, 400, "Bad Request", "Invalid body")
            return
        }
        val pinAttempt = runCatching { json.decodeFromString<RemoteLoginReq>(body).pin.trim() }.getOrDefault("")
        val expected = currentPin
        val ok = expected.length == 6 && pinAttempt.length == 6 &&
            MessageDigest.isEqual(pinAttempt.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
        if (!ok) {
            globalFailures.incrementAndGet()
            ipFailures[remoteIp] = (ipFailures[remoteIp] ?: 0) + 1
            onStatusChanged?.invoke(currentStatus())
            writeText(out, 401, "Unauthorized", "Неверный PIN")
            return
        }
        val token = LanSyncCrypto.randomBytes(24).joinToString("") { "%02x".format(it) }
        sessions[token] = clock.nowMs() + SESSION_TTL_MS
        val hdr = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Set-Cookie: $COOKIE_NAME=$token; HttpOnly; SameSite=Strict; Path=/\r\n" +
            "Content-Length: 11\r\n" +
            "Connection: close\r\n\r\n{\"ok\":true}"
        out.write(hdr.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun handleControl(inp: BufferedInputStream, headers: Map<String, String>, out: BufferedOutputStream) {
        val body = readBodyBounded(inp, headers["content-length"], 2048) ?: run {
            writeText(out, 400, "Bad Request", "Invalid body")
            return
        }
        val cmd = runCatching { json.decodeFromString<RemoteControlReq>(body) }.getOrNull() ?: run {
            writeText(out, 400, "Bad Request", "Invalid JSON")
            return
        }
        onControlCommand(cmd.action, cmd.trackId)
        writeText(out, 200, "OK", "{\"ok\":true}", "application/json; charset=utf-8")
    }

    private fun handleStream(method: String, trackId: String, rangeHeader: String?, out: BufferedOutputStream) {
        val file = trackFileProvider(trackId)
        val canonical = runCatching { file?.canonicalFile }.getOrNull()
        val roots = allowedRootsProvider().mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        val inside = canonical != null && canonical.isFile &&
            roots.any { r -> canonical.path.startsWith(r.path + File.separator) }
        val ext = canonical?.extension?.lowercase().orEmpty()
        if (!inside || ext !in LanSyncProtocol.ALLOWED_SYNC_EXTS) {
            writeText(out, 404, "Not Found", "Track not found")
            return
        }
        val totalLen = canonical!!.length()
        if (totalLen <= 0L) {
            writeText(out, 404, "Not Found", "Empty")
            return
        }
        val mime = when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            else -> "audio/wav"
        }
        val range = if (method == "GET") parseSingleRange(rangeHeader, totalLen) else RemoteRangeSpec.Full
        when (range) {
            is RemoteRangeSpec.Unsatisfiable -> {
                val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalLen\r\nAccept-Ranges: bytes\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            is RemoteRangeSpec.Partial -> {
                val len = range.end - range.start + 1L
                val hdr = "HTTP/1.1 206 Partial Content\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Range: bytes ${range.start}-${range.end}/$totalLen\r\nContent-Length: $len\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (method == "GET") streamFileRange(canonical, range.start, len, out)
                out.flush()
            }
            is RemoteRangeSpec.Full -> {
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Length: $totalLen\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (method == "GET") streamFileRange(canonical, 0L, totalLen, out)
                out.flush()
            }
        }
    }

    private sealed class RemoteRangeSpec {
        data object Full : RemoteRangeSpec()
        data class Partial(val start: Long, val end: Long) : RemoteRangeSpec()
        data object Unsatisfiable : RemoteRangeSpec()
    }

    private fun parseSingleRange(header: String?, totalLen: Long): RemoteRangeSpec {
        if (header.isNullOrBlank()) return RemoteRangeSpec.Full
        val clean = header.trim()
        if (!clean.startsWith("bytes=", ignoreCase = true)) return RemoteRangeSpec.Unsatisfiable
        val spec = clean.substring(6).trim()
        if (spec.contains(',')) return RemoteRangeSpec.Unsatisfiable
        val dash = spec.indexOf('-')
        if (dash < 0) return RemoteRangeSpec.Unsatisfiable
        val sPart = spec.substring(0, dash).trim()
        val ePart = spec.substring(dash + 1).trim()
        if (sPart.isEmpty()) {
            val suffix = ePart.toLongOrNull() ?: return RemoteRangeSpec.Unsatisfiable
            if (suffix <= 0L) return RemoteRangeSpec.Unsatisfiable
            val start = (totalLen - suffix).coerceAtLeast(0L)
            return RemoteRangeSpec.Partial(start, totalLen - 1L)
        }
        val start = sPart.toLongOrNull() ?: return RemoteRangeSpec.Unsatisfiable
        if (start < 0L || start >= totalLen) return RemoteRangeSpec.Unsatisfiable
        val end = if (ePart.isEmpty()) totalLen - 1L else (ePart.toLongOrNull() ?: return RemoteRangeSpec.Unsatisfiable).coerceAtMost(totalLen - 1L)
        return if (end < start) RemoteRangeSpec.Unsatisfiable else RemoteRangeSpec.Partial(start, end)
    }

    private fun streamFileRange(file: File, offset: Long, length: Long, out: BufferedOutputStream) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buf = ByteArray(32 * 1024)
            var rem = length
            while (rem > 0L) {
                val toRead = minOf(buf.size.toLong(), rem).toInt()
                val r = raf.read(buf, 0, toRead)
                if (r <= 0) break
                out.write(buf, 0, r)
                rem -= r
            }
        }
    }

    private fun isAllowedHostHeader(hostHeader: String?): Boolean {
        val h = hostHeader?.trim()?.lowercase() ?: return false
        val port = listeningPort
        if (port <= 0) return false
        val allowed = setOf("127.0.0.1:$port", "localhost:$port") +
            (advertisedIp?.let { setOf("$it:$port") } ?: emptySet())
        return h in allowed
    }

    private fun isAllowedOriginHeader(originHeader: String?): Boolean {
        if (originHeader.isNullOrBlank()) return true
        val clean = originHeader.trim().lowercase()
        val hostPort = clean.removePrefix("http://").substringBefore('/')
        return isAllowedHostHeader(hostPort)
    }

    private fun extractSessionCookie(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE_NAME=") }
            ?.substringAfter('=')
    }

    private fun isSessionValid(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        val exp = sessions[token] ?: return false
        if (clock.nowMs() > exp) {
            sessions.remove(token)
            return false
        }
        return true
    }

    private fun readAsciiLine(inp: BufferedInputStream, maxLen: Int): String? {
        val sb = StringBuilder()
        while (sb.length < maxLen) {
            val b = inp.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readBodyBounded(inp: BufferedInputStream, lenHdr: String?, maxBytes: Int): String? {
        val len = lenHdr?.trim()?.toIntOrNull() ?: return null
        if (len !in 1..maxBytes) return null
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = inp.read(buf, off, len - off)
            if (r <= 0) return null
            off += r
        }
        return buf.toString(Charsets.UTF_8)
    }

    private fun writeText(out: BufferedOutputStream, code: Int, reason: String, body: String, mime: String = "text/plain; charset=utf-8") {
        writeBytes(out, code, reason, mime, body.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytes(out: BufferedOutputStream, code: Int, reason: String, mime: String, bytes: ByteArray) {
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    companion object {
        private const val COOKIE_NAME = "ta_remote"
        private const val MAX_FAILS = 5
        private const val PIN_TTL_MS = 10 * 60_000L
        private const val SESSION_TTL_MS = 12 * 60 * 60_000L
    }
}
