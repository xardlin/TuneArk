package com.savewave.app.cast

import com.savewave.app.sync.LanSyncCrypto
import com.savewave.app.sync.LanSyncProtocol
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

interface CastMediaSource {
    val sizeBytes: Long
    val ext: String
    val mimeType: String
    fun streamTo(offset: Long, length: Long, out: BufferedOutputStream, isRunning: () -> Boolean)
}

class FileCastMediaSource(
    private val file: File,
    override val ext: String = file.extension.lowercase().ifBlank { "mp3" },
    override val mimeType: String = LanMediaStreamServer.mimeForExt(ext)
) : CastMediaSource {
    override val sizeBytes: Long get() = if (file.isFile) file.length() else 0L
    override fun streamTo(offset: Long, length: Long, out: BufferedOutputStream, isRunning: () -> Boolean) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buf = ByteArray(32 * 1024)
            var rem = length
            while (rem > 0L && isRunning()) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                rem -= n
            }
        }
    }
}

class StreamCastMediaSource(
    override val sizeBytes: Long,
    override val ext: String,
    override val mimeType: String = LanMediaStreamServer.mimeForExt(ext),
    private val opener: (offset: Long) -> InputStream?
) : CastMediaSource {
    override fun streamTo(offset: Long, length: Long, out: BufferedOutputStream, isRunning: () -> Boolean) {
        opener(offset)?.use { inp ->
            val buf = ByteArray(32 * 1024)
            var rem = length
            while (rem > 0L && isRunning()) {
                val n = inp.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                rem -= n
            }
        }
    }
}

class LanMediaStreamServer {
    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val streamPermits = Semaphore(4)

    private data class ActiveEntry(
        val token: String,
        val trackId: String,
        val source: CastMediaSource,
        val registeredAtMs: Long = System.currentTimeMillis()
    )

