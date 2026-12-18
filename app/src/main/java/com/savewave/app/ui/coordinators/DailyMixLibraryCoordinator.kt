package com.savewave.app.ui.coordinators

import com.savewave.app.SaveWaveApp
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.HealResolution
import com.savewave.app.healer.HealWorker
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.DailyMixItem
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.ui.ActiveTransferUi
import com.savewave.app.ui.PlayerUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Coordinates Daily Mix generation, playback resolution, and liked tracks library syncing. */
internal class DailyMixLibraryCoordinator(
    private val app: SaveWaveApp,
    private val store: TrackStore,
    private val ymImporter: YandexMusicImporter,
    private val searchHealer: AudioHealer,
    private val scope: CoroutineScope,
    private val onBanner: (String) -> Unit,
    private val onActiveTransfer: (ActiveTransferUi?) -> Unit,
    private val onReplaceTransferJob: (suspend () -> Unit) -> Unit,
    private val onPlayTracks: (List<TrackItem>, String?) -> Unit
) {
    private val _isGeneratingMix = MutableStateFlow(false)
    val isGeneratingMix: StateFlow<Boolean> = _isGeneratingMix.asStateFlow()

    private var mixJob: Job? = null

    fun isTrackLiked(artist: String, title: String): Boolean {
        val k = DailyMixEngine.trackKey(artist, title)
        return k.isNotBlank() && k in store.state.value.likedTrackKeys
    }

    fun ensureDailyMix(force: Boolean = false) {
        val state = store.state.value
        val today = DailyMixEngine.todayDateKey()
        if (!force && state.dailyMix.dateKey == today && state.dailyMix.items.isNotEmpty()) return
        if (!force && state.tracks.isEmpty()) return
        if (_isGeneratingMix.value && !force) return
        mixJob?.cancel()
        mixJob = scope.launch {
            _isGeneratingMix.value = true
            try {
                val allowNet = app.isNetworkAllowed()
                val nextMix = DailyMixEngine.buildDailyMix(
                    client = app.httpClient,
                    state = store.state.value,
                    dateKey = today,
                    allowNetwork = allowNet
                )
                withContext(Dispatchers.IO) { store.saveDailyMix(nextMix) }
                if (force) {
                    onBanner(
                        if (nextMix.items.isNotEmpty()) "Плейлист дня обновлён: ${nextMix.items.size} треков"
                        else "Добавьте или скачайте несколько треков для персонального микса"
                    )
                }
            } finally {
                _isGeneratingMix.value = false
            }
        }
    }

    fun dislikeDailyMixItem(item: DailyMixItem) {
        scope.launch(Dispatchers.IO) { store.dislikeDailyMixItem(item) }
        onBanner("Убрано из рекомендаций: ${item.artist}")
    }

    private fun findMixCachedFile(itemId: String): File? =
        store.mixCacheDir.listFiles()?.firstOrNull { f ->
            f.isFile && f.length() >= 4096L && f.nameWithoutExtension == itemId
        }

    private fun mixItemAsEphemeralTrack(item: DailyMixItem, localFile: File): TrackItem = TrackItem(
        id = item.id,
        playlistId = "daily_mix_ephemeral",
        artist = item.artist,
        title = item.title,
        albumName = item.albumName,
        ymTrackId = item.ymTrackId,
        durationSec = item.durationSec,
        sourcePlatform = item.sourcePlatform,
        originalAvailable = true,
        coverUrl = item.coverUrl,
        status = TrackStatus.READY_OFFLINE,
        healedSource = "Плейлист дня",
        localPath = localFile.absolutePath,
        localExt = localFile.extension.lowercase()
    )

    fun playAllDailyMix() {
        val state = store.state.value
        val items = state.dailyMix.items
        if (items.isEmpty()) {
            ensureDailyMix(force = true)
            return
        }
        val byKey = state.tracks.filter { it.isPlayableOffline }
            .associateBy { DailyMixEngine.trackKey(it.artist, it.title) }
        val ready = items.mapNotNull { item ->
            val lib = item.libraryTrackId?.let { id -> state.tracks.firstOrNull { it.id == id && it.isPlayableOffline } }
                ?: byKey[DailyMixEngine.trackKey(item.artist, item.title)]
            if (lib != null) lib else findMixCachedFile(item.id)?.let { mixItemAsEphemeralTrack(item, it) }
        }
        if (ready.isNotEmpty()) {
            onPlayTracks(ready, null)
        } else {
            playDailyMixItem(items.first())
        }
    }

    fun playDailyMixItem(item: DailyMixItem) {
        val state = store.state.value
        val key = DailyMixEngine.trackKey(item.artist, item.title)
        val libMatch = item.libraryTrackId?.let { id -> state.tracks.firstOrNull { it.id == id && it.isPlayableOffline } }
            ?: state.tracks.firstOrNull { it.isPlayableOffline && DailyMixEngine.trackKey(it.artist, it.title) == key }
        if (libMatch != null) {
            onPlayTracks(listOf(libMatch), libMatch.id)
            return
        }
        findMixCachedFile(item.id)?.let { cached ->
            val ep = mixItemAsEphemeralTrack(item, cached)
            onPlayTracks(listOf(ep), ep.id)
            return
        }
        if (!app.isNetworkAllowed()) {
            onBanner("Отключите оффлайн-режим, чтобы загрузить рекомендацию")
            return
        }
        onReplaceTransferJob {
            onActiveTransfer(ActiveTransferUi(item.id, "${item.artist} — ${item.title}", "Готовим трек из плейлиста дня…"))
            val stub = TrackItem(
                id = item.id,
                playlistId = "daily_mix_ephemeral",
                artist = item.artist,
                title = item.title,
                albumName = item.albumName,
                ymTrackId = item.ymTrackId,
                durationSec = item.durationSec,
                sourcePlatform = item.sourcePlatform,
                originalAvailable = true,
                coverUrl = item.coverUrl
            )
            val qualityMode = store.state.value.qualityMode
            val downloaded = resolveAndDownloadToDir(stub, item.previewUrl ?: item.sourceUrl, store.mixCacheDir, qualityMode)
            if (downloaded != null) {
                val (file, ext) = downloaded
                withContext(Dispatchers.IO) {
                    AudioTagWriter.writeTagsAndArtIfSupported(app, file, ext, stub, "TuneArk", app.artworkLyricsRepo)
                }
                val ep = mixItemAsEphemeralTrack(item, file)
                onPlayTracks(listOf(ep), ep.id)
            } else {
                onBanner("Не удалось подобрать источник для «${item.title}»")
            }
        }
    }

    private suspend fun resolveAndDownloadToDir(
        track: TrackItem,
        hintUrl: String?,
        destDir: File,
        qualityMode: AudioQualityMode
    ): Pair<File, String>? {
        val ymId = track.ymTrackId
        if (!ymId.isNullOrBlank()) {
            val ymToken = store.getYmToken()
            val ymCookie = store.getYmCookieHeader()
            if (ymToken.isNotBlank() || ymCookie.isNotBlank()) {
                val s = ymImporter.resolveDirectStream(ymId, ymToken, ymCookie, qualityMode)
                if (s != null) {
                    searchHealer.downloadGenericDirectAudio(s.url, destDir, track.id, s.ext).getOrNull()?.let { return it }
                }
            }
        }
        val candRes = searchHealer.findReplacements(track, preferSoundCloud = true)
        val candidates = when (candRes) {
            is HealResolution.AutoMatched -> listOf(candRes.candidate) + candRes.alternatives
            is HealResolution.NeedsConfirmation -> candRes.candidates
            is HealResolution.Unresolved -> emptyList()
        }.distinctBy { it.url }.take(3)
        for (cand in candidates) {
            searchHealer.downloadAudioToFile(cand.url, destDir, track.id, qualityMode).getOrNull()?.let { return it }
        }
        if (store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO && !app.vpnManager.isRunning() && app.vpnManager.ensureConnectedForAutoFallback()) {
            for (cand in candidates) {
                searchHealer.downloadAudioToFile(cand.url, destDir, track.id, qualityMode).getOrNull()?.let { return it }
            }
        }
        val preview = hintUrl?.takeIf { it.contains("dzcdn.net") || it.contains("cdns-preview") }
        if (!preview.isNullOrBlank()) {
            return searchHealer.downloadGenericDirectAudio(preview, destDir, track.id, "mp3").getOrNull()
        }
        return null
    }

    fun toggleLikeDailyMixItem(item: DailyMixItem) {
        scope.launch {
            val currentlyLiked = isTrackLiked(item.artist, item.title)
            if (currentlyLiked) {
                withContext(Dispatchers.IO) { store.unlikeTrack(item.artist, item.title) }
                com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
                onBanner("Убрано из «Мне нравится»")
                return@launch
            }
            val cachedFile = findMixCachedFile(item.id)
            val outcome = withContext(Dispatchers.IO) {
                store.likeTrackToLibrary(
                    artist = item.artist,
                    title = item.title,
                    albumName = item.albumName,
                    durationSec = item.durationSec,
                    coverUrl = item.coverUrl,
                    sourcePlatform = item.sourcePlatform,
                    ymTrackId = item.ymTrackId,
                    sourceUrl = item.sourceUrl,
                    cachedAudioFile = cachedFile
                )
            }
            com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
            if (outcome.needsDownload) {
                HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                onBanner("♥ Добавлено в «Мне нравится» (аудиотека) и поставлено в загрузку")
            } else {
                onBanner("♥ Добавлено в «Мне нравится» (доступно оффлайн)")
            }
        }
    }

    fun toggleLikeTrack(track: TrackItem) {
        scope.launch {
            if (isTrackLiked(track.artist, track.title)) {
                withContext(Dispatchers.IO) { store.unlikeTrack(track.artist, track.title) }
                com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
                onBanner("Убрано из «Мне нравится»")
            } else {
                val cached = track.localPath?.takeIf { !it.startsWith("content://") }?.let { File(it) }?.takeIf { it.isFile }
                val outcome = withContext(Dispatchers.IO) {
                    store.likeTrackToLibrary(
                        artist = track.artist,
                        title = track.title,
                        albumName = track.albumName,
                        durationSec = track.durationSec,
                        coverUrl = track.coverUrl,
                        sourcePlatform = track.sourcePlatform,
                        ymTrackId = track.ymTrackId,
                        sourceUrl = track.healedUrl ?: track.directStreamUrl,
                        cachedAudioFile = cached
                    )
                }
                com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
                onBanner(
                    if (outcome.needsDownload) {
                        HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                        "♥ Добавлено в «Мне нравится» и поставлено в загрузку"
                    } else {
                        "♥ Добавлено в «Мне нравится»"
                    }
                )
            }
        }
    }

    fun toggleLikeCurrentTrack(player: PlayerUiState) {
        if (player.currentTrackId == null || player.artist.isBlank()) return
        val fromStore = store.state.value.tracks.firstOrNull { it.id == player.currentTrackId }
        if (fromStore != null) {
            toggleLikeTrack(fromStore)
            return
        }
        val mixItem = store.state.value.dailyMix.items.firstOrNull { it.id == player.currentTrackId }
        if (mixItem != null) {
            toggleLikeDailyMixItem(mixItem)
            return
        }
        scope.launch {
            if (isTrackLiked(player.artist, player.title)) {
                withContext(Dispatchers.IO) { store.unlikeTrack(player.artist, player.title) }
                com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
                onBanner("Убрано из «Мне нравится»")
            } else {
                val cached = findMixCachedFile(player.currentTrackId)
                val outcome = withContext(Dispatchers.IO) {
                    store.likeTrackToLibrary(
                        artist = player.artist,
                        title = player.title,
                        durationSec = player.durationMs / 1000L,
                        coverUrl = player.coverUrl,
                        cachedAudioFile = cached
                    )
                }
                if (outcome.needsDownload) HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                com.savewave.app.widget.SaveWaveWidgetProvider.refreshAll(app)
                onBanner("♥ Добавлено в «Мне нравится» (аудиотека)")
            }
        }
    }

    fun close() {
        mixJob?.cancel()
    }

    fun startSimilarWave(seed: TrackItem) {
        scope.launch {
            if (!seed.isPlayableOffline) {
                onBanner("Скачайте трек «${seed.title}» для запуска волны")
                return@launch
            }
            onBanner("Собираем волну под «${seed.artist} — ${seed.title}»…")
            val queue = DailyMixEngine.buildSimilarTrackQueue(
                seed = seed,
                state = store.state.value,
                client = app.httpClient,
                allowNetwork = app.isNetworkAllowed(),
                targetSize = 30
            )
            if (queue.isEmpty()) {
                onBanner("Недостаточно оффлайн-треков для волны")
                return@launch
            }
            onPlayTracks(queue, seed.id)
            onBanner("Волна под «${seed.title}»: ${queue.size} треков")
        }
    }
}
