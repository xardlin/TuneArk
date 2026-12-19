package com.savewave.app.healer

import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.MatchCandidate
import com.savewave.app.model.TrackItem
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.SafeHttpTransfer
import com.savewave.app.network.UrlSafety
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

sealed class HealResolution {
    data class AutoMatched(val candidate: MatchCandidate, val alternatives: List<MatchCandidate>) : HealResolution()
    data class NeedsConfirmation(val candidates: List<MatchCandidate>) : HealResolution()
    data class Unresolved(val reason: String) : HealResolution()
}

data class HlsPlaylistData(
    val mapUrl: String?,
    val segmentUrls: List<String>,
    val encrypted: Boolean
)

class HttpForbiddenException(val code: Int, message: String) : IOException(message)

open class CoreAudioHealer(private val client: OkHttpClient) {

    private val searchJson = Json { ignoreUnknownKeys = true }
    private val searchHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun searchAcrossServices(query: String, ymHasAuth: Boolean = false): List<CrossSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()
        coroutineScope {
            val ymTask = async {
                try {
                    withTimeoutOrNull(10_000L) {
                        runInterruptible { searchYandexPublic(clean, ymHasAuth) }
                    }.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            val scTask = async {
                try {
                    withTimeoutOrNull(10_000L) {
                        runInterruptible {
                            val ex = ServiceList.SoundCloud.getSearchExtractor(clean)
                            ex.fetchPage()
                            ex.initialPage.items.orEmpty().filterIsInstance<StreamInfoItem>().take(8).map { item ->
                                val rawTitle = item.name.orEmpty().trim()
                                val uploader = item.uploaderName.orEmpty().trim()
                                val split = if (rawTitle.contains(" - ")) rawTitle.split(" - ", limit = 2) else null
                                val dur = item.duration.coerceAtLeast(0L)
                                CrossSearchResult(
                                    title = split?.getOrNull(1)?.trim()?.ifBlank { rawTitle } ?: rawTitle,
                                    artist = split?.getOrNull(0)?.trim()?.ifBlank { uploader } ?: uploader.ifBlank { "SoundCloud" },
                                    source = "SoundCloud",
                                    url = item.url.orEmpty(),
                                    durationSec = dur,
                                    coverUrl = item.thumbnails.maxByOrNull { it.width }?.url?.takeIf { isSafePublicHttpsUrl(it, false) },
                                    qualityBadge = if (dur in 28L..31L) "Превью 30с" else "Opus / AAC"
                                )
                            }
                        }
                    }.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            val ytTask = async {
                try {
                    withTimeoutOrNull(10_000L) {
                        runInterruptible {
                            val ex = ServiceList.YouTube.getSearchExtractor(clean)
                            ex.fetchPage()
                            ex.initialPage.items.orEmpty().filterIsInstance<StreamInfoItem>().take(6).map { item ->
                                val rawTitle = item.name.orEmpty().trim()
                                val uploader = item.uploaderName.orEmpty().replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
                                val split = if (rawTitle.contains(" - ")) rawTitle.split(" - ", limit = 2) else null
                                CrossSearchResult(
                                    title = split?.getOrNull(1)?.trim()?.ifBlank { rawTitle } ?: rawTitle,
                                    artist = split?.getOrNull(0)?.trim()?.ifBlank { uploader } ?: uploader.ifBlank { "YouTube" },
                                    source = "YouTube",
                                    url = item.url.orEmpty(),
                                    durationSec = item.duration.coerceAtLeast(0L),
                                    coverUrl = item.thumbnails.maxByOrNull { it.width }?.url?.takeIf { isSafePublicHttpsUrl(it, false) },
                                    qualityBadge = "Opus / M4A (до 160k)"
                                )
                            }
                        }
                    }.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            val dzTask = async {
                try {
                    withTimeoutOrNull(10_000L) {
                        runInterruptible { searchDeezerPublic(clean) }
                    }.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            val scAll = scTask.await()
            val scFull = scAll.filter { it.durationSec !in 28L..31L }
            val scPreview = scAll.filter { it.durationSec in 28L..31L }
            val ordered = (ymTask.await() + scFull + dzTask.await() + ytTask.await() + scPreview)
                .filter { it.title.isNotBlank() && it.url.startsWith("https://") }
            dedupCrossResults(ordered)
        }
    }

    private fun searchYandexPublic(query: String, ymHasAuth: Boolean): List<CrossSearchResult> = try {
        val url = "https://api.music.yandex.net/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("text", query)
            .addQueryParameter("type", "track")
            .addQueryParameter("page", "0")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
            .header("User-Agent", "Yandex-Music-API")
            .build()
        val body = searchHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return emptyList()
        val root = searchJson.parseToJsonElement(body).jsonObject
        val results = root["result"]?.jsonObject?.get("tracks")?.jsonObject?.get("results")?.jsonArray ?: return emptyList()
        results.take(6).mapNotNull { el ->
            val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val rawId = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val id = rawId.takeIf { it.matches(NUMERIC_ID_RE) }.orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val avail = obj["available"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
            if (!avail || id.isBlank() || title.isBlank()) return@mapNotNull null
            val artist = obj["artists"]?.jsonArray?.mapNotNull { a ->
                (a as? kotlinx.serialization.json.JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
            }?.joinToString(", ").orEmpty().ifBlank { "Яндекс Музыка" }
            val dur = ((obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).coerceAtLeast(0L)
            val albumObj = obj["albums"]?.jsonArray?.firstOrNull() as? kotlinx.serialization.json.JsonObject
            val albumId = albumObj?.get("id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().takeIf { it.matches(NUMERIC_ID_RE) }.orEmpty()
            val albumName = albumObj?.get("title")?.jsonPrimitive?.contentOrNull?.trim()
            val rawCover = obj["coverUri"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: albumObj?.get("coverUri")?.jsonPrimitive?.contentOrNull?.trim()
            val cover = rawCover?.takeIf { it.isNotBlank() }?.let { raw ->
                val full = if (raw.startsWith("http")) raw else "https://${raw.trimStart('/')}"
                full.replace("%%", "400x400").takeIf { isSafePublicHttpsUrl(it, false) }
            }
            val trackUrl = if (albumId.isNotBlank()) "https://music.yandex.ru/album/$albumId/track/$id"
            else "https://music.yandex.ru/track/$id"
            val qLabel = if (ymHasAuth) "FLAC / 320k (ЯМ)" else "ЯМ (вход → FLAC/320k)"
            CrossSearchResult(title, artist, "Яндекс", trackUrl, dur, cover, albumName, ymTrackId = id, qualityBadge = qLabel)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        emptyList()
    }

    private fun searchDeezerPublic(query: String): List<CrossSearchResult> = try {
        val url = "https://api.deezer.com/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "6")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "TuneArk/1.0").build()
        val body = searchHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return emptyList()
        val arr = searchJson.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return emptyList()
        arr.mapNotNull { el ->
            val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val artist = (obj["artist"] as? kotlinx.serialization.json.JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val link = obj["link"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val dur = obj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
            val album = obj["album"] as? kotlinx.serialization.json.JsonObject
            val cover = album?.get("cover_big")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { isSafePublicHttpsUrl(it, false) }
            val albumTitle = album?.get("title")?.jsonPrimitive?.contentOrNull?.trim()
            if (title.isBlank() || link.isBlank()) null
            else CrossSearchResult(title, artist.ifBlank { "Deezer" }, "Deezer", link, dur, cover, albumTitle, qualityBadge = "Подбор (YT/SC)")
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        emptyList()
    }

    suspend fun findReplacements(
        track: TrackItem,
        preferSoundCloud: Boolean = false,
        ymHasAuth: Boolean = false,
        extraSearch: (suspend (String) -> List<CrossSearchResult>)? = null
    ): HealResolution =
        withContext(Dispatchers.IO) {
            val cleanedQuery = TrackMatcher.buildSearchQuery(track.artist, track.title)
            val fallbackQuery = "${track.artist} ${track.title}".trim()
            val query = cleanedQuery.ifBlank { fallbackQuery }
            if (query.isBlank()) return@withContext HealResolution.Unresolved("Пустые метаданные трека")

            val allCandidates = coroutineScope {
                val ymDeferred = async {
                    if (!ymHasAuth) return@async emptyList()
                    try {
                        withTimeoutOrNull(10_000L) {
                            runInterruptible { searchYandexPublic(query, ymHasAuth = true) }
                        }.orEmpty().map { r ->
                            TrackMatcher.scoreCandidate(
                                source = "Яндекс",
                                candidateTitle = r.title,
                                candidateUploader = r.artist,
                                candidateUrl = r.url,
                                candidateDurationSec = r.durationSec,
                                targetArtist = track.artist,
                                targetTitle = track.title,
                                targetDurationSec = track.durationSec
                            ).copy(ymTrackId = r.ymTrackId)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val extraDeferred = async {
                    if (extraSearch == null) return@async emptyList()
                    try {
                        withTimeoutOrNull(10_000L) {
                            extraSearch(query)
                        }.orEmpty().map { r ->
                            TrackMatcher.scoreCandidate(
                                source = r.source,
                                candidateTitle = r.title,
                                candidateUploader = r.artist,
                                candidateUrl = r.url,
                                candidateDurationSec = r.durationSec,
                                targetArtist = track.artist,
                                targetTitle = track.title,
                                targetDurationSec = track.durationSec
                            ).copy(ymTrackId = r.ymTrackId, directStreamUrl = r.directStreamUrl)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val scDeferred = async {
                    try {
                        withTimeoutOrNull(12_000L) {
                            runInterruptible {
                                val sc = ServiceList.SoundCloud
                                val extractor = sc.getSearchExtractor(query)
                                extractor.fetchPage()
                                extractor.initialPage.items.orEmpty()
                                    .filterIsInstance<StreamInfoItem>()
                                    .take(6)
                                    .map { item ->
                                        TrackMatcher.scoreCandidate(
                                            source = "SoundCloud",
                                            candidateTitle = item.name.orEmpty(),
                                            candidateUploader = item.uploaderName.orEmpty(),
                                            candidateUrl = item.url.orEmpty(),
                                            candidateDurationSec = item.duration.coerceAtLeast(0L),
                                            targetArtist = track.artist,
                                            targetTitle = track.title,
                                            targetDurationSec = track.durationSec
                                        )
                                    }
                            }
                        }.orEmpty()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val ytDeferred = async {
                    try {
                        withTimeoutOrNull(12_000L) {
                            runInterruptible {
                                val yt = ServiceList.YouTube
                                val extractor = yt.getSearchExtractor(query)
                                extractor.fetchPage()
                                extractor.initialPage.items.orEmpty()
                                    .filterIsInstance<StreamInfoItem>()
                                    .take(6)
                                    .map { item ->
                                        TrackMatcher.scoreCandidate(
                                            source = "YouTube",
                                            candidateTitle = item.name.orEmpty(),
                                            candidateUploader = item.uploaderName.orEmpty(),
                                            candidateUrl = item.url.orEmpty(),
                                            candidateDurationSec = item.duration.coerceAtLeast(0L),
                                            targetArtist = track.artist,
                                            targetTitle = track.title,
                                            targetDurationSec = track.durationSec
                                        )
                                    }
                            }
                        }.orEmpty()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                ymDeferred.await() + extraDeferred.await() + scDeferred.await() + ytDeferred.await()
            }

            val qualified = allCandidates
                .filter { (it.url.isNotBlank() || !it.directStreamUrl.isNullOrBlank()) && it.confidence >= TrackMatcher.CONFIRM_MIN_CONFIDENCE }
                .sortedWith(
                    compareByDescending<MatchCandidate> {
                        val boost = when {
                            ymHasAuth && it.source == "Яндекс" -> 0.05
                            preferSoundCloud && it.source == "SoundCloud" -> 0.06
                            it.source == "ВК" && !it.directStreamUrl.isNullOrBlank() -> 0.03
                            else -> 0.0
                        }
                        (it.confidence + boost).coerceAtMost(1.0)
                    }.thenByDescending { it.confidence }
                )

            // Keep source diversity (max 2 per source, up to 6 total) so fallback can switch sources
            val perSourceCount = mutableMapOf<String, Int>()
            val ranked = mutableListOf<MatchCandidate>()
            for (c in qualified) {
                val cnt = perSourceCount[c.source] ?: 0
                if (cnt < 2) {
                    ranked += c
                    perSourceCount[c.source] = cnt + 1
                }
                if (ranked.size >= 6) break
            }

            if (ranked.isEmpty()) {
                return@withContext HealResolution.Unresolved("Подходящая студийная версия не найдена")
            }

            val top = ranked.first()
            val runnerUp = ranked.getOrNull(1)
            val clearLead = runnerUp == null || (top.confidence - runnerUp.confidence) >= 0.06 || top.confidence >= 0.90
            if (top.confidence >= TrackMatcher.AUTO_ACCEPT_CONFIDENCE && clearLead) {
                HealResolution.AutoMatched(top, ranked)
            } else {
                HealResolution.NeedsConfirmation(ranked)
            }
        }

    suspend fun downloadAudioToFile(
        candidateUrl: String,
        destDir: File,
        trackId: String,
        qualityMode: AudioQualityMode = AudioQualityMode.MAX_QUALITY,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
        try {
            currentCoroutineContext().ensureActive()
            require(isSafePublicHttpsUrl(candidateUrl, vkHostsOnly = false)) {
                "Отклонён небезопасный адрес источника"
            }
            destDir.mkdirs()
            val extractDeadlineMs = System.currentTimeMillis() + 26_000L
            for (extractAttempt in 0..1) {
                val remainingMs = (extractDeadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
                if (extractAttempt > 0 && remainingMs < 8_000L) break
                val attemptTimeoutMs = minOf(16_000L, remainingMs.coerceAtLeast(8_000L))
                val info = withTimeoutOrNull(attemptTimeoutMs) {
                    runInterruptible { StreamInfo.getInfo(candidateUrl) }
                } ?: throw IOException("Таймаут извлечения аудиопотока")
                currentCoroutineContext().ensureActive()
                val audioStreams = info.audioStreams.orEmpty()
                require(audioStreams.isNotEmpty()) { "У источника нет доступных аудио-потоков" }

                val progressive = audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                val hls = audioStreams.filter { it.deliveryMethod == DeliveryMethod.HLS }
                val pool = progressive.ifEmpty { hls.ifEmpty { audioStreams } }
                val chosen = pickBestAudioStream(pool, qualityMode)
                    ?: error("Не найден совместимый аудио-поток")
                val streamUrl = chosen.content.takeIf { !it.isNullOrBlank() }
                    ?: error("Пустой URL потока")
                require(isSafePublicHttpsUrl(streamUrl, vkHostsOnly = false)) {
                    "Отклонён небезопасный URL потока"
                }

                try {
                    return@withContext if (chosen.deliveryMethod == DeliveryMethod.HLS || streamUrl.contains(".m3u8", ignoreCase = true)) {
                        Result.success(downloadHlsPlaylist(streamUrl, destDir, trackId, currentCoroutineContext(), onProgress))
                    } else {
                        val ext = detectExtension(chosen)
                        if (isGoogleVideoUrl(streamUrl)) {
                            val ranged = try {
                                tryDownloadGoogleVideoRanged(streamUrl, destDir, trackId, ext, currentCoroutineContext(), onProgress)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                null
                            }
                            if (ranged != null) return@withContext Result.success(ranged)
                        }
                        Result.success(downloadValidatedUrl(streamUrl, destDir, trackId, ext, vkHostsOnly = false, minBytes = 4096L, ctx = currentCoroutineContext(), onProgress = onProgress))
                    }
                } catch (forbidden: HttpForbiddenException) {
                    if (extractAttempt == 0) continue
                    throw forbidden
                }
            }
            error("Не удалось загрузить аудиопоток")
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun downloadDirectAudioFile(
        streamUrl: String,
        destDir: File,
        trackId: String,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
        try {
            currentCoroutineContext().ensureActive()
            destDir.mkdirs()
            require(isAllowedVkStreamUrl(streamUrl)) { "Недопустимый URL прямого аудио ВК" }
            Result.success(downloadValidatedUrl(streamUrl, destDir, trackId, forcedExt = null, vkHostsOnly = true, minBytes = 1024L, ctx = currentCoroutineContext(), onProgress = onProgress))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun downloadGenericDirectAudio(
        streamUrl: String,
        destDir: File,
        trackId: String,
        forcedExt: String? = null,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
        try {
            currentCoroutineContext().ensureActive()
            destDir.mkdirs()
            require(isSafePublicHttpsUrl(streamUrl, vkHostsOnly = false)) { "Недопустимый HTTPS URL аудио" }
            Result.success(downloadValidatedUrl(streamUrl, destDir, trackId, forcedExt = forcedExt, vkHostsOnly = false, minBytes = 2048L, ctx = currentCoroutineContext(), onProgress = onProgress))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun buildSafeTransferClient(
        initialUrl: String,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        callTimeoutSec: Long
    ): OkHttpClient = SafeHttpTransfer.buildClientForUrl(
        baseClient = client,
        url = initialUrl,
        connectTimeoutSec = connectTimeoutSec,
        readTimeoutSec = readTimeoutSec,
        callTimeoutSec = callTimeoutSec
    )

    /**
     * Guarded parallel HTTP Range downloader for large googlevideo.com progressive audio streams.
     * Uses only the standard Range header (never mutating signed URL query parameters), verifies
     * HTTP 206 + Content-Range + total length, and writes positionally via FileChannel.
     * Returns null when Range is unsupported or too small so caller falls back to single GET.
     */
    private suspend fun tryDownloadGoogleVideoRanged(
        streamUrl: String,
        destDir: File,
        trackId: String,
        ext: String,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Pair<File, String>? {
        val safeClient = buildSafeTransferClient(
            initialUrl = streamUrl,
            connectTimeoutSec = 10L,
            readTimeoutSec = 18L,
            callTimeoutSec = 0L
        )
        val ua = userAgentForStreamUrl(streamUrl)
        val extraHeaders = extraHeadersForStreamUrl(streamUrl)

        val probeReq = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", ua)
            .header("Range", "bytes=0-0")
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .build()
        val (totalLen, etag) = safeClient.newCall(probeReq).execute().use { resp ->
            if (resp.code != 206) return null
            val cr = parseContentRange(resp.header("Content-Range")) ?: return null
            if (cr.start != 0L || cr.total < 2L * 1024L * 1024L || cr.total > MAX_AUDIO_BYTES) return null
            cr.total to resp.header("ETag").orEmpty().trim()
        }

        val chunkSize = 2L * 1024L * 1024L
        val ranges = ArrayList<Pair<Long, Long>>()
        var offset = 0L
        while (offset < totalLen) {
            val end = minOf(offset + chunkSize - 1L, totalLen - 1L)
            ranges += offset to end
            offset = end + 1L
        }
        if (ranges.size < 2) return null

        val safeId = safeTrackFileId(trackId)
        val canonicalRoot = destDir.canonicalFile
        val finalFile = File(canonicalRoot, "$safeId.$ext")
        val partFile = File(canonicalRoot, "$safeId.$ext.${UUID.randomUUID()}.part")
        require(finalFile.canonicalPath.startsWith(canonicalRoot.canonicalPath + File.separator)) {
            "Некорректный путь сохранения"
        }

        try {
            val doneBytes = AtomicLong(0L)
            val lastEmitMs = AtomicLong(0L)
            onProgress?.invoke(0L, totalLen, 0f)
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(totalLen)
                val channel = raf.channel
                val batches = ranges.chunked(3)
                for (batch in batches) {
                    if (!ctx.isActive) throw CancellationException("Range download cancelled")
                    coroutineScope {
                        batch.map { (start, end) ->
                            async(Dispatchers.IO) {
                                val expected = (end - start + 1L).toInt()
                                val req = Request.Builder()
                                    .url(streamUrl)
                                    .header("User-Agent", ua)
                                    .header("Range", "bytes=$start-$end")
                                    .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
                                    .build()
                                safeClient.newCall(req).execute().use { resp ->
                                    if (resp.code != 206) error("Range expected 206, got ${resp.code}")
                                    val cr = parseContentRange(resp.header("Content-Range")) ?: error("Missing Content-Range")
                                    val respEtag = resp.header("ETag").orEmpty().trim()
                                    if (cr.start != start || cr.end != end || cr.total != totalLen) {
                                        error("Content-Range mismatch")
                                    }
                                    if (etag.isNotBlank() && respEtag.isNotBlank() && etag != respEtag) {
                                        error("ETag changed mid-download")
                                    }
                                    val bytes = resp.body?.bytes() ?: error("Empty range body")
                                    if (bytes.size != expected) error("Short range read: ${bytes.size}/$expected")
                                    val bb = ByteBuffer.wrap(bytes)
                                    var pos = start
                                    while (bb.hasRemaining()) {
                                        pos += channel.write(bb, pos)
                                    }
                                    val totalNow = doneBytes.addAndGet(bytes.size.toLong())
                                    val now = System.currentTimeMillis()
                                    val prev = lastEmitMs.get()
                                    if (onProgress != null && (now - prev >= 150L || totalNow >= totalLen) && lastEmitMs.compareAndSet(prev, now)) {
                                        onProgress(totalNow, totalLen, (totalNow.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f))
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
                channel.force(true)
            }
            if (partFile.length() != totalLen) error("Incomplete ranged download")
            runCatching {
                Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return finalFile to ext
        } finally {
            if (partFile.exists()) partFile.delete()
        }
    }

    private suspend fun downloadValidatedUrl(
        initialUrl: String,
        destDir: File,
        trackId: String,
        forcedExt: String?,
        vkHostsOnly: Boolean,
        minBytes: Long,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Pair<File, String> {
        val safeClient = buildSafeTransferClient(
            initialUrl = initialUrl,
            connectTimeoutSec = 15L,
            readTimeoutSec = 25L,
            callTimeoutSec = 0L
        )
        pruneStaleParts(destDir)
        val safeId = safeTrackFileId(trackId)
        val canonicalRoot = destDir.canonicalFile
        val resumeMetaFile = File(canonicalRoot, "$safeId.resume.meta")
        val resumeFile = File(canonicalRoot, "$safeId.resume.part")
        val prevMeta = readResumeMeta(resumeMetaFile)
        val canTryResume = resumeFile.isFile && resumeFile.length() >= 4096L && prevMeta != null && prevMeta.totalBytes > resumeFile.length()
        val resumeOffset = if (canTryResume) resumeFile.length() else 0L

        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!ctx.isActive) throw CancellationException("Download cancelled")
            require(isSafePublicHttpsUrl(currentUrl, vkHostsOnly)) {
                "Заблокирован небезопасный адрес/редирект"
            }
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", userAgentForStreamUrl(currentUrl))
                .apply {
                    extraHeadersForStreamUrl(currentUrl).forEach { (k, v) -> header(k, v) }
                    if (resumeOffset > 0L) {
                        header("Range", "bytes=$resumeOffset-")
                    }
                }
                .build()

            var nextRedirect: String? = null
            var downloaded: Pair<File, String>? = null
            coroutineScope {
                val call = safeClient.newCall(req)
                val cancelWatcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        runCatching { call.cancel() }
                    }
                }
                try {
                    call.execute().use { resp ->
                        if (resp.code in 300..399) {
                            val loc = resp.header("Location")
                                ?: error("Редирект без Location (${resp.code})")
                            nextRedirect = resp.request.url.resolve(loc)?.toString()
                                ?: error("Некорректный Location")
                            return@use
                        }
                        if (resp.code == 403 || resp.code == 410) {
                            throw HttpForbiddenException(resp.code, "HTTP ${resp.code} (${resp.request.url.host})")
                        }
                        if (!resp.isSuccessful) error("HTTP ${resp.code} (${resp.request.url.host})")
                        val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                        if (BLOCKED_CONTENT_TYPES.any { contentType.contains(it) }) {
                            error("Ответ сервера не является аудио ($contentType)")
                        }
                        val body = resp.body ?: error("Пустой ответ при загрузке")
                        val cr = parseContentRange(resp.header("Content-Range"))
                        val respEtag = resp.header("ETag").orEmpty().trim()
                        val valid206 = resp.code == 206 && resumeOffset > 0L && prevMeta != null &&
                            cr != null && cr.start == resumeOffset && cr.total == prevMeta.totalBytes &&
                            (prevMeta.etag.isBlank() || respEtag.isBlank() || prevMeta.etag == respEtag)

                        if (valid206 && prevMeta != null) {
                            val totalExpected = prevMeta.totalBytes
                            val fileOut = appendStreamToResumeFile(body.byteStream(), resumeFile, resumeMetaFile, canonicalRoot, safeId, prevMeta.ext, totalExpected, minBytes, ctx, onProgress)
                            downloaded = fileOut to prevMeta.ext
                        } else {
                            if (resumeFile.exists()) runCatching { resumeFile.delete() }
                            if (resumeMetaFile.exists()) runCatching { resumeMetaFile.delete() }
                            val expectedLen = body.contentLength()
                            if (expectedLen > MAX_AUDIO_BYTES) error("Файл слишком большой ($expectedLen байт)")
                            val supportsRange = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true && expectedLen > 4096L
                            BufferedInputStream(body.byteStream(), 16 * 1024).use { buffered ->
                                buffered.mark(64)
                                val head = ByteArray(32)
                                val headRead = buffered.read(head)
                                buffered.reset()
                                if (headRead <= 0) error("Пустой поток аудио")
                                val headText = String(head, 0, headRead, Charsets.UTF_8).trimStart().lowercase()
                                if (headText.startsWith("#extm3u") || headText.startsWith("<!doc") ||
                                    headText.startsWith("<html") || headText.startsWith("<?xml") ||
                                    headText.startsWith("{")
                                ) {
                                    error("Поток оказался плейлистом/текстом вместо аудио")
                                }
                                val ext = forcedExt ?: inferAudioExtension(head, headRead, contentType, currentUrl)
                                if (supportsRange) {
                                    writeResumeMeta(resumeMetaFile, ResumeMeta(expectedLen, ext, respEtag))
                                    val fileOut = writeResumableStreamToFile(buffered, resumeFile, resumeMetaFile, canonicalRoot, safeId, ext, expectedLen, minBytes, ctx, onProgress)
                                    downloaded = fileOut to ext
                                } else {
                                    downloaded = writeStreamToFile(buffered, destDir, trackId, ext, expectedLen, minBytes, ctx, onProgress) to ext
                                }
                            }
                        }
                    }
                } finally {
                    cancelWatcher.cancel()
                }
            }
            if (downloaded != null) return downloaded!!
            if (nextRedirect != null) currentUrl = nextRedirect!!
        }
        error("Превышен лимит редиректов")
    }

    private suspend fun downloadHlsPlaylist(
        initialM3u8Url: String,
        destDir: File,
        trackId: String,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): Pair<File, String> {
        val safeClient = buildSafeTransferClient(
            initialUrl = initialM3u8Url,
            connectTimeoutSec = 15L,
            readTimeoutSec = 25L,
            callTimeoutSec = 0L
        )

        var playlistUrl = initialM3u8Url
        var playlistText = fetchSmallTextValidated(safeClient, playlistUrl, ctx)
        if (playlistText.contains("#EXT-X-STREAM-INF")) {
            val child = playlistText.lines()
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                ?.let { resolveRelativeUrl(playlistUrl, it) }
                ?: error("Пустой master-плейлист HLS")
            playlistUrl = child
            playlistText = fetchSmallTextValidated(safeClient, playlistUrl, ctx)
        }
        val parsed = parseHlsMediaPlaylist(playlistUrl, playlistText)
        require(!parsed.encrypted) { "HLS поток зашифрован" }
        require(parsed.segmentUrls.isNotEmpty()) { "В HLS плейлисте нет аудио-сегментов" }

        val urlsToFetch = (listOfNotNull(parsed.mapUrl) + parsed.segmentUrls).take(320)
        val firstHint = urlsToFetch.firstOrNull().orEmpty()
        val ext = when {
            firstHint.contains(".mp3", ignoreCase = true) -> "mp3"
            firstHint.contains(".aac", ignoreCase = true) -> "aac"
            else -> "m4a"
        }

        val safeId = safeTrackFileId(trackId)
        val canonicalRoot = destDir.canonicalFile
        val finalFile = File(canonicalRoot, "$safeId.$ext")
        val partFile = File(canonicalRoot, "$safeId.$ext.${UUID.randomUUID()}.part")
        require(finalFile.canonicalPath.startsWith(canonicalRoot.canonicalPath + File.separator)) {
            "Некорректный путь сохранения"
        }

        try {
            var written = 0L
            val totalSegs = urlsToFetch.size.coerceAtLeast(1)
            var lastEmitMs = 0L
            onProgress?.invoke(0L, -1L, 0f)
            val deadlineMs = System.currentTimeMillis() + MAX_STREAM_WALL_MS
            FileOutputStream(partFile).use { out ->
                val batches = urlsToFetch.chunked(4)
                var segIdx = 0
                for (batch in batches) {
                    if (!ctx.isActive) throw CancellationException("HLS download cancelled")
                    if (System.currentTimeMillis() > deadlineMs) throw IOException("Превышено общее время загрузки HLS")
                    val fetched = coroutineScope {
                        batch.map { segUrl ->
                            async(Dispatchers.IO) {
                                if (!ctx.isActive) throw CancellationException("HLS download cancelled")
                                require(isSafePublicHttpsUrl(segUrl, vkHostsOnly = false)) { "Небезопасный URL сегмента HLS" }
                                val req = Request.Builder().url(segUrl).header("User-Agent", "TuneArk/1.0").build()
                                safeClient.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) error("Ошибка сегмента HLS (HTTP ${resp.code})")
                                    val bytes = resp.body?.bytes() ?: error("Пустой сегмент HLS")
                                    if (bytes.size > 16 * 1024 * 1024) error("Сегмент HLS слишком большой")
                                    bytes
                                }
                            }
                        }.awaitAll()
                    }
                    for (segBytes in fetched) {
                        written += segBytes.size
                        if (written > MAX_AUDIO_BYTES) error("Превышен лимит размера аудио")
                        out.write(segBytes)
                        segIdx++
                    }
                    val now = System.currentTimeMillis()
                    if (onProgress != null && (now - lastEmitMs >= 150L || segIdx >= totalSegs)) {
                        lastEmitMs = now
                        onProgress(written, -1L, (segIdx.toFloat() / totalSegs.toFloat()).coerceIn(0f, 1f))
                    }
                }
                out.fd.sync()
            }
            if (partFile.length() < 4096L) error("Слишком маленький аудио-файл HLS")
            runCatching {
                Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return finalFile to ext
        } finally {
            if (partFile.exists()) partFile.delete()
        }
    }

    private fun fetchSmallTextValidated(safeClient: OkHttpClient, initialUrl: String, ctx: CoroutineContext): String {
        var cur = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!ctx.isActive) throw CancellationException("Cancelled")
            require(isSafePublicHttpsUrl(cur, vkHostsOnly = false)) { "Отклонён небезопасный URL плейлиста HLS" }
            val req = Request.Builder().url(cur).header("User-Agent", "TuneArk/1.0").build()
            safeClient.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location") ?: error("Редирект HLS без Location")
                    cur = resp.request.url.resolve(loc)?.toString() ?: error("Некорректный редирект HLS")
                    return@use
                }
                if (!resp.isSuccessful) error("HLS плейлист HTTP ${resp.code}")
                val bytes = resp.body?.bytes() ?: error("Пустой ответ HLS")
                require(bytes.size <= 2 * 1024 * 1024) { "Слишком большой HLS плейлист" }
                return String(bytes, Charsets.UTF_8)
            }
        }
        error("Превышен лимит редиректов HLS")
    }

    private fun writeStreamToFile(
        input: InputStream,
        destDir: File,
        trackId: String,
        ext: String,
        expectedLen: Long,
        minBytes: Long,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): File {
        val safeId = safeTrackFileId(trackId)
        val canonicalRoot = destDir.canonicalFile
        val finalFile = File(canonicalRoot, "$safeId.$ext")
        val partFile = File(canonicalRoot, "$safeId.$ext.${UUID.randomUUID()}.part")
        require(finalFile.canonicalPath.startsWith(canonicalRoot.canonicalPath + File.separator)) {
            "Некорректный путь сохранения"
        }

        try {
            var written = 0L
            var lastEmitMs = 0L
            onProgress?.invoke(0L, expectedLen, if (expectedLen > 0L) 0f else null)
            val deadlineMs = System.currentTimeMillis() + MAX_STREAM_WALL_MS
            FileOutputStream(partFile).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (!ctx.isActive) throw CancellationException("Download cancelled")
                    if (System.currentTimeMillis() > deadlineMs) throw IOException("Превышено общее время загрузки файла")
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        written += read
                        if (written > MAX_AUDIO_BYTES) error("Превышен лимит размера аудио")
                        output.write(buf, 0, read)
                        val now = System.currentTimeMillis()
                        if (onProgress != null && now - lastEmitMs >= 150L) {
                            lastEmitMs = now
                            val frac = if (expectedLen > 0L) (written.toFloat() / expectedLen.toFloat()).coerceIn(0f, 1f) else null
                            onProgress(written, expectedLen, frac)
                        }
                    }
                }
                output.fd.sync()
            }
            onProgress?.invoke(written, expectedLen.takeIf { it > 0L } ?: written, 1f)
            val actualLen = partFile.length()
            if (actualLen < minBytes || (expectedLen > 0L && actualLen < expectedLen)) {
                error("Неполная загрузка ($actualLen из $expectedLen байт)")
            }

            runCatching {
                Files.move(
                    partFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            }.getOrElse {
                Files.move(
                    partFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            if (finalFile.length() != actualLen) {
                error("Размер итогового файла не совпал с загруженным")
            }
            return finalFile
        } finally {
            if (partFile.exists()) partFile.delete()
        }
    }

    private fun inferAudioExtension(head: ByteArray, headRead: Int, contentType: String, url: String): String {
        if (headRead >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()) return "flac"
        if (headRead >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) return "webm"
        if (headRead >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) return "mp3"
        if (headRead >= 2 && (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0) return "mp3"
        if (headRead >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()) return "m4a"
        if (headRead >= 4 && head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() && head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte()) return "ogg"
        return when {
            contentType.contains("flac") -> "flac"
            contentType.contains("webm") -> "webm"
            contentType.contains("mp4") || contentType.contains("aac") -> "m4a"
            contentType.contains("ogg") -> "ogg"
            url.contains(".flac", ignoreCase = true) -> "flac"
            url.contains(".m4a", ignoreCase = true) -> "m4a"
            else -> "mp3"
        }
    }

    private data class ResumeMeta(val totalBytes: Long, val ext: String, val etag: String)
    data class ContentRangeInfo(val start: Long, val end: Long, val total: Long)

    private fun readResumeMeta(metaFile: File): ResumeMeta? {
        if (!metaFile.isFile) return null
        val parts = runCatching { metaFile.readText(Charsets.UTF_8).split('|', limit = 3) }.getOrNull() ?: return null
        val total = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val ext = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val etag = parts.getOrNull(2).orEmpty()
        return if (total > 0L) ResumeMeta(total, ext, etag) else null
    }

    private fun writeResumeMeta(metaFile: File, meta: ResumeMeta) {
        runCatching { metaFile.writeText("${meta.totalBytes}|${meta.ext}|${meta.etag}", Charsets.UTF_8) }
    }

    private fun pruneStaleParts(destDir: File) {
        val cutoffMs = System.currentTimeMillis() - 3L * 24L * 3600L * 1000L
        runCatching {
            destDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".meta")) && f.lastModified() < cutoffMs) {
                    f.delete()
                }
            }
        }
    }

    private fun writeResumableStreamToFile(
        input: InputStream,
        resumeFile: File,
        metaFile: File,
        canonicalRoot: File,
        safeId: String,
        ext: String,
        expectedTotal: Long,
        minBytes: Long,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): File = streamIntoResumeFile(input, resumeFile, metaFile, canonicalRoot, safeId, ext, expectedTotal, minBytes, append = false, ctx = ctx, onProgress = onProgress)

    private fun appendStreamToResumeFile(
        input: InputStream,
        resumeFile: File,
        metaFile: File,
        canonicalRoot: File,
        safeId: String,
        ext: String,
        expectedTotal: Long,
        minBytes: Long,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): File = streamIntoResumeFile(input, resumeFile, metaFile, canonicalRoot, safeId, ext, expectedTotal, minBytes, append = true, ctx = ctx, onProgress = onProgress)

    private fun streamIntoResumeFile(
        input: InputStream,
        resumeFile: File,
        metaFile: File,
        canonicalRoot: File,
        safeId: String,
        ext: String,
        expectedTotal: Long,
        minBytes: Long,
        append: Boolean,
        ctx: CoroutineContext,
        onProgress: ((bytesRead: Long, totalBytes: Long, fractionHint: Float?) -> Unit)? = null
    ): File {
        val finalFile = File(canonicalRoot, "$safeId.$ext")
        require(finalFile.canonicalPath.startsWith(canonicalRoot.canonicalPath + File.separator)) { "Некорректный путь сохранения" }
        var finalWritten = if (append) resumeFile.length() else 0L
        var lastEmitMs = 0L
        onProgress?.invoke(finalWritten, expectedTotal, if (expectedTotal > 0L) (finalWritten.toFloat() / expectedTotal.toFloat()).coerceIn(0f, 1f) else null)
        val deadlineMs = System.currentTimeMillis() + MAX_STREAM_WALL_MS
        FileOutputStream(resumeFile, append).use { output ->
            val buf = ByteArray(64 * 1024)
            var total = finalWritten
            while (true) {
                if (!ctx.isActive) throw CancellationException("Download cancelled")
                if (System.currentTimeMillis() > deadlineMs) throw IOException("Превышено общее время загрузки файла")
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) {
                    total += read
                    finalWritten = total
                    if (total > MAX_AUDIO_BYTES) {
                        runCatching { resumeFile.delete(); metaFile.delete() }
                        error("Превышен лимит размера аудио")
                    }
                    output.write(buf, 0, read)
                    val now = System.currentTimeMillis()
                    if (onProgress != null && now - lastEmitMs >= 150L) {
                        lastEmitMs = now
                        val frac = if (expectedTotal > 0L) (total.toFloat() / expectedTotal.toFloat()).coerceIn(0f, 1f) else null
                        onProgress(total, expectedTotal, frac)
                    }
                }
            }
            output.fd.sync()
        }
        onProgress?.invoke(finalWritten, expectedTotal.takeIf { it > 0L } ?: finalWritten, 1f)
        val actualLen = resumeFile.length()
        if (actualLen < minBytes || (expectedTotal > 0L && actualLen < expectedTotal)) {
            error("Неполная загрузка ($actualLen из $expectedTotal байт)")
        }
        runCatching {
            Files.move(resumeFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.getOrElse {
            Files.move(resumeFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        runCatching { metaFile.delete() }
        return finalFile
    }

    private fun pickBestAudioStream(streams: List<AudioStream>, qualityMode: AudioQualityMode): AudioStream? {
        return streams.maxByOrNull { stream ->
            val suffix = stream.format?.suffix?.lowercase().orEmpty()
            scoreAudioStreamFormat(suffix, stream.averageBitrate, qualityMode)
        }
    }

    private fun detectExtension(stream: AudioStream): String {
        val rawSuffix = stream.format?.suffix?.lowercase().orEmpty()
        return when (rawSuffix) {
            "m4a", "mp4" -> "m4a"
            "mp3" -> "mp3"
            "flac" -> "flac"
            "ogg", "oga" -> "ogg"
            "webm" -> "webm"
            "opus" -> "webm"
            else -> rawSuffix.ifBlank { "m4a" }
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val EXT_X_MAP_URI_RE = Regex("""URI="([^"]+)"""")
        private val CONTENT_RANGE_RE = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

        fun safeTrackFileId(rawId: String): String {
            val cleaned = rawId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_")
                .trim('_')
                .take(48)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(rawId.toByteArray(Charsets.UTF_8))
                .take(6)
                .joinToString("") { "%02x".format(it) }
            return if (cleaned.isNotBlank()) "${cleaned}_$digest" else "tr_$digest"
        }

        fun parseContentRange(header: String?): ContentRangeInfo? {
            if (header.isNullOrBlank()) return null
            val m = CONTENT_RANGE_RE.find(header.trim()) ?: return null
            val start = m.groupValues[1].toLongOrNull() ?: return null
            val end = m.groupValues[2].toLongOrNull() ?: return null
            val total = m.groupValues[3].toLongOrNull() ?: return null
            if (start < 0L || end < start || total <= end) return null
            return ContentRangeInfo(start, end, total)
        }

        fun resolveRelativeUrl(baseUrl: String, target: String): String? {
            val trimmed = target.trim()
            if (trimmed.isBlank()) return null
            if (trimmed.startsWith("https://", ignoreCase = true)) return trimmed
            val base = baseUrl.toHttpUrlOrNull() ?: return null
            return base.resolve(trimmed)?.toString()
        }

        fun parseHlsMediaPlaylist(baseUrl: String, m3u8Text: String): HlsPlaylistData {
            var mapUrl: String? = null
            var encrypted = false
            val segments = mutableListOf<String>()
            for (rawLine in m3u8Text.lines()) {
                val line = rawLine.trim()
                if (line.isBlank()) continue
                if (line.startsWith("#EXT-X-KEY", ignoreCase = true) && !line.contains("METHOD=NONE", ignoreCase = true)) {
                    encrypted = true
                } else if (line.startsWith("#EXT-X-MAP", ignoreCase = true)) {
                    val rawUri = EXT_X_MAP_URI_RE.find(line)?.groupValues?.getOrNull(1)
                    if (rawUri != null) mapUrl = resolveRelativeUrl(baseUrl, rawUri)
                } else if (!line.startsWith("#")) {
                    resolveRelativeUrl(baseUrl, line)?.let { segments += it }
                }
            }
            return HlsPlaylistData(mapUrl = mapUrl, segmentUrls = segments, encrypted = encrypted)
        }

        fun scoreAudioStreamFormat(
            suffix: String,
            averageBitrateKbps: Int,
            qualityMode: AudioQualityMode
        ): Double {
            val s = suffix.lowercase()
            val br = if (averageBitrateKbps in 1..1500) averageBitrateKbps.toDouble() else 64.0
            return when (qualityMode) {
                AudioQualityMode.MAX_QUALITY -> {
                    val mult = when (s) {
                        "flac" -> 2.0
                        "m4a", "mp4", "aac" -> 1.30
                        "mp3" -> 1.20
                        "ogg", "oga" -> 1.15
                        "opus", "webm" -> 1.15
                        else -> 0.8
                    }
                    br * mult
                }
                AudioQualityMode.COMPATIBLE -> {
                    val base = when (s) {
                        "m4a", "mp4", "aac" -> 10_000.0
                        "mp3" -> 9_000.0
                        "flac" -> 5_000.0
                        else -> 0.0
                    }
                    base + br
                }
                AudioQualityMode.DATA_SAVER -> {
                    if (br <= 136.0) 10_000.0 + br else 1_000.0 - br
                }
            }
        }
        private const val MAX_AUDIO_BYTES = 80L * 1024L * 1024L
        private const val MAX_STREAM_WALL_MS = 10L * 60L * 1000L
        private val BLOCKED_CONTENT_TYPES = listOf("mpegurl", "dash", "text/", "html", "json", "xml")
        private val NUMERIC_ID_RE = Regex("""\d+""")

        fun dedupCrossResults(items: List<CrossSearchResult>): List<CrossSearchResult> {
            val seenFullKeys = HashSet<String>()
            val seenPerSource = HashMap<String, MutableList<Long>>()
            val out = ArrayList<CrossSearchResult>(items.size)
            for (item in items) {
                val base = "${TrackMatcher.normalize(item.artist)}|${TrackMatcher.normalize(item.title)}"
                val perSourceKey = "${item.source}|$base"
                val prevDurs = seenPerSource.getOrPut(perSourceKey) { mutableListOf() }
                if (prevDurs.any { kotlin.math.abs(it - item.durationSec) <= 3L }) continue
                val isPreview = item.source == "Deezer" || (item.source == "SoundCloud" && item.durationSec in 28L..31L)
                if (isPreview && base in seenFullKeys) continue
                prevDurs += item.durationSec
                if (!isPreview && base.isNotBlank()) seenFullKeys += base
                out += item
            }
            return out
        }

        val publicOnlyDns: Dns get() = UrlSafety.publicOnlyDns

        fun isAllowedVkStreamUrl(raw: String): Boolean = UrlSafety.isAllowedVkStreamUrl(raw)

        fun isSafePublicHttpsUrl(raw: String, vkHostsOnly: Boolean): Boolean =
            UrlSafety.isSafePublicHttpsUrl(raw, vkHostsOnly)

        fun isPublicRoutableAddress(addr: InetAddress): Boolean =
            UrlSafety.isPublicRoutableAddress(addr)

        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        private const val YT_ANDROID_UA =
            "com.google.android.youtube/19.29.37 (Linux; U; Android 14; en_US) gzip"
        private const val YT_IOS_UA =
            "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"
        private const val YT_TV_UA =
            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"

        fun isGoogleVideoUrl(rawUrl: String): Boolean {
            val host = rawUrl.toHttpUrlOrNull()?.host?.lowercase().orEmpty()
            return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
        }

        fun userAgentForStreamUrl(rawUrl: String): String {
            val httpUrl = rawUrl.toHttpUrlOrNull() ?: return CHROME_UA
            val host = httpUrl.host.lowercase()
            if (host != "googlevideo.com" && !host.endsWith(".googlevideo.com")) {
                return CHROME_UA
            }
            val clientParam = httpUrl.queryParameter("c")?.uppercase().orEmpty()
            return when {
                clientParam.startsWith("ANDROID") -> YT_ANDROID_UA
                clientParam.startsWith("IOS") -> YT_IOS_UA
                clientParam.startsWith("TV") -> YT_TV_UA
                clientParam.startsWith("WEB") || clientParam == "MWEB" -> CHROME_UA
                else -> YT_ANDROID_UA
            }
        }

        fun extraHeadersForStreamUrl(rawUrl: String): Map<String, String> {
            val httpUrl = rawUrl.toHttpUrlOrNull() ?: return emptyMap()
            val host = httpUrl.host.lowercase()
            if (host != "googlevideo.com" && !host.endsWith(".googlevideo.com")) {
                return emptyMap()
            }
            val clientParam = httpUrl.queryParameter("c")?.uppercase().orEmpty()
            val headers = LinkedHashMap<String, String>()
            headers["Accept"] = "*/*"
            headers["Accept-Encoding"] = "identity"
            if (clientParam.startsWith("WEB") || clientParam == "MWEB") {
                headers["Origin"] = "https://www.youtube.com"
                headers["Referer"] = "https://www.youtube.com/"
            }
            return headers
        }
    }
}
