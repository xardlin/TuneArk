package com.savewave.desktop.healer

import com.savewave.app.healer.CoreAudioHealer
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.healer.DownloadErrorClassifier
import com.savewave.app.healer.HealResolution
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.MatchCandidate
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.OkHttpDownloader
import com.savewave.desktop.DesktopTrackStore
import com.savewave.desktop.media.DesktopArtworkAndLyrics
import com.savewave.desktop.media.DesktopTagWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DesktopTrackDownloadProgress(
    val stage: String,
    val bytesRead: Long = 0L,
    val totalBytes: Long = -1L,
    val fraction: Float? = null
) {
    val resolvedFraction: Float?
        get() = (fraction ?: if (totalBytes > 0L) bytesRead.toFloat() / totalBytes.toFloat() else null)
            ?.coerceIn(0f, 1f)

    val percent: Int?
        get() = resolvedFraction?.times(100f)?.toInt()
}

data class DesktopHealQueueState(
    val isRunning: Boolean = false,
    val total: Int = 0,
    val completed: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val activeTrackLabel: String = "",
    val currentStage: String = "",
    val activeTrackIds: Set<String> = emptySet()
)

/**
 * Bounded-concurrency Audio Healer & offline track downloader for Desktop.
 * Supports direct Yandex Music streams (with OAuth token), direct VK audio URLs,
 * and SoundCloud/YouTube studio-version recovery via CoreAudioHealer + atomic tag/cover embedding.
 */
