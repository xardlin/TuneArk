package com.savewave.app.healer

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.savewave.app.data.AtomicFiles
import com.savewave.app.network.SafeHttpTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.coroutines.CoroutineContext

data class YoutubeFormatOption(
    val id: String,
    val isVideo: Boolean,
    val title: String,
    val subtitle: String,
    val containerExt: String,
    val primaryUrl: String,
    val pairedAudioUrl: String? = null,
    val needsMuxing: Boolean = false
)

data class YoutubeMediaOptions(
    val pageUrl: String,
    val title: String,
    val author: String,
    val durationSec: Long,
    val coverUrl: String?,
    val audioOptions: List<YoutubeFormatOption>,
    val videoOptions: List<YoutubeFormatOption>
)

sealed class DownloadedYoutubeMedia {
    data class Audio(val file: File, val ext: String) : DownloadedYoutubeMedia()
    data class Video(val contentUri: Uri, val displayName: String, val sizeBytes: Long) : DownloadedYoutubeMedia()
}

class YoutubeMediaDownloader(private val client: OkHttpClient) {

    suspend fun inspectYoutubeUrl(rawUrl: String): Result<YoutubeMediaOptions> = withContext(Dispatchers.IO) {
        try {
            val clean = rawUrl.trim()
            require(AudioHealer.isSafePublicHttpsUrl(clean, vkHostsOnly = false)) {
                "Некорректная или небезопасная ссылка YouTube"
            }
            val info = withTimeoutOrNull(35_000L) {
                runInterruptible { StreamInfo.getInfo(clean) }
            } ?: throw IOException("Таймаут получения потоков YouTube")

            val dur = info.duration.coerceAtLeast(0L)
            val cover = info.thumbnails.maxByOrNull { it.width }?.url
                ?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }

            val allHttpAudio = info.audioStreams.orEmpty()
                .filter { !it.content.isNullOrBlank() && AudioHealer.isSafePublicHttpsUrl(it.content, false) }
            val progressiveAudio = allHttpAudio
                .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .ifEmpty { allHttpAudio.filter { it.deliveryMethod != DeliveryMethod.HLS } }

            val audioOptions = progressiveAudio
                .sortedByDescending { it.averageBitrate }
                .distinctBy { "${it.format?.suffix?.lowercase()}_${it.averageBitrate / 16}" }
                .mapIndexed { idx, a ->
                    val ext = normalizeAudioExt(a)
                    val codecLabel = when (ext) {
                        "m4a" -> "M4A (AAC)"
                        "webm" -> "WebM (Opus)"
                        else -> ext.uppercase()
                    }
                    val br = a.averageBitrate.coerceAtLeast(0)
                    val sizeNote = formatEstimatedSize(br, dur)
                    YoutubeFormatOption(
                        id = "aud_$idx",
                        isVideo = false,
                        title = "$codecLabel • ${if (br > 0) "$br kbps" else "поток"}",
                        subtitle = sizeNote,
                        containerExt = ext,
                        primaryUrl = a.content
                    )
                }

            val bestM4a = progressiveAudio
                .filter { normalizeAudioExt(it) == "m4a" }
                .maxByOrNull { it.averageBitrate }

            val muxedVideos = info.videoStreams.orEmpty()
                .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.content.isNullOrBlank() }
                .filter { AudioHealer.isSafePublicHttpsUrl(it.content, false) }
                .filter { (it.format?.suffix?.lowercase() ?: "mp4") == "mp4" }
                .map { v ->
                    val res = v.resolution.orEmpty().ifBlank { "360p" }
                    val br = v.bitrate.coerceAtLeast(0) / 1000
                    YoutubeFormatOption(
                        id = "prog_${res}_${v.fps}",
                        isVideo = true,
                        title = "MP4 $res (быстро)",
                        subtitle = "Готовый MP4 со звуком" + if (br > 0) " • ~${formatEstimatedSize(br, dur)}" else "",
                        containerExt = "mp4",
                        primaryUrl = v.content,
                        pairedAudioUrl = null,
                        needsMuxing = false
                    )
                }

