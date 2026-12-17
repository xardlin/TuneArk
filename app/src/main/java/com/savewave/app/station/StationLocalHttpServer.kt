package com.savewave.app.station

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed class HttpRangeSpec {
    data object Full : HttpRangeSpec()
    data class Partial(val start: Long, val end: Long) : HttpRangeSpec()
    data object Unsatisfiable : HttpRangeSpec()
}

class StationLocalHttpServer(
    private val allowedDirs: List<File>,
    private val appContext: Context? = null
) {
    constructor(audioDir: File, appContext: Context? = null) : this(listOf(audioDir), appContext)

    private sealed class MediaSource {
        data class LocalFile(val file: File) : MediaSource()
        data class ContentUri(val uri: Uri, val sizeBytes: Long) : MediaSource()
    }

    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ThreadPoolExecutor? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activeTokenSources = ConcurrentHashMap<String, MediaSource>()

    val sessionSecret: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    val listeningPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int = synchronized(lifecycleLock) {
        if (running.get() && listeningPort > 0) return listeningPort
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", 0))
        }
        val localPool = ThreadPoolExecutor(
            4,
            8,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(16),
            ThreadPoolExecutor.AbortPolicy()
        )
        serverSocket = ss
        pool = localPool
        running.set(true)
        acceptThread = Thread({
            while (running.get() && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                if (!running.get() || localPool.isShutdown) {
                    runCatching { client.close() }
                    break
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
        }, "TuneArkStationHttp").apply {
            isDaemon = true
            start()
        }
        return ss.localPort
    }

    private fun isInsideAllowedDir(canonicalFile: File): Boolean =
        allowedDirs.any { dir ->
            val root = dir.canonicalFile
            canonicalFile.path.startsWith(root.path + File.separator)
        }

    fun registerTrack(trackKey: String, file: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (!canonicalFile.isFile || !isInsideAllowedDir(canonicalFile)) {
            return false
        }
        activeTokenSources[trackKey] = MediaSource.LocalFile(canonicalFile)
        return true
    }

    fun registerContentUri(trackKey: String, uri: Uri): Boolean {
        val ctx = appContext ?: return false
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return false
        val len = runCatching {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0L) afd.length else afd.parcelFileDescriptor.statSize
            } ?: -1L
        }.getOrDefault(-1L)
        if (len <= 0L) return false
        activeTokenSources[trackKey] = MediaSource.ContentUri(uri, len)
        return true
    }

    fun buildTrackUrl(lanIp: String, trackKey: String, ext: String): String {
        val cleanExt = ext.trim().lowercase().removePrefix(".").ifBlank { "mp3" }
        return "http://$lanIp:$listeningPort/t/$sessionSecret/$trackKey.$cleanExt"
    }

    fun stop() = synchronized(lifecycleLock) {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        val t = acceptThread
        acceptThread = null
        if (t != null && t != Thread.currentThread()) {
            runCatching { t.join(500L) }
        }
        runCatching { pool?.shutdownNow() }
        pool = null
        activeSockets.toList().forEach { s -> runCatching { s.close() } }
        activeSockets.clear()
        activeTokenSources.clear()
    }

    private fun handleClientSafe(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val inp = BufferedInputStream(socket.getInputStream(), 8192)
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            val reqLine = readAsciiLine(inp) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) {
                writeSimpleError(out, 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')
            var rangeHeader: String? = null
            while (true) {
                val h = readAsciiLine(inp) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = h.substringAfter(':').trim()
                }
            }
            if (method != "GET" && method != "HEAD") {
                writeSimpleError(out, 405, "Method Not Allowed")
                return
            }
            val segs = rawPath.trimStart('/').split('/')
            if (segs.size != 3 || segs[0] != "t") {
                writeSimpleError(out, 404, "Not Found")
                return
            }
            val secretOk = MessageDigest.isEqual(
                segs[1].toByteArray(Charsets.UTF_8),
                sessionSecret.toByteArray(Charsets.UTF_8)
            )
            if (!secretOk) {
                writeSimpleError(out, 403, "Forbidden")
                return
            }
            val trackKey = segs[2].substringBeforeLast('.')
            val source = activeTokenSources[trackKey]
            if (source == null) {
                writeSimpleError(out, 404, "Not Found")
                return
            }
            val totalLen = when (source) {
                is MediaSource.LocalFile -> {
                    val file = source.file
                    if (!file.isFile) {
                        writeSimpleError(out, 404, "Not Found")
                        return
                    }
                    if (!isInsideAllowedDir(file.canonicalFile)) {
                        writeSimpleError(out, 403, "Forbidden")
                        return
                    }
                    file.length()
                }
                is MediaSource.ContentUri -> source.sizeBytes
            }
            if (totalLen <= 0L) {
                writeSimpleError(out, 404, "Empty")
                return
            }
            val defaultExt = when (source) {
                is MediaSource.LocalFile -> source.file.extension
                is MediaSource.ContentUri -> "mp3"
            }
            val ext = segs[2].substringAfterLast('.', defaultExt).lowercase()
            val mime = mimeForExt(ext)
            val range = if (method == "GET") parseHttpRange(rangeHeader, totalLen) else HttpRangeSpec.Full
            when (range) {
                is HttpRangeSpec.Unsatisfiable -> {
                    val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */$totalLen\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.flush()
                }
                is HttpRangeSpec.Partial -> {
                    val sliceLen = range.end - range.start + 1L
                    val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: $mime\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Content-Range: bytes ${range.start}-${range.end}/$totalLen\r\n" +
                        "Content-Length: $sliceLen\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    if (method == "GET") streamSourceRange(source, range.start, sliceLen, out)
                    out.flush()
                }
                is HttpRangeSpec.Full -> {
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $mime\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Content-Length: $totalLen\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    if (method == "GET") streamSourceRange(source, 0L, totalLen, out)
                    out.flush()
                }
            }
        } catch (_: Throwable) {
        } finally {
            activeSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun streamSourceRange(source: MediaSource, offset: Long, length: Long, out: BufferedOutputStream) {
        when (source) {
            is MediaSource.LocalFile -> streamRange(source.file, offset, length, out)
            is MediaSource.ContentUri -> {
                val ctx = appContext ?: return
                ctx.contentResolver.openAssetFileDescriptor(source.uri, "r")?.use { afd ->
                    FileInputStream(afd.fileDescriptor).use { fis ->
                        val baseStart = if (afd.startOffset > 0L) afd.startOffset else 0L
                        fis.channel.position(baseStart + offset)
                        val buf = ByteArray(32 * 1024)
                        var remaining = length
                        while (remaining > 0L && running.get()) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = fis.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                }
            }
        }
    }

    private fun streamRange(file: File, offset: Long, length: Long, out: BufferedOutputStream) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buf = ByteArray(32 * 1024)
            var remaining = length
            while (remaining > 0L && running.get()) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val n = raf.read(buf, 0, toRead)
                if (n <= 0) break
                out.write(buf, 0, n)
                remaining -= n
            }
        }
    }

    private fun writeSimpleError(out: BufferedOutputStream, code: Int, msg: String) {
        val hdr = "HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readAsciiLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var count = 0
        while (count < 8192) {
            val b = inp.read()
            if (b < 0) return if (count == 0) null else String(buf.toByteArray(), Charsets.US_ASCII)
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            count++
        }
        return String(buf.toByteArray(), Charsets.US_ASCII)
    }

    companion object {
        fun parseHttpRange(header: String?, totalLen: Long): HttpRangeSpec {
            if (header.isNullOrBlank()) return HttpRangeSpec.Full
            if (!header.startsWith("bytes=", ignoreCase = true)) return HttpRangeSpec.Full
            val spec = header.substring(6).trim()
            if (spec.isBlank() || spec.contains(',')) return HttpRangeSpec.Unsatisfiable
            val dashIdx = spec.indexOf('-')
            if (dashIdx < 0) return HttpRangeSpec.Unsatisfiable
            val startPart = spec.substring(0, dashIdx).trim()
            val endPart = spec.substring(dashIdx + 1).trim()
            if (startPart.isEmpty()) {
                val suffix = endPart.toLongOrNull() ?: return HttpRangeSpec.Unsatisfiable
                if (suffix <= 0L || totalLen <= 0L) return HttpRangeSpec.Unsatisfiable
                val start = (totalLen - suffix).coerceAtLeast(0L)
                return HttpRangeSpec.Partial(start, totalLen - 1L)
            }
            val start = startPart.toLongOrNull() ?: return HttpRangeSpec.Unsatisfiable
            if (start < 0L || start >= totalLen) return HttpRangeSpec.Unsatisfiable
            val end = if (endPart.isEmpty()) {
                totalLen - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return HttpRangeSpec.Unsatisfiable
                if (parsedEnd < start) return HttpRangeSpec.Unsatisfiable
                minOf(parsedEnd, totalLen - 1L)
            }
            return HttpRangeSpec.Partial(start, end)
        }

        fun mimeForExt(ext: String): String = when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            else -> "application/octet-stream"
        }
    }
}
