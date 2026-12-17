package com.savewave.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.savewave.app.data.AtomicFiles
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.model.TrackItem
import com.savewave.app.network.SafeHttpTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class LyricLine(
    val timeMs: Long,
    val text: String
)

@Serializable
data class CachedLyrics(
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
    val source: String = "lrclib"
)

data class LyricsSearchOption(
    val id: String,
    val trackName: String,
    val artistName: String,
    val albumName: String?,
    val durationSec: Long,
    val plainLyrics: String?,
    val syncedLyrics: String?
)

class ArtworkAndLyricsRepository(
    context: Context,
    private val baseClient: OkHttpClient
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
    private val lyricsDir = File(context.filesDir, "lyrics").apply { mkdirs() }
    private val memCache = LruCache<String, Bitmap>(48)
    private val missingEmbeddedCache = LruCache<String, Boolean>(256)
    private val coverLockStripes = Array(32) { Mutex() }

    private fun safeClientForUrl(url: String): OkHttpClient = SafeHttpTransfer.buildClientForUrl(
        baseClient = baseClient,
        url = url,
        connectTimeoutSec = 6L,
        readTimeoutSec = 10L,
        callTimeoutSec = 15L
    )

    fun clearMemCache() {
        memCache.evictAll()
        missingEmbeddedCache.evictAll()
    }

    suspend fun loadCoverBitmap(
        coverUrl: String?,
        maxPx: Int = 512,
        preferRgb565: Boolean = false
    ): Bitmap? = withContext(Dispatchers.IO) {
        val url = coverUrl?.trim()?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
            ?: return@withContext null
        val memKey = "$url|$maxPx|$preferRgb565"
        memCache.get(memKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        val urlHash = sha256(url)
        val cacheFile = File(coversDir, "$urlHash.img")
        val stripe = coverLockStripes[(urlHash.hashCode() and 0x7FFFFFFF) % coverLockStripes.size]
        stripe.withLock {
            memCache.get(memKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            if (!cacheFile.isFile || cacheFile.length() == 0L) {
                downloadCoverBytes(url, cacheFile)
            }
            if (!cacheFile.isFile || cacheFile.length() == 0L) return@withContext null

            val bmp = decodeSampledBitmap(cacheFile, maxPx, preferRgb565)
            if (bmp != null) {
                memCache.put(memKey, bmp)
            } else {
                runCatching { cacheFile.delete() }
            }
            bmp
        }
    }

    suspend fun loadTrackArtwork(
        localPath: String?,
        coverUrl: String?,
        artist: String? = null,
        title: String? = null,
        maxPx: Int = 256,
        allowFallbackLookup: Boolean = false
    ): Bitmap? {
        if (!localPath.isNullOrBlank()) {
            val isContent = localPath.startsWith("content://")
            val stamp = if (isContent) 1L else File(localPath).let { if (it.isFile) it.lastModified() else 0L }
            val cacheKey = "emb|$localPath|$stamp|$maxPx"
            memCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
            if (stamp > 0L && missingEmbeddedCache.get(cacheKey) != true) {
                val emb = withContext(Dispatchers.IO) { decodeEmbeddedPicture(localPath, maxPx) }
                if (emb != null) {
                    memCache.put(cacheKey, emb)
                    return emb
                } else {
                    missingEmbeddedCache.put(cacheKey, true)
                }
            }
        }
        loadCoverBitmap(coverUrl, maxPx = maxPx, preferRgb565 = maxPx <= 256)?.let { return it }
        if (allowFallbackLookup && !artist.isNullOrBlank() && !title.isNullOrBlank()) {
            val fallbackUrl = findCoverFallbackUrl(artist, title) ?: return null
            return loadCoverBitmap(fallbackUrl, maxPx = maxPx, preferRgb565 = maxPx <= 256)
        }
        return null
    }

    private fun decodeEmbeddedPicture(localPath: String, maxPx: Int): Bitmap? {
        val isContent = localPath.startsWith("content://")
        if (!isContent && !File(localPath).isFile) return null
        val mmr = MediaMetadataRetriever()
        return try {
            if (isContent) {
                mmr.setDataSource(appContext, Uri.parse(localPath))
            } else {
                mmr.setDataSource(localPath)
            }
            val bytes = mmr.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > maxPx * 2) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun downloadCoverBytes(initialUrl: String, destFile: File) {
        var current = initialUrl
        try {
            for (hop in 0..3) {
                if (!AudioHealer.isSafePublicHttpsUrl(current, vkHostsOnly = false)) return
                val client = safeClientForUrl(current)
                val req = Request.Builder()
                    .url(current)
                    .header("User-Agent", "TuneArk/1.0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: return
                        current = resp.request.url.resolve(loc)?.toString() ?: return
                        return@use
                    }
                    if (!resp.isSuccessful) return
                    val ct = resp.header("Content-Type")?.lowercase().orEmpty()
                    if (ct.isNotBlank() && !ct.startsWith("image/")) return
                    val body = resp.body ?: return
                    val len = body.contentLength()
                    if (len > MAX_COVER_BYTES) return

                    val bufOut = ByteArrayOutputStream()
                    body.byteStream().use { input ->
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            total += r
                            if (total > MAX_COVER_BYTES) return
                            bufOut.write(buf, 0, r)
                        }
                    }
                    AtomicFiles.writeBytesAtomic(destFile, bufOut.toByteArray(), sync = false)
                    return
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }

    private fun decodeSampledBitmap(file: File, maxPx: Int, preferRgb565: Boolean): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        var sample = 1
        while ((opts.outWidth / sample) > maxPx * 2 || (opts.outHeight / sample) > maxPx * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= maxPx) return decoded
        val scale = maxPx.toFloat() / longest.toFloat()
        val w = (decoded.width * scale).toInt().coerceAtLeast(1)
        val h = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
        if (scaled != decoded) decoded.recycle()
        return scaled
    }

    suspend fun getOrFetchLyrics(track: TrackItem): CachedLyrics? = withContext(Dispatchers.IO) {
        val cleanArtist = TrackMatcher.normalize(track.artist)
        val cleanTitle = TrackMatcher.normalize(track.title)
        if (cleanTitle.isBlank()) return@withContext null

        val key = sha256("$cleanArtist|$cleanTitle")
        val cacheFile = File(lyricsDir, "$key.json")
        if (cacheFile.isFile) {
            runCatching {
                val cached = json.decodeFromString<CachedLyrics>(cacheFile.readText(Charsets.UTF_8))
                if (!cached.plainLyrics.isNullOrBlank() || !cached.syncedLyrics.isNullOrBlank()) return@withContext cached
            }
        }

        val localPath = track.localPath
        if (!localPath.isNullOrBlank()) {
            val embedded = AudioTagWriter.readEmbeddedLyrics(File(localPath))
            if (!embedded.isNullOrBlank()) {
                val hasSynced = embedded.contains('[') && LRC_TIME_RE.containsMatchIn(embedded)
                return@withContext CachedLyrics(
                    plainLyrics = if (hasSynced) null else embedded,
                    syncedLyrics = if (hasSynced) embedded else null,
                    source = "embedded"
                )
            }
        }

        val queryText = TrackMatcher.buildSearchQuery(track.artist, track.title)
        val fetched = try {
            fetchFromLrcLib(track.artist, track.title, track.durationSec, queryText)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (fetched != null && (!fetched.plainLyrics.isNullOrBlank() || !fetched.syncedLyrics.isNullOrBlank())) {
            runCatching {
                val tmp = File(lyricsDir, "$key.tmp")
                tmp.writeText(json.encodeToString(fetched), Charsets.UTF_8)
                if (!tmp.renameTo(cacheFile)) cacheFile.writeText(json.encodeToString(fetched), Charsets.UTF_8)
            }
        }
        fetched
    }

    suspend fun searchLyricsOptions(query: String): List<LyricsSearchOption> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()
        try {
            val searchUrl = "https://lrclib.net/api/search".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("q", clean)
                .build()
            val rawArr = executeJsonGet(searchUrl.toString()) ?: return@withContext emptyList()
            val arr = runCatching { json.parseToJsonElement(rawArr).jsonArray }.getOrNull() ?: return@withContext emptyList()
            arr.take(8).mapNotNull { el ->
                val obj = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                if (plain == null && synced == null) return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { sha256("${plain.orEmpty()}|${synced.orEmpty()}") }
                val trackName = obj["trackName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Без названия" }
                val artistName = obj["artistName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Неизвестный" }
                val albumName = obj["albumName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                val dur = obj["duration"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()?.coerceAtLeast(0L) ?: 0L
                LyricsSearchOption(id, trackName, artistName, albumName, dur, plain, synced)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun saveManualLyrics(artist: String, title: String, option: LyricsSearchOption): CachedLyrics = withContext(Dispatchers.IO) {
        val cleanArtist = TrackMatcher.normalize(artist)
        val cleanTitle = TrackMatcher.normalize(title)
        val key = sha256("$cleanArtist|$cleanTitle")
        val cached = CachedLyrics(
            plainLyrics = option.plainLyrics,
            syncedLyrics = option.syncedLyrics,
            source = "lrclib:${option.id}"
        )
        runCatching {
            val cacheFile = File(lyricsDir, "$key.json")
            AtomicFiles.writeTextAtomic(cacheFile, json.encodeToString(cached))
        }
        cached
    }

    suspend fun saveCustomLyrics(artist: String, title: String, rawText: String): CachedLyrics = withContext(Dispatchers.IO) {
        saveCustomLyricsToDir(lyricsDir, artist, title, rawText)
    }

    private fun fetchFromLrcLib(artist: String, title: String, durationSec: Long, fallbackQuery: String): CachedLyrics? {
        val baseGet = "https://lrclib.net/api/get".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("artist_name", artist.trim())
            .addQueryParameter("track_name", title.trim())
            .apply { if (durationSec > 0L) addQueryParameter("duration", durationSec.toString()) }
            .build()

        parseLrcLibItem(executeJsonGet(baseGet.toString()))?.let { return it }

        val searchUrl = "https://lrclib.net/api/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", fallbackQuery)
            .build()
        val rawArr = executeJsonGet(searchUrl.toString()) ?: return null
        val arr = runCatching { json.parseToJsonElement(rawArr).jsonArray }.getOrNull() ?: return null
        for (el in arr.take(3)) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val plain = obj["plainLyrics"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it != "null" }
            val synced = obj["syncedLyrics"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it != "null" }
            if (plain != null || synced != null) {
                return CachedLyrics(plainLyrics = plain, syncedLyrics = synced, source = "lrclib")
            }
        }
        return null
    }

    suspend fun findCoverFallbackUrl(artist: String, title: String): String? = withContext(Dispatchers.IO) {
        val q = TrackMatcher.buildSearchQuery(artist, title)
        if (q.isBlank()) return@withContext null
        try {
            val url = "https://itunes.apple.com/search".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("term", q)
                .addQueryParameter("entity", "song")
                .addQueryParameter("limit", "1")
                .build()
            val body = executeJsonGet(url.toString()) ?: return@withContext null
            val root = json.parseToJsonElement(body).jsonObject
            val first = root["results"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@withContext null
            val art = first["artworkUrl100"]?.jsonPrimitive?.content?.trim().orEmpty()
            val high = art.replace("100x100bb", "500x500bb")
            high.takeIf { AudioHealer.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseLrcLibItem(raw: String?): CachedLyrics? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val plain = obj["plainLyrics"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it != "null" }
        val synced = obj["syncedLyrics"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it != "null" }
        if (plain == null && synced == null) return null
        return CachedLyrics(plainLyrics = plain, syncedLyrics = synced, source = "lrclib")
    }

    private fun executeJsonGet(url: String): String? {
        if (!AudioHealer.isSafePublicHttpsUrl(url, vkHostsOnly = false)) return null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneArk/1.0")
            .header("Accept", "application/json")
            .build()
        return safeClientForUrl(url).newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }

    private fun sha256(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MAX_COVER_BYTES = 2 * 1024 * 1024
        private val LRC_TIME_RE = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
        private val LRC_OFFSET_RE = Regex("""\[offset:([+-]?\d+)]""", RegexOption.IGNORE_CASE)
        private val companionJson = Json { ignoreUnknownKeys = true }

        internal fun saveCustomLyricsToDir(lyricsDir: File, artist: String, title: String, rawText: String): CachedLyrics {
            val cleanText = rawText.trim()
            val isSynced = cleanText.contains('[') && LRC_TIME_RE.containsMatchIn(cleanText)
            val cached = CachedLyrics(
                plainLyrics = if (isSynced) null else cleanText.ifBlank { null },
                syncedLyrics = if (isSynced) cleanText else null,
                source = "custom"
            )
            val cleanArtist = TrackMatcher.normalize(artist)
            val cleanTitle = TrackMatcher.normalize(title)
            val bytes = MessageDigest.getInstance("SHA-256").digest("$cleanArtist|$cleanTitle".toByteArray(Charsets.UTF_8))
            val key = bytes.take(12).joinToString("") { "%02x".format(it) }
            runCatching {
                lyricsDir.mkdirs()
                val cacheFile = File(lyricsDir, "$key.json")
                if (cleanText.isBlank()) cacheFile.delete()
                else AtomicFiles.writeTextAtomic(cacheFile, companionJson.encodeToString(cached))
            }
            return cached
        }

        fun parseLrc(lrc: String): List<LyricLine> {
            val offsetMs = LRC_OFFSET_RE.find(lrc)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val out = mutableListOf<LyricLine>()
            for (rawLine in lrc.lines()) {
                val matches = LRC_TIME_RE.findAll(rawLine).toList()
                if (matches.isEmpty()) continue
                val text = LRC_TIME_RE.replace(rawLine, "").trim()
                if (text.isBlank()) continue
                for (m in matches) {
                    val min = m.groupValues[1].toLongOrNull() ?: continue
                    val sec = m.groupValues[2].toLongOrNull() ?: continue
                    val fracStr = m.groupValues[3]
                    val msPart = when (fracStr.length) {
                        0 -> 0L
                        1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                        else -> fracStr.take(3).toLongOrNull() ?: 0L
                    }
                    val totalMs = ((min * 60_000L) + (sec * 1000L) + msPart + offsetMs).coerceAtLeast(0L)
                    out += LyricLine(totalMs, text)
                }
            }
            return out.sortedBy { it.timeMs }
        }
    }
}