class DesktopHealManager(
    private val store: DesktopTrackStore,
    private val artworkRepo: DesktopArtworkAndLyrics,
    private val httpClient: OkHttpClient = defaultClient()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val healer = CoreAudioHealer(httpClient)
    private val ymImporter = YandexMusicImporter(httpClient)
    private val gate = Semaphore(4)

    private val _queueState = MutableStateFlow(DesktopHealQueueState())
    val queueState: StateFlow<DesktopHealQueueState> = _queueState.asStateFlow()

    private val _trackProgress = MutableStateFlow<Map<String, DesktopTrackDownloadProgress>>(emptyMap())
    val trackProgress: StateFlow<Map<String, DesktopTrackDownloadProgress>> = _trackProgress.asStateFlow()

    private val inFlightIds = ConcurrentHashMap.newKeySet<String>()
    private val singleJobs = ConcurrentHashMap.newKeySet<Job>()
    private val batchGen = AtomicLong(0L)

    @Volatile
    private var batchJob: Job? = null

    private fun ensureNewPipe() {
        if (newPipeInitialized) return
        synchronized(initLock) {
            if (!newPipeInitialized) {
                NewPipe.init(OkHttpDownloader(httpClient))
                newPipeInitialized = true
            }
        }
    }

    suspend fun searchOnline(query: String): List<CrossSearchResult> {
        ensureNewPipe()
        val ymHasAuth = store.loadSecrets().ymOAuthToken.isNotBlank()
        return healer.searchAcrossServices(query, ymHasAuth = ymHasAuth)
    }

    fun healSingle(
        track: TrackItem,
        onDone: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        if (track.isPlayableOffline) {
            onDone(true, "Трек уже доступен офлайн")
            return
        }
        if (!inFlightIds.add(track.id)) return
        val label = "${track.artist} — ${track.title}"
        _queueState.update { st ->
            st.copy(
                isRunning = true,
                total = if (st.isRunning) st.total + 1 else 1,
                activeTrackLabel = label,
                currentStage = "Поиск источника…",
                activeTrackIds = st.activeTrackIds + track.id
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val res = try {
                gate.withPermit { healOneInternal(track) }
            } finally {
                inFlightIds.remove(track.id)
                _queueState.update { st ->
                    val nextActive = st.activeTrackIds - track.id
                    if (inFlightIds.isEmpty() && batchJob?.isActive != true) {
                        DesktopHealQueueState()
                    } else {
                        st.copy(completed = (st.completed + 1).coerceAtMost(st.total.coerceAtLeast(1)), activeTrackIds = nextActive)
                    }
                }
            }
            res.onSuccess { src -> onDone(true, "Скачано: $label ($src)") }
                .onFailure { err -> onDone(false, "Не удалось скачать «${track.title}»: ${err.message}") }
        }
        singleJobs.add(job)
        job.invokeOnCompletion {
            inFlightIds.remove(track.id)
            singleJobs.remove(job)
        }
        job.start()
    }

    fun healBatch(
        tracks: List<TrackItem>,
        onFinished: (succeeded: Int, failed: Int) -> Unit = { _, _ -> }
    ) {
        val pending = tracks.filter { !it.isPlayableOffline }
        if (pending.isEmpty()) {
            onFinished(0, 0)
            return
        }
        val myGen = batchGen.incrementAndGet()
        val prevBatch = batchJob
        val total = pending.size
        val doneCount = AtomicInteger(0)
        val okCount = AtomicInteger(0)
        val failCount = AtomicInteger(0)

        _queueState.value = DesktopHealQueueState(
            isRunning = true,
            total = total,
            completed = 0,
            succeeded = 0,
            failed = 0,
            activeTrackLabel = "${pending.first().artist} — ${pending.first().title}",
            currentStage = "Подготовка очереди ($total тр.)…",
            activeTrackIds = inFlightIds.toSet()
        )

        val nextJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                prevBatch?.cancelAndJoin()
                currentCoroutineContext().ensureActive()
                coroutineScope {
                    pending.map { tr ->
                        async {
                            if (!inFlightIds.add(tr.id)) {
                                doneCount.incrementAndGet()
                                return@async
                            }
                            try {
                                gate.withPermit {
                                    currentCoroutineContext().ensureActive()
                                    val label = "${tr.artist} — ${tr.title}"
                                    if (batchGen.get() == myGen) {
                                        _queueState.update {
                                            it.copy(
                                                activeTrackLabel = label,
                                                currentStage = "Поиск и загрузка…",
                                                activeTrackIds = it.activeTrackIds + tr.id
                                            )
                                        }
                                    }
                                    val res = healOneInternal(tr)
                                    if (res.isSuccess) okCount.incrementAndGet() else failCount.incrementAndGet()
                                }
                            } finally {
                                inFlightIds.remove(tr.id)
                                val d = doneCount.incrementAndGet()
                                if (batchGen.get() == myGen) {
                                    _queueState.update {
                                        it.copy(
                                            completed = d,
                                            succeeded = okCount.get(),
                                            failed = failCount.get(),
                                            activeTrackIds = it.activeTrackIds - tr.id
                                        )
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (batchGen.get() == myGen) {
                    onFinished(okCount.get(), failCount.get())
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (batchGen.get() == myGen) {
                    batchJob = null
                    if (inFlightIds.isEmpty()) {
                        _queueState.value = DesktopHealQueueState()
                    }
                }
            }
        }
        batchJob = nextJob
        nextJob.start()
    }

    fun cancelAll() {
        batchGen.incrementAndGet()
        batchJob?.cancel()
        batchJob = null
        singleJobs.toList().forEach { it.cancel() }
        singleJobs.clear()
        _queueState.value = DesktopHealQueueState()
        _trackProgress.value = emptyMap()
    }

    fun dispose() {
        cancelAll()
        scope.cancel()
    }

    private suspend fun healOneInternal(track: TrackItem): Result<String> {
        val onDlProgress: (Long, Long, Float?) -> Unit = { read, total, frac ->
            _trackProgress.update { it + (track.id to DesktopTrackDownloadProgress("Скачивание", read, total, frac)) }
        }
        return try {
            currentCoroutineContext().ensureActive()
            store.markTrackHealing(track.id)
            _trackProgress.update { it + (track.id to DesktopTrackDownloadProgress("Подключение")) }
            ensureNewPipe()
            val ymToken = store.loadSecrets().ymOAuthToken.trim()
            val qualityMode = store.state.value.qualityMode
            val destDir = store.audioDir.apply { mkdirs() }
            var downloaded: Triple<File, String, String>? = null
            var lastErrMsg: String? = null
            val failedUrls = HashSet<String>()
            val failedSources = HashSet<String>()

            fun recordSourceFail(source: String, url: String?, err: Throwable?) {
                if (!url.isNullOrBlank()) failedUrls += url
                failedSources += source.lowercase()
                val classified = if (err != null) DownloadErrorClassifier.classify(err, source) else null
                val msg = classified?.userMessage ?: "$source: ошибка загрузки"
                lastErrMsg = msg
                DiagnosticsLog.record("DESKTOP_HEAL", "${track.artist} - ${track.title} | $msg (${err?.javaClass?.simpleName ?: "null"})")
            }

            // 1. Direct Yandex Music stream when OAuth token + ymTrackId available
            if (ymToken.isNotBlank() && !track.ymTrackId.isNullOrBlank()) {
                currentCoroutineContext().ensureActive()
                val direct = ymImporter.resolveDirectStream(track.ymTrackId!!, ymToken, "", qualityMode)
                if (direct != null) {
                    currentCoroutineContext().ensureActive()
                    var ymRes = healer.downloadGenericDirectAudio(direct.url, destDir, track.id, direct.ext, onProgress = onDlProgress)
                    if (ymRes.isFailure && ymRes.exceptionOrNull()?.let { DownloadErrorClassifier.classify(it, "Яндекс").isTransient } == true) {
                        delay(700L)
                        ymRes = healer.downloadGenericDirectAudio(direct.url, destDir, track.id, direct.ext, onProgress = onDlProgress)
                    }
                    ymRes.onSuccess { (file, ext) ->
                        if (DesktopTagWriter.verifyAudioFile(file).isSuccess) {
                            downloaded = Triple(file, ext, "Яндекс (${direct.bitrateKbps}k)")
                        } else {
                            runCatching { file.delete() }
                            recordSourceFail("Яндекс", track.healedUrl, IllegalStateException("Повреждённый аудиофайл"))
                        }
                    }.onFailure { recordSourceFail("Яндекс", track.healedUrl, it) }
                } else {
                    recordSourceFail("Яндекс", track.healedUrl, IllegalStateException("ЯМ поток недоступен (проверьте подписку/вход)"))
                }
            }

            // 2. Direct VK audio URL if present and valid
            if (downloaded == null && !track.directStreamUrl.isNullOrBlank() &&
                CoreAudioHealer.isAllowedVkStreamUrl(track.directStreamUrl!!)
            ) {
                currentCoroutineContext().ensureActive()
                healer.downloadDirectAudioFile(track.directStreamUrl!!, destDir, track.id, onProgress = onDlProgress)
                    .onSuccess { (file, ext) ->
                        if (DesktopTagWriter.verifyAudioFile(file).isSuccess) {
                            downloaded = Triple(file, ext, "ВК")
                        } else {
                            runCatching { file.delete() }
                            recordSourceFail("ВК", track.directStreamUrl, IllegalStateException("Повреждённый аудиофайл"))
                        }
                    }.onFailure { recordSourceFail("ВК", track.directStreamUrl, it) }
            }

            // 2.5 Direct stream URL from online search result (YouTube / SoundCloud)
            val directCandUrl = track.healedUrl?.trim()
            if (downloaded == null && !directCandUrl.isNullOrBlank() &&
                CoreAudioHealer.isSafePublicHttpsUrl(directCandUrl, vkHostsOnly = false) &&
                (directCandUrl.contains("youtube.com", true) || directCandUrl.contains("youtu.be", true) || directCandUrl.contains("soundcloud.com", true))
            ) {
                val directSrc = when {
                    directCandUrl.contains("soundcloud.com", true) -> "SoundCloud"
                    directCandUrl.contains("youtube.com", true) || directCandUrl.contains("youtu.be", true) -> "YouTube"
                    else -> track.healedSource ?: "Онлайн"
                }
                currentCoroutineContext().ensureActive()
                var directRes = healer.downloadAudioToFile(directCandUrl, destDir, track.id, qualityMode, onProgress = onDlProgress)
                if (directRes.isFailure && directRes.exceptionOrNull()?.let { DownloadErrorClassifier.classify(it, directSrc).isTransient } == true) {
                    delay(700L)
                    directRes = healer.downloadAudioToFile(directCandUrl, destDir, track.id, qualityMode, onProgress = onDlProgress)
                }
                directRes.onSuccess { (file, ext) ->
                    if (DesktopTagWriter.verifyAudioFile(file).isSuccess) {
                        downloaded = Triple(file, ext, directSrc)
                    } else {
                        runCatching { file.delete() }
                        recordSourceFail(directSrc, directCandUrl, IllegalStateException("Повреждённый аудиофайл"))
                    }
                }.onFailure { recordSourceFail(directSrc, directCandUrl, it) }
            }

            // 3. Cross-platform studio match (Yandex / SoundCloud / YouTube) with source-aware fallback
            if (downloaded == null) {
                currentCoroutineContext().ensureActive()
                _trackProgress.update { it + (track.id to DesktopTrackDownloadProgress("Поиск")) }
                val res = healer.findReplacements(
                    track = track,
                    preferSoundCloud = false,
                    ymHasAuth = ymToken.isNotBlank() && "яндекс" !in failedSources
                )
                currentCoroutineContext().ensureActive()
                val rawCandidates: List<MatchCandidate> = when (res) {
                    is HealResolution.AutoMatched -> res.alternatives.ifEmpty { listOf(res.candidate) }
                    is HealResolution.NeedsConfirmation -> res.candidates
                    is HealResolution.Unresolved -> {
                        val msg = lastErrMsg ?: res.reason
                        store.markTrackHealError(track.id, msg)
                        return Result.failure(IllegalStateException(msg))
                    }
                }
                val orderedCandidates = prioritizeFallbackCandidates(rawCandidates, failedUrls, failedSources)

                for (cand in orderedCandidates.take(5)) {
                    currentCoroutineContext().ensureActive()
                    _trackProgress.update { it + (track.id to DesktopTrackDownloadProgress("Подключение (${cand.source})")) }
                    val dlRes = if (cand.source == "Яндекс" && ymToken.isNotBlank() && !cand.ymTrackId.isNullOrBlank()) {
                        val direct = ymImporter.resolveDirectStream(cand.ymTrackId!!, ymToken, "", qualityMode)
                        if (direct != null) {
                            healer.downloadGenericDirectAudio(direct.url, destDir, track.id, direct.ext, onProgress = onDlProgress)
                        } else Result.failure(IllegalStateException("ЯМ поток недоступен"))
                    } else if (!cand.directStreamUrl.isNullOrBlank()) {
                        healer.downloadGenericDirectAudio(cand.directStreamUrl!!, destDir, track.id, onProgress = onDlProgress)
                    } else {
                        healer.downloadAudioToFile(cand.url, destDir, track.id, qualityMode, onProgress = onDlProgress)
                    }

                    val pair = dlRes.getOrNull()
                    if (pair != null) {
                        val (file, ext) = pair
                        val verify = DesktopTagWriter.verifyAudioFile(file)
                        if (verify.isSuccess) {
                            downloaded = Triple(file, ext, cand.source)
                            break
                        } else {
                            runCatching { file.delete() }
                            recordSourceFail(cand.source, cand.url, verify.exceptionOrNull())
                        }
                    } else {
                        recordSourceFail(cand.source, cand.url, dlRes.exceptionOrNull())
                    }
                }
            }

            currentCoroutineContext().ensureActive()
            val result = downloaded ?: run {
                val msg = lastErrMsg ?: "Не удалось скачать аудио"
                store.markTrackHealError(track.id, msg)
                return Result.failure(IllegalStateException(msg))
            }

            val (file, ext, sourceLabel) = result
            _trackProgress.update { it + (track.id to DesktopTrackDownloadProgress("Теги", fraction = 1f)) }
            val playlistName = store.state.value.playlists.firstOrNull { it.id == track.playlistId }?.name
            DesktopTagWriter.writeTagsAndArtAtomic(
                audioFile = file,
                ext = ext,
                track = track,
                albumFallback = playlistName,
                artworkRepo = artworkRepo
            )
            store.markTrackHealed(track.id, file, ext, sourceLabel)
            Result.success(sourceLabel)
        } catch (ce: CancellationException) {
            store.updateTrack(track.id) { t ->
                if (t.status == TrackStatus.HEALING) t.copy(status = TrackStatus.BLOCKED_NEEDS_HEAL) else t
            }
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "Ошибка загрузки"
            store.markTrackHealError(track.id, msg)
            Result.failure(t)
        } finally {
            _trackProgress.update { if (track.id in it) it - track.id else it }
        }
    }

    companion object {
        private val initLock = Any()
        @Volatile
        private var newPipeInitialized = false

        internal fun prioritizeFallbackCandidates(
            candidates: List<MatchCandidate>,
            failedUrls: Set<String>,
            failedSources: Set<String>
        ): List<MatchCandidate> {
            val filtered = candidates.filter { it.url.isBlank() || it.url !in failedUrls }
            val freshSources = filtered.filter { it.source.lowercase() !in failedSources }
            val retrySources = filtered.filter { it.source.lowercase() in failedSources }.distinctBy { it.source.lowercase() }
            return freshSources + retrySources
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