    private val currentEntry = AtomicReference<ActiveEntry?>(null)

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int = synchronized(lifecycleLock) {
        if (running.get() && listeningPort > 0) return listeningPort
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", 0))
        }
        val localPool = ThreadPoolExecutor(
            4, 8, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(16), ThreadPoolExecutor.AbortPolicy()
        )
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
                val peerIp = (client.inetAddress as? Inet4Address)?.hostAddress
                if (peerIp == null || (!LanSyncProtocol.isLanIpv4(peerIp) && peerIp != "127.0.0.1")) {
                    runCatching { client.close() }
                    continue
                }
                runCatching { client.soTimeout = 15_000 }
                activeSockets.add(client)
                try {
                    localPool.execute { handleClientSafe(client) }
                } catch (_: RejectedExecutionException) {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            }
        }, "TuneArkCastMediaHttp").apply {
            isDaemon = true
            start()
        }
        return ss.localPort
    }

    fun registerSingleTrack(lanIp: String, trackId: String, source: CastMediaSource): String? {
        if (!running.get() || listeningPort <= 0) start()
        if (source.sizeBytes <= 0L) return null
        val token = LanSyncCrypto.randomBytes(16).joinToString("") { "%02x".format(it) }
        val cleanId = trackId.replace(Regex("""[^A-Za-z0-9_-]"""), "_").ifBlank { "track" }.take(48)
        val cleanExt = source.ext.trim().lowercase().removePrefix(".").ifBlank { "mp3" }
        currentEntry.set(ActiveEntry(token = token, trackId = cleanId, source = source))
        return "http://$lanIp:$listeningPort/s/$token/$cleanId.$cleanExt"
    }

    fun clearSession() {
        currentEntry.set(null)
    }

    fun stop() = synchronized(lifecycleLock) {
        running.set(false)
        currentEntry.set(null)
        runCatching { serverSocket?.close() }
        serverSocket = null
        val t = acceptThread
        acceptThread = null
        if (t != null && t != Thread.currentThread()) runCatching { t.join(500L) }
        runCatching { pool?.shutdownNow() }
        pool = null
        activeSockets.toList().forEach { s -> runCatching { s.close() } }
        activeSockets.clear()
    }

    private fun handleClientSafe(socket: Socket) {
        var permitAcquired = false
        try {
            socket.soTimeout = 15_000
            val inp = BufferedInputStream(socket.getInputStream(), 8192)
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            val reqLine = readAsciiLine(inp) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) { writeSimpleError(out, 400, "Bad Request"); return }
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')
            var rangeHeader: String? = null
            while (true) {
                val h = readAsciiLine(inp) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Range:", ignoreCase = true)) rangeHeader = h.substringAfter(':').trim()
            }
            if (method != "GET" && method != "HEAD") { writeSimpleError(out, 405, "Method Not Allowed"); return }
            val segs = rawPath.trimStart('/').split('/')
            val entry = currentEntry.get()
            if (entry == null || segs.size != 3 || segs[0] != "s") { writeSimpleError(out, 404, "Not Found"); return }
            val tokenOk = MessageDigest.isEqual(segs[1].toByteArray(Charsets.UTF_8), entry.token.toByteArray(Charsets.UTF_8))
            if (!tokenOk) { writeSimpleError(out, 403, "Forbidden"); return }
            if (System.currentTimeMillis() - entry.registeredAtMs > SESSION_TTL_MS) {
                writeSimpleError(out, 410, "Session Expired"); return
            }
            val totalLen = entry.source.sizeBytes
            if (totalLen <= 0L) { writeSimpleError(out, 404, "Empty"); return }
            val mime = entry.source.mimeType
            val range = if (method == "GET") parseSingleRange(rangeHeader, totalLen) else RangeSpec.Full
            if (method == "GET") {
                if (!streamPermits.tryAcquire(2, TimeUnit.SECONDS)) {
                    writeSimpleError(out, 503, "Too Many Streams"); return
                }
                permitAcquired = true
            }
            when (range) {
                is RangeSpec.Unsatisfiable -> {
                    out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalLen\r\nAccept-Ranges: bytes\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
                is RangeSpec.Partial -> {
                    val len = range.end - range.start + 1L
                    out.write(("HTTP/1.1 206 Partial Content\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Range: bytes ${range.start}-${range.end}/$totalLen\r\nContent-Length: $len\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    if (method == "GET") entry.source.streamTo(range.start, len, out) { running.get() }
                    out.flush()
                }
                is RangeSpec.Full -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Length: $totalLen\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    if (method == "GET") entry.source.streamTo(0L, totalLen, out) { running.get() }
                    out.flush()
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (permitAcquired) streamPermits.release()
            activeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun writeSimpleError(out: BufferedOutputStream, code: Int, msg: String) {
        out.write("HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readAsciiLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var c = 0
        while (c < 8192) {
            val b = inp.read()
            if (b < 0) return if (c == 0) null else String(buf.toByteArray(), Charsets.US_ASCII)
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            c++
        }
        return String(buf.toByteArray(), Charsets.US_ASCII)
    }

    private sealed class RangeSpec {
        data object Full : RangeSpec()
        data class Partial(val start: Long, val end: Long) : RangeSpec()
        data object Unsatisfiable : RangeSpec()
    }

    companion object {
        private const val SESSION_TTL_MS = 12L * 3_600_000L

        private fun parseSingleRange(header: String?, totalLen: Long): RangeSpec {
            if (header.isNullOrBlank() || !header.startsWith("bytes=", ignoreCase = true)) return RangeSpec.Full
            val spec = header.substring(6).trim()
            if (spec.isBlank() || spec.contains(',')) return RangeSpec.Unsatisfiable
            val dash = spec.indexOf('-')
            if (dash < 0) return RangeSpec.Unsatisfiable
            val sp = spec.substring(0, dash).trim()
            val ep = spec.substring(dash + 1).trim()
            if (sp.isEmpty()) {
                val suffix = ep.toLongOrNull() ?: return RangeSpec.Unsatisfiable
                if (suffix <= 0L || totalLen <= 0L) return RangeSpec.Unsatisfiable
                return RangeSpec.Partial((totalLen - suffix).coerceAtLeast(0L), totalLen - 1L)
            }
            val start = sp.toLongOrNull() ?: return RangeSpec.Unsatisfiable
            if (start < 0L || start >= totalLen) return RangeSpec.Unsatisfiable
            val end = if (ep.isEmpty()) totalLen - 1L else (ep.toLongOrNull() ?: return RangeSpec.Unsatisfiable).also {
                if (it < start) return RangeSpec.Unsatisfiable
            }.let { minOf(it, totalLen - 1L) }
            return RangeSpec.Partial(start, end)
        }

        fun mimeForExt(ext: String): String = when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
    }
}