            val adaptiveAvcVideos = if (bestM4a != null) {
                info.videoOnlyStreams.orEmpty()
                    .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && !it.content.isNullOrBlank() }
                    .filter { AudioHealer.isSafePublicHttpsUrl(it.content, false) }
                    .filter { isCompatibleAvcMp4(it) }
                    .sortedWith(compareByDescending<VideoStream> { parseHeight(it.resolution) }.thenByDescending { it.fps })
                    .distinctBy { "${parseHeight(it.resolution)}_${it.fps >= 50}" }
                    .mapIndexed { idx, v ->
                        val res = v.resolution.orEmpty().ifBlank { "${parseHeight(v.resolution)}p" }
                        val fpsNote = if (v.fps >= 50) " ${v.fps}fps" else ""
                        val totalKbps = (v.bitrate.coerceAtLeast(0) / 1000) + bestM4a.averageBitrate.coerceAtLeast(128)
                        YoutubeFormatOption(
                            id = "adp_${idx}_${res}",
                            isVideo = true,
                            title = "MP4 $res$fpsNote (HD + звук)",
                            subtitle = "H.264 + AAC • ${formatEstimatedSize(totalKbps, dur)}",
                            containerExt = "mp4",
                            primaryUrl = v.content,
                            pairedAudioUrl = bestM4a.content,
                            needsMuxing = true
                        )
                    }
            } else {
                emptyList()
            }

            val combinedVideos = (adaptiveAvcVideos + muxedVideos)
                .distinctBy { "${parseHeight(it.title)}_${it.needsMuxing}_${it.title.contains("fps")}" }
                .sortedWith(compareByDescending<YoutubeFormatOption> { parseHeight(it.title) }.thenBy { it.needsMuxing })

            require(audioOptions.isNotEmpty() || combinedVideos.isNotEmpty()) {
                "YouTube не вернул доступных потоков для этого ролика"
            }

            Result.success(
                YoutubeMediaOptions(
                    pageUrl = clean,
                    title = info.name.orEmpty().ifBlank { "YouTube" },
                    author = info.uploaderName.orEmpty().ifBlank { "YouTube" },
                    durationSec = dur,
                    coverUrl = cover,
                    audioOptions = audioOptions,
                    videoOptions = combinedVideos
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun findMatchingOption(fresh: YoutubeMediaOptions, desired: YoutubeFormatOption): YoutubeFormatOption? {
        val pool = if (desired.isVideo) fresh.videoOptions else fresh.audioOptions
        if (pool.isEmpty()) return null
        return pool.firstOrNull { it.id == desired.id }
            ?: pool.firstOrNull { it.title == desired.title && it.containerExt == desired.containerExt }
            ?: pool.firstOrNull {
                it.containerExt.equals(desired.containerExt, ignoreCase = true) &&
                    (!desired.isVideo || parseHeight(it.title) == parseHeight(desired.title))
            }
            ?: pool.firstOrNull { it.containerExt.equals(desired.containerExt, ignoreCase = true) }
            ?: pool.first()
    }

    suspend fun downloadOption(
        context: Context,
        media: YoutubeMediaOptions,
        option: YoutubeFormatOption,
        audioDestDir: File,
        audioTrackId: String,
        onProgress: (stage: String, bytesRead: Long, totalBytes: Long) -> Unit
    ): Result<DownloadedYoutubeMedia> = withContext(Dispatchers.IO) {
        val cacheTmpFiles = mutableListOf<File>()
        try {
            val ctx = currentCoroutineContext()
            var activeOption = option
            for (reextractPass in 0..1) {
                try {
                    if (!activeOption.isVideo) {
                        audioDestDir.mkdirs()
                        val safeId = audioTrackId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_").take(40).ifBlank { "audio" }
                        val targetFile = File(audioDestDir, "yt_$safeId.${activeOption.containerExt}")
                        onProgress("Скачиваем аудио (${activeOption.title})…", 0L, 0L)
                        downloadStreamToFile(activeOption.primaryUrl, targetFile, MAX_VIDEO_BYTES, ctx) { r, tot ->
                            onProgress("Скачиваем аудио (${activeOption.title})…", r, tot)
                        }
                        return@withContext Result.success(DownloadedYoutubeMedia.Audio(targetFile, activeOption.containerExt))
                    }

                    val finalTmp = File(context.cacheDir, "yt_out_${UUID.randomUUID()}.mp4").also { cacheTmpFiles += it }
                    if (!activeOption.needsMuxing || activeOption.pairedAudioUrl.isNullOrBlank()) {
                        onProgress("Скачиваем видео (${activeOption.title})…", 0L, 0L)
                        downloadStreamToFile(activeOption.primaryUrl, finalTmp, MAX_VIDEO_BYTES, ctx) { r, tot ->
                            onProgress("Скачиваем видео (${activeOption.title})…", r, tot)
                        }
                    } else {
                        val vidTmp = File(context.cacheDir, "yt_vid_${UUID.randomUUID()}.mp4").also { cacheTmpFiles += it }
                        val audTmp = File(context.cacheDir, "yt_aud_${UUID.randomUUID()}.m4a").also { cacheTmpFiles += it }
                        onProgress("Скачиваем видеопоток (${activeOption.title})…", 0L, 0L)
                        downloadStreamToFile(activeOption.primaryUrl, vidTmp, MAX_VIDEO_BYTES, ctx) { r, tot ->
                            onProgress("Скачиваем видеопоток (${activeOption.title})…", r, tot)
                        }
                        onProgress("Скачиваем звуковую дорожку…", 0L, 0L)
                        downloadStreamToFile(activeOption.pairedAudioUrl!!, audTmp, MAX_AUDIO_BYTES, ctx) { r, tot ->
                            onProgress("Скачиваем звуковую дорожку…", r, tot)
                        }
                        onProgress("Склеиваем видео + звук (MP4)…", 0L, 0L)
                        muxMp4Tracks(vidTmp, audTmp, finalTmp, ctx)
                    }

                    val displayName = sanitizeFileName("${media.author} - ${media.title}") + ".mp4"
                    onProgress("Сохраняем в Фильмы / TuneArk…", finalTmp.length(), finalTmp.length())
                    val savedUri = saveMp4ToMovies(context, finalTmp, displayName)
                    return@withContext Result.success(DownloadedYoutubeMedia.Video(savedUri, displayName, finalTmp.length()))
                } catch (forbidden: HttpForbiddenException) {
                    if (reextractPass == 0) {
                        onProgress("Обновляем ссылку YouTube (${forbidden.code})…", 0L, 0L)
                        val refreshed = inspectYoutubeUrl(media.pageUrl).getOrNull()
                        val matched = refreshed?.let { findMatchingOption(it, activeOption) }
                        if (matched != null) {
                            activeOption = matched
                            continue
                        }
                    }
                    throw forbidden
                }
            }
            Result.failure(IOException("Не удалось скачать поток YouTube"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cacheTmpFiles.forEach { runCatching { if (it.exists()) it.delete() } }
        }
    }

    private suspend fun downloadStreamToFile(
        url: String,
        destFile: File,
        maxBytes: Long,
        ctx: CoroutineContext,
        onBytes: (Long, Long) -> Unit
    ) {
        try {
            downloadStreamSinglePass(url, destFile, maxBytes, ctx, onBytes)
        } catch (forbidden: HttpForbiddenException) {
            if (CoreAudioHealer.isGoogleVideoUrl(url)) {
                downloadChunkedRangeToFile(url, destFile, maxBytes, ctx, onBytes)
            } else {
                throw forbidden
            }
        }
    }

    private suspend fun downloadStreamSinglePass(
        url: String,
        destFile: File,
        maxBytes: Long,
        ctx: CoroutineContext,
        onBytes: (Long, Long) -> Unit
    ) {
        var cur = url
        for (hop in 0..5) {
            ctx.ensureActive()
            require(AudioHealer.isSafePublicHttpsUrl(cur, vkHostsOnly = false)) { "Заблокирован небезопасный URL" }
            val dlClient = SafeHttpTransfer.buildClientForUrl(
                baseClient = client,
                url = cur,
                connectTimeoutSec = 12L,
                readTimeoutSec = 25L,
                callTimeoutSec = 240L
            )
            val req = Request.Builder()
                .url(cur)
                .header("User-Agent", CoreAudioHealer.userAgentForStreamUrl(cur))
                .apply {
                    CoreAudioHealer.extraHeadersForStreamUrl(cur).forEach { (k, v) -> header(k, v) }
                }
                .build()
            var nextUrl: String? = null
            var finished = false
            coroutineScope {
                val call = dlClient.newCall(req)
                val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { runCatching { call.cancel() } }
                }
                try {
                    call.execute().use { resp ->
                        if (resp.code in 300..399) {
                            val loc = resp.header("Location") ?: error("Редирект без Location")
                            nextUrl = resp.request.url.resolve(loc)?.toString() ?: error("Некорректный редирект")
                            return@use
                        }
                        if (resp.code == 403 || resp.code == 410) {
                            throw HttpForbiddenException(resp.code, "HTTP ${resp.code}")
                        }
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body ?: error("Пустой ответ потока")
                        val total = body.contentLength()
                        if (total > maxBytes) error("Файл слишком большой (${total / (1024 * 1024)} МБ)")
                        val part = File(destFile.parentFile, "${destFile.name}.${UUID.randomUUID()}.part")
                        try {
                            var written = 0L
                            var lastReportMs = 0L
                            FileOutputStream(part).use { out ->
                                val inp = body.byteStream()
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    ctx.ensureActive()
                                    val r = inp.read(buf)
                                    if (r < 0) break
                                    if (r > 0) {
                                        written += r
                                        if (written > maxBytes) error("Превышен лимит размера")
                                        out.write(buf, 0, r)
                                        val now = System.currentTimeMillis()
                                        if (now - lastReportMs >= 150L) {
                                            lastReportMs = now
                                            onBytes(written, total)
                                        }
                                    }
                                }
                                out.fd.sync()
                            }
                            onBytes(written, total)
                            if (part.length() < 1024L || (total > 0L && part.length() < total)) {
                                error("Неполная загрузка (${part.length()} из $total)")
                            }
                            destFile.parentFile?.mkdirs()
                            AtomicFiles.moveReplacing(part, destFile)
                            finished = true
                        } finally {
                            if (part.exists()) part.delete()
                        }
                    }
                } finally {
                    watcher.cancel()
                }
            }
            if (finished) return
            if (nextUrl != null) cur = nextUrl!!
        }
        error("Превышен лимит редиректов")
    }

    private suspend fun downloadChunkedRangeToFile(
        url: String,
        destFile: File,
        maxBytes: Long,
        ctx: CoroutineContext,
        onBytes: (Long, Long) -> Unit
    ) {
        require(AudioHealer.isSafePublicHttpsUrl(url, vkHostsOnly = false)) { "Заблокирован небезопасный URL" }
        val dlClient = SafeHttpTransfer.buildClientForUrl(
            baseClient = client,
            url = url,
            connectTimeoutSec = 12L,
            readTimeoutSec = 25L,
            callTimeoutSec = 120L
        )
        val chunkSize = 2L * 1024L * 1024L
        val part = File(destFile.parentFile, "${destFile.name}.${UUID.randomUUID()}.part")
        var offset = 0L
        var expectedTotal = -1L
        var lastReportMs = 0L
        try {
            FileOutputStream(part).use { out ->
                val buf = ByteArray(32 * 1024)
                while (expectedTotal < 0L || offset < expectedTotal) {
                    ctx.ensureActive()
                    val end = if (expectedTotal > 0L) minOf(offset + chunkSize - 1L, expectedTotal - 1L) else (offset + chunkSize - 1L)
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", CoreAudioHealer.userAgentForStreamUrl(url))
                        .header("Range", "bytes=$offset-$end")
                        .apply {
                            CoreAudioHealer.extraHeadersForStreamUrl(url).forEach { (k, v) -> header(k, v) }
                        }
                        .build()
                    coroutineScope {
                        val call = dlClient.newCall(req)
                        val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                            try { awaitCancellation() } finally { runCatching { call.cancel() } }
                        }
                        try {
                            call.execute().use { resp ->
                                if (resp.code == 403 || resp.code == 410) {
                                    throw HttpForbiddenException(resp.code, "HTTP ${resp.code}")
                                }
                                if (resp.code != 206 && resp.code != 200) error("HTTP ${resp.code}")
                                val cr = CoreAudioHealer.parseContentRange(resp.header("Content-Range"))
                                if (resp.code == 206) {
                                    require(cr != null && cr.start == offset) { "Некорректный Content-Range" }
                                    if (expectedTotal < 0L) expectedTotal = cr.total
                                    else require(cr.total == expectedTotal) { "Размер потока изменился" }
                                } else {
                                    val len = resp.body?.contentLength() ?: -1L
                                    if (offset == 0L && len > 0L) expectedTotal = len
                                }
                                if (expectedTotal > maxBytes) error("Файл слишком большой (${expectedTotal / (1024 * 1024)} МБ)")
                                val inp = resp.body?.byteStream() ?: error("Пустой фрагмент потока")
                                var chunkRead = 0L
                                while (true) {
                                    ctx.ensureActive()
                                    val r = inp.read(buf)
                                    if (r < 0) break
                                    if (r > 0) {
                                        offset += r
                                        chunkRead += r
                                        if (offset > maxBytes) error("Превышен лимит размера")
                                        out.write(buf, 0, r)
                                        val now = System.currentTimeMillis()
                                        if (now - lastReportMs >= 150L) {
                                            lastReportMs = now
                                            onBytes(offset, expectedTotal)
                                        }
                                    }
                                }
                                if (chunkRead == 0L) error("Пустой фрагмент YouTube")
                                if (resp.code == 200 && expectedTotal < 0L) {
                                    expectedTotal = offset
                                }
                            }
                        } finally {
                            watcher.cancel()
                        }
                    }
                }
                out.fd.sync()
            }
            onBytes(offset, expectedTotal)
            if (part.length() < 1024L || (expectedTotal > 0L && part.length() != expectedTotal)) {
                error("Неполная загрузка (${part.length()} из $expectedTotal)")
            }
            destFile.parentFile?.mkdirs()
            AtomicFiles.moveReplacing(part, destFile)
        } finally {
            if (part.exists()) part.delete()
        }
    }

    private fun muxMp4Tracks(videoFile: File, audioFile: File, outFile: File, ctx: CoroutineContext) {
        val videoEx = MediaExtractor()
        val audioEx = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        var vSamples = 0L
        var aSamples = 0L
        try {
            videoEx.setDataSource(videoFile.absolutePath)
            audioEx.setDataSource(audioFile.absolutePath)

            val vTrackIdx = findTrackIndex(videoEx, "video/")
            val aTrackIdx = findTrackIndex(audioEx, "audio/")
            require(vTrackIdx >= 0 && aTrackIdx >= 0) { "Не найдены видео/аудио дорожки для склейки" }

            videoEx.selectTrack(vTrackIdx)
            audioEx.selectTrack(aTrackIdx)
            val vFormat = videoEx.getTrackFormat(vTrackIdx)
            val aFormat = audioEx.getTrackFormat(aTrackIdx)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVTrack = muxer.addTrack(vFormat)
            val outATrack = muxer.addTrack(aFormat)
            muxer.start()
            started = true

            val bufSize = maxOf(
                if (vFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) vFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0,
                1024 * 1024
            )
            val buf = ByteBuffer.allocateDirect(bufSize)
            val info = MediaCodec.BufferInfo()

            vSamples = copyExtractorTrack(videoEx, muxer, outVTrack, buf, info, ctx, enforceMonotonicPts = false)
            aSamples = copyExtractorTrack(audioEx, muxer, outATrack, buf, info, ctx, enforceMonotonicPts = true)
            require(vSamples > 0L && aSamples > 0L) { "Пустой поток при склейке MP4" }
            muxer.stop()
            started = false
        } finally {
            runCatching { videoEx.release() }
            runCatching { audioEx.release() }
            if (muxer != null) {
                if (started) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
        }
    }

    private fun copyExtractorTrack(
        ex: MediaExtractor,
        muxer: MediaMuxer,
        outTrack: Int,
        buf: ByteBuffer,
        info: MediaCodec.BufferInfo,
        ctx: CoroutineContext,
        enforceMonotonicPts: Boolean
    ): Long {
        var firstPts: Long? = null
        var lastPts = -1L
        var count = 0L
        while (true) {
            if ((count and 31L) == 0L) ctx.ensureActive()
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            val rawPts = ex.sampleTime
            if (firstPts == null) firstPts = rawPts
            var normPts = (rawPts - firstPts).coerceAtLeast(0L)
            if (enforceMonotonicPts && normPts <= lastPts) normPts = lastPts + 1L
            lastPts = normPts
            info.offset = 0
            info.size = size
            info.presentationTimeUs = normPts
            val sf = ex.sampleFlags
            var codecFlags = 0
            if ((sf and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
            if ((sf and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
            info.flags = codecFlags
            muxer.writeSampleData(outTrack, buf, info)
            ex.advance()
            count++
        }
        return count
    }

    private fun findTrackIndex(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun saveMp4ToMovies(context: Context, srcFile: File, displayName: String): Uri {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TuneArk")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Не удалось создать запись видео в MediaStore")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(srcFile).use { inp -> inp.copyTo(out) }
                } ?: error("Не удалось открыть поток записи MediaStore")
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                return uri
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }
        @Suppress("DEPRECATION")
        val moviesDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "TuneArk")
        moviesDir.mkdirs()
        val outFile = File(moviesDir, displayName)
        srcFile.copyTo(outFile, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("video/mp4"), null)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }

    companion object {
        private const val MAX_AUDIO_BYTES = 120L * 1024L * 1024L
        private const val MAX_VIDEO_BYTES = 900L * 1024L * 1024L

        fun isYoutubeVideoUrl(raw: String): Boolean {
            val s = raw.trim().lowercase()
            if (!s.startsWith("https://") && !s.startsWith("http://")) return false
            return s.contains("youtube.com/") || s.contains("youtu.be/") || s.contains("music.youtube.com/")
        }

        private fun normalizeAudioExt(a: AudioStream): String = when (a.format?.suffix?.lowercase().orEmpty()) {
            "m4a", "mp4" -> "m4a"
            "webm", "opus" -> "webm"
            else -> "m4a"
        }

        private fun isCompatibleAvcMp4(v: VideoStream): Boolean {
            val suffix = v.format?.suffix?.lowercase().orEmpty()
            val codec = v.codec.orEmpty().lowercase()
            if (suffix != "mp4") return false
            if (codec.startsWith("av01") || codec.startsWith("vp")) return false
            return codec.isBlank() || codec.startsWith("avc") || codec.startsWith("h264")
        }

        private fun parseHeight(label: String?): Int {
            val m = Regex("""(\d{3,4})p""").find(label.orEmpty()) ?: return 0
            return m.groupValues[1].toIntOrNull() ?: 0
        }

        private fun formatEstimatedSize(kbps: Int, durationSec: Long): String {
            if (kbps <= 0 || durationSec <= 0) return "адаптивное качество"
            val bytes = (kbps.toLong() * 1000L / 8L) * durationSec
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) "%.2f ГБ".format(mb / 1024.0) else "%.1f МБ".format(mb)
        }

        private fun sanitizeFileName(raw: String): String =
            raw.replace(Regex("""[\\/:*?"<>|]+"""), "_").replace(Regex("""\s+"""), " ").trim().take(80).ifBlank { "TuneArk_Video" }
    }
}
