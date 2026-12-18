package com.savewave.app.healer

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.savewave.app.R
import com.savewave.app.SaveWaveApp
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.MatchCandidate
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.vpn.BuiltInVpnManager
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class HealWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val playlistId = inputData.getString(KEY_PLAYLIST_ID)
        val singleTrackId = inputData.getString(KEY_SINGLE_TRACK_ID)
        val includeAvailable = inputData.getBoolean(KEY_INCLUDE_AVAILABLE, true)
        val retryUnresolved = inputData.getBoolean(KEY_RETRY_UNRESOLVED, false)
        val useQueue = inputData.getBoolean(KEY_USE_QUEUE, false)
        val cumulativeDone = inputData.getInt(KEY_CUMULATIVE_DONE, 0).coerceAtLeast(0)
        val inputGrandTotal = inputData.getInt(KEY_GRAND_TOTAL, 0).coerceAtLeast(0)
        val app = applicationContext as SaveWaveApp
        val store = app.trackStore
        if (!app.isNetworkAllowed()) {
            DiagnosticsLog.record("HEAL", "Пропущено: включён оффлайн-режим")
            return Result.success()
        }
        if (store.state.value.wifiOnlyDownloads && isMeteredConnection(applicationContext)) {
            DiagnosticsLog.record("HEAL", "Приостановлено: включён режим только по Wi-Fi")
            return Result.success()
        }
        val healer = AudioHealer(app.httpClient)
        val ymImporter = YandexMusicImporter(app.httpClient)
        val vkImporter = VkPlaylistImporter(app.httpClient)
        val qualityMode = store.state.value.qualityMode
        val ymToken = store.getYmToken()
        val ymCookie = store.getYmCookieHeader()
        val vkToken = store.getVkWebToken()
        val vkClientId = store.getVkClientId()
        val vkCookie = store.getVkCookieHeader()

        ensureChannel()
        runCatching { setForeground(createForegroundInfo("Подготовка загрузки…")) }

        val targets: List<TrackItem> = if (!singleTrackId.isNullOrBlank()) {
            store.state.value.tracks.filter { it.id == singleTrackId }
        } else if (useQueue) {
            val queuedIds = store.peekHealQueue(MAX_BATCH_SIZE).distinct()
            if (queuedIds.isEmpty()) emptyList()
            else {
                val byId = store.state.value.tracks.associateBy { it.id }
                val allQueuedTracks = queuedIds.mapNotNull { byId[it] }
                val active = allQueuedTracks.filter { !it.isPlayableOffline && it.status != TrackStatus.METADATA_UNKNOWN }
                val activeIdSet = active.mapTo(HashSet()) { it.id }
                val skipIds = queuedIds.filterNot { it in activeIdSet }
                if (skipIds.isNotEmpty()) store.removeFromHealQueue(skipIds)
                active
            }
        } else {
            store.state.value.tracks.filter { t ->
                (playlistId == null || t.playlistId == playlistId) &&
                    !t.isPlayableOffline &&
                    t.status != TrackStatus.NEEDS_CONFIRMATION &&
                    t.status != TrackStatus.METADATA_UNKNOWN &&
                    (retryUnresolved || t.status != TrackStatus.UNRESOLVED) &&
                    (includeAvailable || !t.originalAvailable)
            }.take(MAX_BATCH_SIZE)
        }

        if (targets.isEmpty()) {
            if (!isStopped && singleTrackId.isNullOrBlank() && useQueue && store.remainingHealQueueCount() > 0) {
                enqueueQueue(
                    context = applicationContext,
                    playlistId = playlistId,
                    append = true,
                    cumulativeDone = cumulativeDone,
                    grandTotal = inputGrandTotal
                )
            }
            return Result.success()
        }

        val doneCount = AtomicInteger(0)
        val ytFailStreak = AtomicInteger(0)
        val currentLabel = AtomicReference("")
        val inferredTotal = when {
            !singleTrackId.isNullOrBlank() -> targets.size
            useQueue -> (cumulativeDone + store.remainingHealQueueCount()).coerceAtLeast(cumulativeDone + targets.size)
            else -> {
                val allEligible = store.state.value.tracks.count { t ->
                    (playlistId == null || t.playlistId == playlistId) &&
                        !t.isPlayableOffline &&
                        t.status != TrackStatus.NEEDS_CONFIRMATION &&
                        t.status != TrackStatus.METADATA_UNKNOWN &&
                        (retryUnresolved || t.status != TrackStatus.UNRESOLVED) &&
                        (includeAvailable || !t.originalAvailable)
                }
                (cumulativeDone + allEligible).coerceAtLeast(cumulativeDone + targets.size)
            }
        }
        val effectiveGrandTotal = maxOf(inputGrandTotal, inferredTotal)
        val fastBatchMode = singleTrackId.isNullOrBlank() && effectiveGrandTotal > 10
        val directSem = Semaphore(6)
        val replaceSem = Semaphore(3)
        _batchStatus.value = BatchDownloadStatus(
            doneCount = cumulativeDone.coerceAtMost(effectiveGrandTotal),
            totalCount = effectiveGrandTotal,
            currentTrack = ""
        )

        try {
            coroutineScope {
                val ticker = launch {
                    while (isActive && !isStopped) {
                        val done = (cumulativeDone + doneCount.get()).coerceAtMost(effectiveGrandTotal)
                        val label = currentLabel.get()
                        _batchStatus.value = BatchDownloadStatus(
                            doneCount = done,
                            totalCount = effectiveGrandTotal,
                            currentTrack = label
                        )
                        val msg = if (label.isNotBlank()) "($done/$effectiveGrandTotal) $label" else "Загружено $done из $effectiveGrandTotal…"
                        runCatching { setForeground(createForegroundInfo(msg)) }
                        delay(500L)
                    }
                }

                val jobs = targets.map { track ->
                    val job = async {
                        val directUrl = track.directStreamUrl
                        val hasDirect = (!directUrl.isNullOrBlank() &&
                            (AudioHealer.isAllowedVkStreamUrl(directUrl) || track.sourcePlatform == SourcePlatform.BANDCAMP)) ||
                            (track.sourcePlatform == SourcePlatform.YANDEX_MUSIC && !track.ymTrackId.isNullOrBlank() && (ymToken.isNotBlank() || ymCookie.isNotBlank()))
                        val sem = if (hasDirect) directSem else replaceSem
                        sem.withPermit {
                            ensureActive()
                            if (isStopped) return@withPermit
                            currentLabel.set("${track.artist} — ${track.title}")
                            processTrack(
                                track = track,
                                store = store,
                                app = app,
                                healer = healer,
                                ymImporter = ymImporter,
                                vkImporter = vkImporter,
                                qualityMode = qualityMode,
                                ymToken = ymToken,
                                ymCookie = ymCookie,
                                vkToken = vkToken,
                                vkClientId = vkClientId,
                                vkCookie = vkCookie,
                                ytFailStreak = ytFailStreak,
                                fastBatchMode = fastBatchMode
                            )
                            doneCount.incrementAndGet()
                        }
                    }
                    activeTrackJobs[track.id] = job
                    track.id to job
                }
                try {
                    jobs.forEach { (_, j) ->
                        try {
                            j.await()
                        } catch (_: CancellationException) {
                            if (isStopped) throw CancellationException("Worker cancelled")
                        } catch (t: Throwable) {
                            DiagnosticsLog.record("HEAL", "Ошибка задачи загрузки: ${t.message ?: t.javaClass.simpleName}")
                        }
                    }
                } finally {
                    jobs.forEach { (id, j) -> activeTrackJobs.remove(id, j) }
                    ticker.cancel()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            _batchStatus.value = null
            store.flushNow(withBackup = true)
        }

        val nextDone = (cumulativeDone + doneCount.get()).coerceAtMost(effectiveGrandTotal)
        if (!isStopped && singleTrackId.isNullOrBlank()) {
            if (useQueue) {
                if (store.remainingHealQueueCount() > 0) {
                    enqueueQueue(
                        context = applicationContext,
                        playlistId = playlistId,
                        append = true,
                        cumulativeDone = nextDone,
                        grandTotal = effectiveGrandTotal
                    )
                }
            } else {
                val remaining = store.state.value.tracks.count { t ->
                    (playlistId == null || t.playlistId == playlistId) &&
                        !t.isPlayableOffline &&
                        t.status != TrackStatus.NEEDS_CONFIRMATION &&
                        t.status != TrackStatus.UNRESOLVED &&
                        t.status != TrackStatus.METADATA_UNKNOWN &&
                        (includeAvailable || !t.originalAvailable)
                }
                if (remaining > 0) {
                    enqueue(
                        context = applicationContext,
                        playlistId = playlistId,
                        includeAvailable = includeAvailable,
                        retryUnresolved = false,
                        append = true,
                        cumulativeDone = nextDone,
                        grandTotal = effectiveGrandTotal
                    )
                }
            }
        }
        return Result.success()
    }

    private suspend fun commitDownloadedTrack(
        file: File,
        ext: String,
        track: TrackItem,
        store: com.savewave.app.data.TrackStore,
        app: SaveWaveApp,
        sourceLabel: String,
        sourceUrl: String,
        confidence: Double,
        alternatives: List<MatchCandidate> = track.pendingCandidates,
        fastBatchMode: Boolean = false
    ): Boolean {
        updateTrackProgress(track.id, TrackDownloadProgress(stage = "Теги", fraction = 1f))
        val integrity = AudioHealer.verifyAudioIntegrity(file)
        if (integrity.isFailure) {
            val reason = integrity.exceptionOrNull()?.message ?: "Повреждённый аудиофайл"
            DiagnosticsLog.record("VERIFY", "${track.artist} - ${track.title}: $reason")
            runCatching { file.delete() }
            return false
        }
        val albumFallback = store.state.value.playlists.firstOrNull { it.id == track.playlistId }?.name
        AudioTagWriter.writeTagsAndArtIfSupported(
            context = applicationContext,
            audioFile = file,
            ext = ext,
            track = track,
            albumFallback = albumFallback,
            artworkRepo = app.artworkLyricsRepo,
            fastBatchMode = fastBatchMode
        )
        val rgInfo = AudioTagWriter.readReplayGainInfo(file)
        val jobActive = currentCoroutineContext().isActive
        val kept = synchronized(commitCancelLock) {
            jobActive && !isStopped && track.id !in cancelledTrackIds && store.updateTrackIfPresent(track.id) {
                it.copy(
                    status = TrackStatus.READY_OFFLINE,
                    healedSource = sourceLabel,
                    healedUrl = sourceUrl,
                    matchConfidence = confidence,
                    pendingCandidates = alternatives,
                    localPath = file.absolutePath,
                    localExt = ext,
                    replayGainDb = rgInfo.gainDb ?: it.replayGainDb,
                    replayGainPeak = rgInfo.peak ?: it.replayGainPeak,
                    lastError = null
                )
            }
        }
        if (!kept) {
            runCatching { file.delete() }
        } else if (store.state.value.autoExportToPhoneMusic) {
            val committedTrack = store.state.value.tracks.firstOrNull { it.id == track.id }
            if (committedTrack != null) {
                runCatching {
                    val folder = albumFallback?.takeIf { it.isNotBlank() } ?: "TuneArk"
                    com.savewave.app.export.ExportManager(applicationContext, app.httpClient)
                        .exportToPhoneMusic(listOf(committedTrack), folder, store.state.value.exportTemplate)
                }.onFailure { err ->
                    DiagnosticsLog.record("AUTO_EXPORT", "${track.artist} - ${track.title}: ${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
        return kept
    }

    private suspend fun downloadCandidate(
        cand: MatchCandidate,
        track: TrackItem,
        healer: AudioHealer,
        ymImporter: YandexMusicImporter,
        store: com.savewave.app.data.TrackStore,
        qualityMode: AudioQualityMode,
        ymToken: String,
        ymCookie: String,
        onProgress: ((Long, Long, Float?) -> Unit)? = null
    ): Pair<kotlin.Result<Pair<File, String>>, String> {
        if (cand.source == "Яндекс") {
            val ymId = cand.ymTrackId
            if (!ymId.isNullOrBlank() && (ymToken.isNotBlank() || ymCookie.isNotBlank())) {
                val stream = ymImporter.resolveDirectStream(ymId, ymToken, ymCookie, qualityMode)
                if (stream != null) {
                    val label = if (stream.ext == "flac") "YM FLAC" else "YM ${stream.bitrateKbps}k"
                    return healer.downloadGenericDirectAudio(stream.url, store.audioDir, track.id, forcedExt = stream.ext, onProgress = onProgress) to label
                }
            }
            return kotlin.Result.failure<Pair<File, String>>(IllegalStateException("Яндекс Музыка требует авторизацию или поток недоступен")) to "Яндекс"
        }
        if (cand.source == "ВК") {
            val direct = cand.directStreamUrl
            if (!direct.isNullOrBlank() && AudioHealer.isAllowedVkStreamUrl(direct)) {
                return healer.downloadDirectAudioFile(direct, store.audioDir, track.id, onProgress = onProgress) to "ВК"
            }
            return kotlin.Result.failure<Pair<File, String>>(IllegalStateException("Нет прямой ссылки ВК")) to "ВК"
        }
        return healer.downloadAudioToFile(cand.url, store.audioDir, track.id, qualityMode, onProgress = onProgress) to cand.source
    }

    private suspend fun processTrack(
        track: TrackItem,
        store: com.savewave.app.data.TrackStore,
        app: SaveWaveApp,
        healer: AudioHealer,
        ymImporter: YandexMusicImporter,
        vkImporter: VkPlaylistImporter,
        qualityMode: AudioQualityMode,
        ymToken: String,
        ymCookie: String,
        vkToken: String,
        vkClientId: String,
        vkCookie: String,
        ytFailStreak: AtomicInteger,
        fastBatchMode: Boolean
    ) {
        val prevStatus = track.status
        cancelledTrackIds.remove(track.id)
        if (!store.updateTrackIfPresent(track.id) { it.copy(status = TrackStatus.HEALING, lastError = null) }) {
            return
        }
        val onDlProgress: (Long, Long, Float?) -> Unit = { read, total, frac ->
            updateTrackProgress(track.id, TrackDownloadProgress(stage = "Скачивание", bytesRead = read, totalBytes = total, fraction = frac))
        }
        var settled = false
        try {
            val directUrl = track.directStreamUrl?.takeIf {
                AudioHealer.isAllowedVkStreamUrl(it) ||
                    (track.sourcePlatform == SourcePlatform.BANDCAMP && AudioHealer.isSafePublicHttpsUrl(it, false)) ||
                    (track.sourcePlatform == SourcePlatform.OPENSUBSONIC && com.savewave.app.subsonic.OpenSubsonicClient.isAllowedServerUrl(it))
            }
            if (!directUrl.isNullOrBlank()) {
                updateTrackProgress(track.id, TrackDownloadProgress(stage = "Подключение"))
                val dl = if (AudioHealer.isAllowedVkStreamUrl(directUrl)) {
                    healer.downloadDirectAudioFile(directUrl, store.audioDir, track.id, onProgress = onDlProgress)
                } else {
                    val forcedExt = track.localExt?.takeIf { it.isNotBlank() } ?: "mp3"
                    healer.downloadGenericDirectAudio(directUrl, store.audioDir, track.id, forcedExt = forcedExt, onProgress = onDlProgress)
                }
                var directOk = false
                dl.onSuccess { (file, ext) ->
                    val label = when (track.sourcePlatform) {
                        SourcePlatform.BANDCAMP -> "Bandcamp"
                        SourcePlatform.OPENSUBSONIC -> "Subsonic"
                        else -> "VK"
                    }
                    if (commitDownloadedTrack(file, ext, track, store, app, label, directUrl, 1.0, fastBatchMode = fastBatchMode)) {
                        settled = true
                        directOk = true
                    }
                }.onFailure { err ->
                    if (!isStopped) {
                        store.updateTrackIfPresent(track.id) { it.copy(directStreamUrl = null) }
                        // Smart VK CDN refresh: when a long batch runs >1h and VK CDN URL expires (403/410),
                        // re-resolve a fresh direct VK URL before falling back to YouTube/SoundCloud search.
                        if (track.sourcePlatform == SourcePlatform.VK &&
                            ((vkToken.isNotBlank() && vkClientId.isNotBlank()) || vkCookie.isNotBlank()) &&
                            (err is HttpForbiddenException || err.message?.contains("403") == true || err.message?.contains("410") == true)
                        ) {
                            updateTrackProgress(track.id, TrackDownloadProgress(stage = "Подключение"))
                            val q = "${track.artist} ${track.title}".trim()
                            val refreshedCand = runCatching {
                                vkImporter.searchVkAudio(q, vkToken, vkClientId, vkCookie, probeQuality = false)
                            }.getOrDefault(emptyList()).firstOrNull { cand ->
                                !cand.directStreamUrl.isNullOrBlank() &&
                                    AudioHealer.isAllowedVkStreamUrl(cand.directStreamUrl!!) &&
                                    TrackMatcher.scoreCandidate(
                                        source = "ВК",
                                        candidateTitle = cand.title,
                                        candidateUploader = cand.artist,
                                        candidateUrl = cand.url,
                                        candidateDurationSec = cand.durationSec,
                                        targetArtist = track.artist,
                                        targetTitle = track.title,
                                        targetDurationSec = track.durationSec
                                    ).confidence >= 0.82
                            }
                            val freshUrl = refreshedCand?.directStreamUrl
                            if (!freshUrl.isNullOrBlank()) {
                                store.updateTrackIfPresent(track.id) { it.copy(directStreamUrl = freshUrl) }
                                healer.downloadDirectAudioFile(freshUrl, store.audioDir, track.id, onProgress = onDlProgress)
                                    .onSuccess { (file, ext) ->
                                        if (commitDownloadedTrack(file, ext, track, store, app, "VK", freshUrl, 1.0, fastBatchMode = fastBatchMode)) {
                                            settled = true
                                            directOk = true
                                        }
                                    }
                            }
                        }
                    }
                }
                if (directOk || isStopped) return
            }

            val ymId = track.ymTrackId
            if (track.sourcePlatform == SourcePlatform.YANDEX_MUSIC && track.originalAvailable &&
                !ymId.isNullOrBlank() && (ymToken.isNotBlank() || ymCookie.isNotBlank())
            ) {
                updateTrackProgress(track.id, TrackDownloadProgress(stage = "Подключение"))
                val ymStream = ymImporter.resolveDirectStream(ymId, ymToken, ymCookie, qualityMode)
                if (ymStream != null) {
                    val dl = healer.downloadGenericDirectAudio(ymStream.url, store.audioDir, track.id, forcedExt = ymStream.ext, onProgress = onDlProgress)
                    var ymOk = false
                    dl.onSuccess { (file, ext) ->
                        val label = if (ext == "flac") "YM FLAC" else "YM ${ymStream.bitrateKbps}k"
                        if (commitDownloadedTrack(file, ext, track, store, app, label, ymStream.url, 1.0, fastBatchMode = fastBatchMode)) {
                            settled = true
                            ymOk = true
                        }
                    }
                    if (ymOk || isStopped) return
                }
            }

            val approvedCand = track.pendingCandidates.firstOrNull { it.url == track.healedUrl }
            val approvedUrl = track.healedUrl
            if (!approvedUrl.isNullOrBlank()) {
                updateTrackProgress(track.id, TrackDownloadProgress(stage = "Подключение"))
                val syntheticCand = approvedCand ?: MatchCandidate(
                    source = track.healedSource ?: track.sourcePlatform.name,
                    title = track.title,
                    uploader = track.artist,
                    url = approvedUrl,
                    durationSec = track.durationSec,
                    confidence = track.matchConfidence.coerceAtLeast(0.8),
                    reason = "approved",
                    ymTrackId = track.ymTrackId,
                    directStreamUrl = track.directStreamUrl
                )
                var (dl, label) = downloadCandidate(syntheticCand, track, healer, ymImporter, store, qualityMode, ymToken, ymCookie, onDlProgress)
                if (dl.isFailure && !isStopped && BuiltInVpnManager.isNetworkOrBlockError(dl.exceptionOrNull()) &&
                    tryEngageAutoVpn(app)
                ) {
                    val retry = downloadCandidate(syntheticCand, track, healer, ymImporter, store, qualityMode, ymToken, ymCookie, onDlProgress)
                    dl = retry.first
                    label = retry.second
                }
                dl.onSuccess { (file, ext) ->
                    if (commitDownloadedTrack(file, ext, track, store, app, label, approvedUrl, track.matchConfidence.coerceAtLeast(0.8), fastBatchMode = fastBatchMode)) {
                        settled = true
                    }
                }.onFailure { err ->
                    if (!isStopped) {
                        store.updateTrackIfPresent(track.id) {
                            it.copy(
                                status = TrackStatus.UNRESOLVED,
                                healedUrl = if (it.userEdited) it.healedUrl else null,
                                lastError = err.message ?: "Ошибка скачивания"
                            )
                        }
                        settled = true
                    }
                }
                return
            }

            val ymHasAuth = ymToken.isNotBlank() || ymCookie.isNotBlank()
            val vkSearchFn: (suspend (String) -> List<com.savewave.app.healer.CrossSearchResult>)? =
                if ((vkToken.isNotBlank() && vkClientId.isNotBlank()) || vkCookie.isNotBlank()) {
                    { q -> vkImporter.searchVkAudio(q, vkToken, vkClientId, vkCookie, probeQuality = false) }
                } else null

            for (vpnPass in 0..1) {
                updateTrackProgress(track.id, TrackDownloadProgress(stage = "Поиск"))
                val preferSc = ytFailStreak.get() >= 3
                var needAutoVpnRetry = false
                when (val res = healer.findReplacements(track, preferSoundCloud = preferSc, ymHasAuth = ymHasAuth, extraSearch = vkSearchFn)) {
                    is HealResolution.AutoMatched -> {
                        val attempts = (listOf(res.candidate) + res.alternatives).distinctBy { it.url }.take(4)
                        var lastErrMsg = "Ошибка скачивания"
                        var sawBlockError = false
                        val failedSources = mutableSetOf<String>()
                        for (cand in attempts) {
                            if (isStopped) return
                            if (cand.source in failedSources && attempts.any { it.source !in failedSources }) continue
                            updateTrackProgress(track.id, TrackDownloadProgress(stage = "Подключение"))
                            val (dl, dlLabel) = downloadCandidate(cand, track, healer, ymImporter, store, qualityMode, ymToken, ymCookie, onDlProgress)
                            var downloaded = false
                            dl.onSuccess { (file, ext) ->
                                if (commitDownloadedTrack(file, ext, track, store, app, dlLabel, cand.url, cand.confidence, res.alternatives, fastBatchMode = fastBatchMode)) {
                                    if (cand.source == "YouTube") ytFailStreak.set(0)
                                    settled = true
                                    downloaded = true
                                }
                            }.onFailure { err ->
                                if (cand.source == "YouTube") ytFailStreak.incrementAndGet()
                                if (BuiltInVpnManager.isNetworkOrBlockError(err)) sawBlockError = true
                                failedSources += cand.source
                                lastErrMsg = "${cand.source}: ${err.message ?: "ошибка"}"
                            }
                            if (downloaded || isStopped) return
                        }
                        if (vpnPass == 0 && sawBlockError && tryEngageAutoVpn(app)) {
                            ytFailStreak.set(0)
                            needAutoVpnRetry = true
                        } else if (!isStopped) {
                            store.updateTrackIfPresent(track.id) {
                                it.copy(
                                    status = TrackStatus.UNRESOLVED,
                                    healedSource = res.candidate.source,
                                    healedUrl = null,
                                    matchConfidence = res.candidate.confidence,
                                    pendingCandidates = res.alternatives,
                                    lastError = lastErrMsg
                                )
                            }
                            settled = true
                        }
                    }
                    is HealResolution.NeedsConfirmation -> {
                        if (!isStopped) {
                            store.updateTrackIfPresent(track.id) {
                                it.copy(
                                    status = TrackStatus.NEEDS_CONFIRMATION,
                                    pendingCandidates = res.candidates,
                                    matchConfidence = res.candidates.firstOrNull()?.confidence ?: 0.0,
                                    lastError = null
                                )
                            }
                            settled = true
                        }
                    }
                    is HealResolution.Unresolved -> {
                        if (vpnPass == 0 && tryEngageAutoVpn(app)) {
                            ytFailStreak.set(0)
                            needAutoVpnRetry = true
                        } else if (!isStopped) {
                            store.updateTrackIfPresent(track.id) {
                                it.copy(status = TrackStatus.UNRESOLVED, lastError = res.reason)
                            }
                            settled = true
                        }
                    }
                }
                if (!needAutoVpnRetry || isStopped) break
            }
        } finally {
            clearTrackProgress(track.id)
            if (!settled) {
                store.updateTrackIfPresent(track.id) { cur ->
                    if (cur.status == TrackStatus.HEALING) cur.copy(status = prevStatus) else cur
                }
            }
            if (settled || !isStopped) {
                store.removeFromHealQueue(listOf(track.id))
            }
        }
    }

    private suspend fun tryEngageAutoVpn(app: SaveWaveApp): Boolean {
        if (isStopped) return false
        if (app.trackStore.state.value.proxy.mode != ProxyMode.BUILTIN_AUTO) return false
        if (app.vpnManager.isRunning()) return false
        runCatching { setForeground(createForegroundInfo("Недоступно напрямую — включаем VPN…")) }
        return app.vpnManager.ensureConnectedForAutoFallback()
    }

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "Загрузка и восстановление треков", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
    }

    private fun createForegroundInfo(contentText: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tuneark)
            .setContentTitle("TuneArk — подготовка оффлайна")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID, notification)
        }
    }

    data class BatchDownloadStatus(
        val doneCount: Int,
        val totalCount: Int,
        val currentTrack: String
    )

    data class TrackDownloadProgress(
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

    companion object {
        private const val CHANNEL_ID = "savewave_heal_sync"
        private const val NOTIF_ID = 4102
        private const val MAX_BATCH_SIZE = 100
        private const val HEAL_WORK_TAG = "savewave_heal"
        const val KEY_PLAYLIST_ID = "playlist_id"
        const val KEY_SINGLE_TRACK_ID = "single_track_id"
        const val KEY_INCLUDE_AVAILABLE = "include_available"
        const val KEY_RETRY_UNRESOLVED = "retry_unresolved"
        const val KEY_USE_QUEUE = "use_queue"
        const val KEY_CUMULATIVE_DONE = "cumulative_done"
        const val KEY_GRAND_TOTAL = "grand_total"

        private val commitCancelLock = Any()
        private val cancelledTrackIds = ConcurrentHashMap.newKeySet<String>()
        private val activeTrackJobs = ConcurrentHashMap<String, Job>()
        private val _batchStatus = MutableStateFlow<BatchDownloadStatus?>(null)
        val batchStatus: StateFlow<BatchDownloadStatus?> = _batchStatus.asStateFlow()
        private val _trackProgress = MutableStateFlow<Map<String, TrackDownloadProgress>>(emptyMap())
        val trackProgress: StateFlow<Map<String, TrackDownloadProgress>> = _trackProgress.asStateFlow()

        fun updateTrackProgress(trackId: String, progress: TrackDownloadProgress) {
            _trackProgress.update { it + (trackId to progress) }
        }

        fun clearTrackProgress(trackId: String) {
            _trackProgress.update { if (trackId in it) it - trackId else it }
        }

        fun clearAllTrackProgress() {
            _trackProgress.value = emptyMap()
        }

        fun isMeteredConnection(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return true
            val caps = cm.getNetworkCapabilities(net) ?: return cm.isActiveNetworkMetered
            val hasUnmeteredTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            return !hasUnmeteredTransport || cm.isActiveNetworkMetered
        }

        fun cancelTrack(trackId: String): Boolean {
            synchronized(commitCancelLock) {
                cancelledTrackIds.add(trackId)
                val job = activeTrackJobs.remove(trackId) ?: return false
                job.cancel()
                return true
            }
        }

        fun enqueueSingleTrack(context: Context, trackId: String) {
            val data = Data.Builder()
                .putString(KEY_SINGLE_TRACK_ID, trackId)
                .build()
            val req = OneTimeWorkRequestBuilder<HealWorker>()
                .addTag(HEAL_WORK_TAG)
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("savewave_single_$trackId", ExistingWorkPolicy.REPLACE, req)
        }

        fun enqueue(
            context: Context,
            playlistId: String?,
            includeAvailable: Boolean = true,
            retryUnresolved: Boolean = true,
            append: Boolean = false,
            cumulativeDone: Int = 0,
            grandTotal: Int = 0
        ) {
            val data = Data.Builder()
                .putString(KEY_PLAYLIST_ID, playlistId)
                .putBoolean(KEY_INCLUDE_AVAILABLE, includeAvailable)
                .putBoolean(KEY_RETRY_UNRESOLVED, retryUnresolved)
                .putBoolean(KEY_USE_QUEUE, false)
                .putInt(KEY_CUMULATIVE_DONE, cumulativeDone.coerceAtLeast(0))
                .putInt(KEY_GRAND_TOTAL, grandTotal.coerceAtLeast(0))
                .build()
            val req = OneTimeWorkRequestBuilder<HealWorker>()
                .addTag(HEAL_WORK_TAG)
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            val policy = if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork("savewave_heal_${playlistId ?: "all"}", policy, req)
        }

        fun enqueueQueue(
            context: Context,
            playlistId: String?,
            append: Boolean = false,
            cumulativeDone: Int = 0,
            grandTotal: Int = 0
        ) {
            val data = Data.Builder()
                .putString(KEY_PLAYLIST_ID, playlistId)
                .putBoolean(KEY_USE_QUEUE, true)
                .putInt(KEY_CUMULATIVE_DONE, cumulativeDone.coerceAtLeast(0))
                .putInt(KEY_GRAND_TOTAL, grandTotal.coerceAtLeast(0))
                .build()
            val req = OneTimeWorkRequestBuilder<HealWorker>()
                .addTag(HEAL_WORK_TAG)
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            val policy = if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork("savewave_heal_queue", policy, req)
        }

        fun cancel(context: Context, playlistId: String?) {
            val wm = WorkManager.getInstance(context)
            if (playlistId == null) {
                _batchStatus.value = null
                _trackProgress.value = emptyMap()
                wm.cancelAllWorkByTag(HEAL_WORK_TAG)
            } else {
                wm.cancelUniqueWork("savewave_heal_$playlistId")
            }
        }

        fun cancelAll(context: Context) {
            _batchStatus.value = null
            _trackProgress.value = emptyMap()
            WorkManager.getInstance(context).cancelAllWorkByTag(HEAL_WORK_TAG)
        }
    }
}
