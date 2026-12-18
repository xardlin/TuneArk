package com.savewave.desktop.media

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.savewave.app.data.AtomicFiles
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.media.LyricLine
import com.savewave.app.media.LrcParser
import com.savewave.app.model.TrackItem
import com.savewave.app.network.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.id3.AbstractID3v2Frame
import org.jaudiotagger.tag.id3.framebody.FrameBodyUSLT
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

data class DesktopArtworkData(
    val bitmap: ImageBitmap,
    val accentPrimary: Color,
    val accentSecondary: Color
)

@Serializable
data class DesktopCachedLyrics(
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
    val notFound: Boolean = false
)

data class DesktopLyricsResult(
    val syncedLines: List<LyricLine> = emptyList(),
    val plainText: String? = null
)

/**
 * Pure-JVM cover art & synced LRC lyrics repository for Desktop.
 * Enforces pixel-bomb dimension guards, streaming byte caps, SSRF redirect checks, and bounded caches.
 */
class DesktopArtworkAndLyrics(
    dataDir: File,
    baseHttp: OkHttpClient = defaultHttpClient()
) {
    private val coversDir = File(dataDir, "covers").apply { mkdirs() }
    private val lyricsDir = File(dataDir, "lyrics").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }
    private val http: OkHttpClient = baseHttp.newBuilder()
        .dns(UrlSafety.publicOnlyDns)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val decodeExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "TuneArkDesktopMedia").apply { isDaemon = true }
    }
    private val mediaDispatcher: CoroutineDispatcher = decodeExecutor.asCoroutineDispatcher()
    private val artworkGate = Semaphore(4)

    private val memLock = Any()
    private val artLru = object : LinkedHashMap<String, DesktopArtworkData>(36, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DesktopArtworkData>?): Boolean = size > MAX_LRU_ITEMS
    }

    suspend fun loadArtwork(track: TrackItem): DesktopArtworkData? = withContext(Dispatchers.IO) {
        val lp = track.localPath?.takeIf { it.isNotBlank() }
        val url = track.coverUrl?.trim()?.takeIf { UrlSafety.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
        val cacheKey = "${track.id}|${lp.orEmpty()}|${url.orEmpty()}"
        synchronized(memLock) { artLru[cacheKey] }?.let { return@withContext it }

        artworkGate.withPermit {
            synchronized(memLock) { artLru[cacheKey] }?.let { return@withPermit it }
            var rawImageBytes: ByteArray? = null
            var cachedUrlFile: File? = null
            if (lp != null) {
                val f = File(lp)
                if (f.isFile) {
                    rawImageBytes = withTimeoutOrNull(4_000L) { readEmbeddedArtBytesBounded(f) }
                }
            }
            if (rawImageBytes == null && url != null) {
                val imgFile = fetchCoverToCache(url)
                if (imgFile != null && imgFile.isFile) {
                    rawImageBytes = runCatching { if (imgFile.length() <= MAX_EMBEDDED_BYTES) imgFile.readBytes() else null }.getOrNull()
                    cachedUrlFile = imgFile
                }
            }
            val bytes = rawImageBytes ?: return@withPermit null
            val decoded = withTimeoutOrNull(4_000L) { withContext(mediaDispatcher) { decodeBoundedImage(bytes) } }
            if (decoded != null) {
                synchronized(memLock) { artLru[cacheKey] = decoded }
            } else if (cachedUrlFile != null) {
                runCatching { cachedUrlFile.delete() }
                if (url != null) writeNegativeCoverMarker(url)
            }
            decoded
        }
    }

    internal fun readEmbeddedArtBytesBounded(audioFile: File): ByteArray? = runCatching {
        val af = AudioFileIO.read(audioFile)
        val art = af.tag?.firstArtwork ?: return@runCatching null
        val bytes = art.binaryData ?: return@runCatching null
        if (bytes.isEmpty() || bytes.size > MAX_EMBEDDED_BYTES) null else bytes
    }.getOrNull()

    internal fun decodeBoundedImage(rawBytes: ByteArray): DesktopArtworkData? {
        if (rawBytes.isEmpty() || rawBytes.size > MAX_EMBEDDED_BYTES) return null
        return runCatching {
            val src = decodeSubsampledBufferedImage(rawBytes) ?: return@runCatching null
            val scaled = try {
                downscaleImage(src, TARGET_MAX_PX)
            } finally {
                src.flush()
            }
            val (pCol, sCol) = extractAccentPair(scaled)
            val bmp = try {
                scaled.toComposeImageBitmap()
            } finally {
                scaled.flush()
            }
            DesktopArtworkData(bmp, pCol, sCol)
        }.getOrNull()
    }

    private fun decodeSubsampledBufferedImage(rawBytes: ByteArray): BufferedImage? {
        val mciis = MemoryCacheImageInputStream(ByteArrayInputStream(rawBytes))
        return try {
            val readers = ImageIO.getImageReaders(mciis)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.input = mciis
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                if (w !in 1..MAX_IMAGE_DIM || h !in 1..MAX_IMAGE_DIM) return null
                if (w.toLong() * h.toLong() > MAX_IMAGE_PIXELS) return null
                val param = reader.defaultReadParam
                var sub = 1
                val maxDim = maxOf(w, h)
                while (maxDim / sub > TARGET_MAX_PX * 2) sub *= 2
                if (sub > 1) param.setSourceSubsampling(sub, sub, 0, 0)
                reader.read(0, param)
            } finally {
                reader.dispose()
            }
        } finally {
            runCatching { mciis.close() }
        }
    }

    private fun downscaleImage(src: BufferedImage, maxPx: Int): BufferedImage {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val scale = if (maxOf(w, h) > maxPx) maxPx.toDouble() / maxOf(w, h).toDouble() else 1.0
        val tw = (w * scale).toInt().coerceAtLeast(1)
        val th = (h * scale).toInt().coerceAtLeast(1)
        val out = BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, 0, 0, tw, th, null)
        } finally {
            g.dispose()
        }
        return out
    }

    private fun extractAccentPair(img: BufferedImage): Pair<Color, Color> {
        val sample = downscaleImage(img, 24)
        var r1 = 0L; var g1 = 0L; var b1 = 0L; var c1 = 0L
        var r2 = 0L; var g2 = 0L; var b2 = 0L; var c2 = 0L
        try {
            for (y in 0 until sample.height) {
                for (x in 0 until sample.width) {
                    val argb = sample.getRGB(x, y)
                    val a = (argb ushr 24) and 0xFF
                    if (a < 180) continue
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    val maxC = maxOf(r, maxOf(g, b))
                    val minC = minOf(r, minOf(g, b))
                    if (maxC < 40 || (minC > 220)) continue
                    if (y < sample.height / 2) {
                        r1 += r; g1 += g; b1 += b; c1++
                    } else {
                        r2 += r; g2 += g; b2 += b; c2++
                    }
                }
            }
        } finally {
            sample.flush()
        }
        val first = if (c1 > 0) Color((r1 / c1).toInt(), (g1 / c1).toInt(), (b1 / c1).toInt()) else Color(0xFF7C3AED)
        val second = if (c2 > 0) Color((r2 / c2).toInt(), (g2 / c2).toInt(), (b2 / c2).toInt()) else Color(0xFF06B6D4)
        return first to second
    }

    private fun fetchCoverToCache(initialUrl: String): File? {
        val key = sha256(initialUrl)
        val target = File(coversDir, "$key.img")
        if (target.isFile && target.length() in 64..MAX_COVER_DOWNLOAD_BYTES.toLong()) return target
        val failMarker = File(coversDir, "$key.fail")
        if (failMarker.isFile && System.currentTimeMillis() - failMarker.lastModified() < NEGATIVE_CACHE_TTL_MS) return null
        if (failMarker.isFile) runCatching { failMarker.delete() }
        var cur = initialUrl
        for (hop in 0..2) {
            if (!UrlSafety.isSafePublicHttpsUrl(cur, vkHostsOnly = false)) return null
            val req = Request.Builder().url(cur).header("User-Agent", "TuneArk/1.2").build()
            val nextRedirect = runCatching {
                http.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: return@use null
                        return@use resp.request.url.resolve(loc)?.toString()
                    }
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body ?: return@use null
                    if (body.contentLength() > MAX_COVER_DOWNLOAD_BYTES) return@use null
                    val tmp = File.createTempFile("cov_", ".tmp", coversDir)
                    var written = 0L
                    var ok = false
                    try {
                        FileOutputStream(tmp).use { fos ->
                            body.byteStream().use { inp ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val n = inp.read(buf)
                                    if (n < 0) break
                                    if (n == 0) continue
                                    written += n
                                    if (written > MAX_COVER_DOWNLOAD_BYTES) error("Cover exceeds 2 MB")
                                    fos.write(buf, 0, n)
                                }
                            }
                        }
                        if (written >= 64L) {
                            AtomicFiles.moveReplacing(tmp, target)
                            ok = true
                        }
                    } finally {
                        if (!ok) runCatching { tmp.delete() }
                    }
                    null
                }
            }.getOrNull()
            if (target.isFile && target.length() >= 64L) {
                pruneCoverDiskCache()
                return target
            }
            if (nextRedirect.isNullOrBlank()) break
            cur = nextRedirect
        }
        writeNegativeCoverMarker(initialUrl)
        return null
    }

    private fun writeNegativeCoverMarker(url: String) {
        runCatching {
            val marker = File(coversDir, "${sha256(url)}.fail")
            if (!marker.isFile) marker.writeText("0") else marker.setLastModified(System.currentTimeMillis())
        }
    }

    private fun pruneCoverDiskCache() {
        runCatching {
            val files = coversDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }.orEmpty()
            var total = files.sumOf { it.length() }
            if (total <= MAX_DISK_CACHE_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_DISK_CACHE_BYTES * 3 / 4) break
                val sz = f.length()
                if (f.delete()) total -= sz
            }
        }
    }
    suspend fun loadLyrics(track: TrackItem): DesktopLyricsResult = withContext(mediaDispatcher) {
        val lp = track.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }
        // 1. Embedded tags
        if (lp != null) {
            readEmbeddedLyrics(lp)?.let { raw ->
                return@withContext rawToLyricsResult(raw)
            }
            // 2. Sidecar .lrc
            val sidecar = File(lp.parentFile, lp.nameWithoutExtension + ".lrc")
            if (sidecar.isFile && sidecar.length() in 1..MAX_LYRICS_BYTES) {
                val txt = runCatching { sidecar.readText(Charsets.UTF_8).trim() }.getOrNull()
                if (!txt.isNullOrBlank()) return@withContext rawToLyricsResult(txt)
            }
        }
        // 3. Disk cache / lrclib.net fallback
        val cleanArtist = TrackMatcher.normalize(track.artist)
        val cleanTitle = TrackMatcher.normalize(track.title)
        if (cleanArtist.isBlank() || cleanTitle.isBlank()) return@withContext DesktopLyricsResult()
        val key = sha256("$cleanArtist|$cleanTitle")
        val cacheFile = File(lyricsDir, "$key.json")
        if (cacheFile.isFile) {
            val cached = runCatching { json.decodeFromString<DesktopCachedLyrics>(cacheFile.readText(Charsets.UTF_8)) }.getOrNull()
            if (cached != null) {
                if (cached.notFound) return@withContext DesktopLyricsResult()
                cached.syncedLyrics?.takeIf { it.isNotBlank() }?.let { return@withContext DesktopLyricsResult(LrcParser.parse(it), cached.plainLyrics) }
                cached.plainLyrics?.takeIf { it.isNotBlank() }?.let { return@withContext DesktopLyricsResult(emptyList(), it) }
            }
        }
        val remote = fetchFromLrcLib(track.artist, track.title, track.albumName, track.durationSec)
        val toStore = remote ?: DesktopCachedLyrics(notFound = true)
        runCatching { AtomicFiles.writeTextAtomic(cacheFile, json.encodeToString(toStore)) }
        if (remote == null) return@withContext DesktopLyricsResult()
        remote.syncedLyrics?.takeIf { it.isNotBlank() }?.let { DesktopLyricsResult(LrcParser.parse(it), remote.plainLyrics) }
            ?: DesktopLyricsResult(emptyList(), remote.plainLyrics)
    }

    private fun rawToLyricsResult(raw: String): DesktopLyricsResult =
        if (LrcParser.isSynced(raw)) DesktopLyricsResult(LrcParser.parse(raw), raw)
        else DesktopLyricsResult(emptyList(), raw)

    private fun readEmbeddedLyrics(file: File): String? = runCatching {
        val tag = AudioFileIO.read(file).tag ?: return@runCatching null
        val std = runCatching { tag.getFirst(FieldKey.LYRICS) }.getOrNull()?.trim()
        if (!std.isNullOrBlank()) return@runCatching std
        val it = tag.fields
        while (it.hasNext()) {
            val f = it.next()
            if (f is AbstractID3v2Frame && f.body is FrameBodyUSLT) {
                val txt = (f.body as FrameBodyUSLT).lyric?.trim()
                if (!txt.isNullOrBlank()) return@runCatching txt
            }
        }
        null
    }.getOrNull()

    private fun fetchFromLrcLib(artist: String, title: String, album: String?, durationSec: Long): DesktopCachedLyrics? {
        try {
            val url = "https://lrclib.net/api/get".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("artist_name", artist.trim())
                .addQueryParameter("track_name", title.trim())
                .apply {
                    if (!album.isNullOrBlank()) addQueryParameter("album_name", album.trim())
                    if (durationSec > 0L) addQueryParameter("duration", durationSec.toString())
                }.build()
            val raw = executeJsonGetBounded(url.toString())
            if (raw != null) {
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (obj != null) {
                    val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    if (plain != null || synced != null) return DesktopCachedLyrics(plain, synced)
                }
            }
            val searchUrl = "https://lrclib.net/api/search".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("q", "${artist.trim()} ${title.trim()}")
                .build()
            val sRaw = executeJsonGetBounded(searchUrl.toString()) ?: return null
            val arr = runCatching { json.parseToJsonElement(sRaw).jsonArray }.getOrNull() ?: return null
            for (el in arr) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val dur = obj["duration"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
                if (durationSec > 0L && dur > 0L && kotlin.math.abs(dur - durationSec) > 3L) continue
                val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                if (synced != null || plain != null) return DesktopCachedLyrics(plain, synced)
            }
            return null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return null
        }
    }

    private fun executeJsonGetBounded(url: String): String? {
        if (!UrlSafety.isSafePublicHttpsUrl(url, vkHostsOnly = false)) return null
        val req = Request.Builder().url(url).header("User-Agent", "TuneArk/1.2").header("Accept", "application/json").build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body ?: return@use null
            if (body.contentLength() > MAX_LYRICS_BYTES) return@use null
            val bytes = body.byteStream().readNBytes(MAX_LYRICS_BYTES + 1)
            if (bytes.size > MAX_LYRICS_BYTES) null else bytes.toString(Charsets.UTF_8)
        }
    }

    /**
     * Returns a local PNG/JPG file path for OS media widgets (Windows SMTC / Linux MPRIS2)
     * and tag embedding. Extracts embedded cover to coversDir cache if needed.
     */
    suspend fun resolveArtworkCacheFile(track: TrackItem): File? = withContext(Dispatchers.IO) {
        val lp = track.localPath?.takeIf { it.isNotBlank() }
        if (lp != null) {
            val audioFile = File(lp)
            if (audioFile.isFile) {
                val embedded = withTimeoutOrNull(3_000L) { readEmbeddedArtBytesBounded(audioFile) }
                if (embedded != null && embedded.isNotEmpty()) {
                    val out = File(coversDir, "emb_${sha256(audioFile.absolutePath + "|" + audioFile.lastModified())}.jpg")
                    if (out.isFile && out.length() >= 64L) return@withContext out
                    val jpg = withContext(mediaDispatcher) { transcodeToBoundedJpeg(embedded, TARGET_MAX_PX) }
                    if (jpg != null) {
                        runCatching { AtomicFiles.writeBytesAtomic(out, jpg) }
                        if (out.isFile && out.length() >= 64L) {
                            pruneCoverDiskCache()
                            return@withContext out
                        }
                    }
                }
            }
        }
        val url = track.coverUrl?.trim()?.takeIf { UrlSafety.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
            ?: return@withContext null
        val cached = fetchCoverToCache(url) ?: return@withContext null
        val jpgFile = File(coversDir, "${sha256(url)}.jpg")
        if (jpgFile.isFile && jpgFile.length() >= 64L) return@withContext jpgFile
        val raw = runCatching { if (cached.length() <= MAX_EMBEDDED_BYTES) cached.readBytes() else null }.getOrNull()
            ?: return@withContext null
        val jpg = withContext(mediaDispatcher) { transcodeToBoundedJpeg(raw, TARGET_MAX_PX) } ?: return@withContext null
        runCatching { AtomicFiles.writeBytesAtomic(jpgFile, jpg) }
        if (jpgFile.isFile && jpgFile.length() >= 64L) jpgFile else null
    }

    suspend fun loadCoverJpegBytes(track: TrackItem, maxPx: Int = 500): ByteArray? = withContext(Dispatchers.IO) {
        val url = track.coverUrl?.trim()?.takeIf { UrlSafety.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
            ?: return@withContext null
        val cached = fetchCoverToCache(url) ?: return@withContext null
        val raw = runCatching { if (cached.length() <= MAX_EMBEDDED_BYTES) cached.readBytes() else null }.getOrNull()
            ?: return@withContext null
        withContext(mediaDispatcher) { transcodeToBoundedJpeg(raw, maxPx) }
    }

    private fun transcodeToBoundedJpeg(rawBytes: ByteArray, maxPx: Int): ByteArray? {
        if (rawBytes.isEmpty() || rawBytes.size > MAX_EMBEDDED_BYTES) return null
        return runCatching {
            val src = decodeSubsampledBufferedImage(rawBytes) ?: return@runCatching null
            val scaled = try {
                downscaleImage(src, maxPx)
            } finally {
                src.flush()
            }
            val rgb = BufferedImage(scaled.width, scaled.height, BufferedImage.TYPE_INT_RGB)
            val g = rgb.createGraphics()
            try {
                g.drawImage(scaled, 0, 0, java.awt.Color.BLACK, null)
            } finally {
                g.dispose()
                scaled.flush()
            }
            val baos = java.io.ByteArrayOutputStream()
            try {
                if (!ImageIO.write(rgb, "jpg", baos)) return@runCatching null
                baos.toByteArray().takeIf { it.size >= 64 }
            } finally {
                rgb.flush()
            }
        }.getOrNull()
    }

    private fun sha256(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it) }

    fun close() {
        runCatching { decodeExecutor.shutdownNow() }
    }

    companion object {
        private const val MAX_LRU_ITEMS = 32
        private const val MAX_EMBEDDED_BYTES = 4_000_000
        private const val MAX_COVER_DOWNLOAD_BYTES = 2 * 1024 * 1024
        private const val MAX_DISK_CACHE_BYTES = 64L * 1024 * 1024
        private const val MAX_IMAGE_DIM = 4096
        private const val MAX_IMAGE_PIXELS = 16_000_000L
        private const val TARGET_MAX_PX = 512
        private const val MAX_LYRICS_BYTES = 512 * 1024
        private const val NEGATIVE_CACHE_TTL_MS = 24L * 3600 * 1000

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder().build()
    }
}
