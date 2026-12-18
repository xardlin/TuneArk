package com.savewave.app.ui

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.savewave.app.BuildConfig
import com.savewave.app.SaveWaveApp
import com.savewave.app.cast.LanCastConnStatus
import com.savewave.app.cast.LanCastCoordinator
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.cast.LanCastState
import com.savewave.app.export.ExportManager
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.healer.HealResolution
import com.savewave.app.healer.HealWorker
import com.savewave.app.healer.YoutubeFormatOption
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.healer.YoutubeMediaOptions
import com.savewave.app.importer.LocalAudioImporter
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.ArtworkAndLyricsRepository
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.media.CustomBackgroundStorage
import com.savewave.app.media.LyricLine
import com.savewave.app.model.*
import com.savewave.app.network.NetworkDiagnosticsReport
import com.savewave.app.network.ReleaseUpdateInfo
import com.savewave.app.player.PlaybackEngineState
import com.savewave.app.player.SaveWaveMediaService
import com.savewave.app.remote.LanWebRemoteServer
import com.savewave.app.remote.LanWebRemoteStatus
import com.savewave.app.remote.RemoteTrackDto
import com.savewave.app.subsonic.OpenSubsonicClient
import com.savewave.app.sync.CloudSyncClient
import com.savewave.app.sync.LocalAudioFileMatch
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.StationCastUiState
import com.savewave.app.station.StationConnStatus
import java.io.ByteArrayOutputStream
import java.io.File
import com.savewave.app.recognize.ShazamMatchResult
import com.savewave.app.recognize.ShazamRecognizer
import com.savewave.app.ui.coordinators.BackupExportCoordinator
import com.savewave.app.ui.coordinators.DailyMixLibraryCoordinator
import com.savewave.app.ui.coordinators.ImportAndSearchCoordinator
import com.savewave.app.ui.coordinators.LanSyncCoordinator
import com.savewave.app.ui.coordinators.LanSyncUiState
import com.savewave.app.ui.coordinators.LibraryToolsCoordinator
import com.savewave.app.ui.coordinators.NetworkAndUpdateCoordinator
import com.savewave.app.ui.coordinators.ShazamYoutubeCoordinator
import com.savewave.app.ui.coordinators.StationCastCoordinator
import com.savewave.app.vpn.BuiltInVpnManager
import com.savewave.app.vpn.VpnRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class QueueTrackUi(
    val index: Int,
    val trackId: String,
    val title: String,
    val artist: String,
    val coverUrl: String?,
    val queueKey: String = "${index}_$trackId"
)

data class LyricsUiState(
    val trackId: String? = null,
    val isLoading: Boolean = false,
    val syncedLines: List<LyricLine> = emptyList(),
    val plainText: String? = null,
    val rawText: String? = null,
    val offsetMs: Int = 0,
    val error: String? = null
)

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val currentTrackId: String? = null,
    val title: String = "Выберите трек",
    val artist: String = "Оффлайн-режим без рекламы",
    val coverUrl: String? = null,
    val sourceLabel: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatAll: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val abLoopStartMs: Long? = null,
    val abLoopEndMs: Long? = null,
    val currentIndex: Int = -1,
    val queue: List<QueueTrackUi> = emptyList(),
    val sleepRemainingSec: Long = 0L
)

data class ActiveTransferUi(
    val key: String,
    val label: String,
    val stage: String,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L
)

enum class ShazamUiStage { IDLE, LISTENING, RECOGNIZING, MATCHED }

data class ShazamUiState(
    val stage: ShazamUiStage = ShazamUiStage.IDLE,
    val micProgress: Float = 0f,
    val match: ShazamMatchResult? = null
)

class SaveWaveViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as SaveWaveApp
    private val store = app.trackStore
    private val ymImporter = YandexMusicImporter(app.httpClient)
    private val vkImporter = VkPlaylistImporter(app.httpClient)
    private val multiImporter = MultiPlatformImporter(app.httpClient)
    private val searchHealer = AudioHealer(app.httpClient)
    private val ytDownloader = YoutubeMediaDownloader(app.httpClient)
    private val shazamRecognizer = ShazamRecognizer(app.httpClient)
    private val exporter = ExportManager(app, app.httpClient)
    private val subsonicClient = OpenSubsonicClient(app.httpClient)
    private val customBgStorage = CustomBackgroundStorage(app.filesDir)

    private val stationCast = StationCastCoordinator(
        app = app,
        scope = viewModelScope,
        onBanner = { _bannerMessage.value = it }
    )
    private val lanCast = LanCastCoordinator(
        app = app,
        scope = viewModelScope,
        onBanner = { _bannerMessage.value = it }
    )
    private val cloudClient = CloudSyncClient(app.httpClient)
    private val networkUpdate = NetworkAndUpdateCoordinator(
        app = app,
        store = store,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it }
    )
    private val backupExport = BackupExportCoordinator(
        app = app,
        store = store,
        exporter = exporter,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it },
        onPlaylistSelectedAfterRestore = { _selectedPlaylistId.value = it }
    )
    private val lanSync = LanSyncCoordinator(
        store = store,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it }
    )
    private val shazamYoutube = ShazamYoutubeCoordinator(
        app = app,
        store = store,
        ytDownloader = ytDownloader,
        shazamRecognizer = shazamRecognizer,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it },
        onActiveTransfer = { _activeTransfer.value = it },
        onReplaceTransferJob = { block -> replaceTransferJob(block) },
        onSearchAcrossPlatforms = { q -> searchAcrossPlatforms(q) },
        onPlayTracks = { list, id -> playTracks(list, id) }
    )
    private val dailyMixLib = DailyMixLibraryCoordinator(
        app = app,
        store = store,
        ymImporter = ymImporter,
        searchHealer = searchHealer,
        scope = viewModelScope,
        onBanner = { _bannerMessage.value = it },
        onActiveTransfer = { _activeTransfer.value = it },
        onReplaceTransferJob = { block -> replaceTransferJob(block) },
        onPlayTracks = { list, startId -> playTracks(list, startId) }
    )
    private val importSearch = ImportAndSearchCoordinator(
        app = app,
        store = store,
        ymImporter = ymImporter,
        vkImporter = vkImporter,
        multiImporter = multiImporter,
        searchHealer = searchHealer,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it },
        onActiveTransfer = { _activeTransfer.value = it },
        onSelectedPlaylist = { _selectedPlaylistId.value = it },
        onReplaceTransferJob = { block -> replaceTransferJob(block) },
        onInspectYoutubeLink = { url -> inspectYoutubeLink(url) },
        onScanLocalAudioLibrary = { scanLocalAudioLibrary() },
        onPlayTracks = { list, startId -> playTracks(list, startId) }
    )
    private val libraryTools = LibraryToolsCoordinator(
        app = app,
        store = store,
        scope = viewModelScope,
        onBusy = { _busyMessage.value = it },
        onBanner = { _bannerMessage.value = it },
        onClearSelection = { _selectedTrackIds.value = emptySet() },
        onLyricsUpdated = { tid, synced, plain, raw ->
            if (_lyricsState.value.trackId == tid) {
                _lyricsState.value = _lyricsState.value.copy(
                    isLoading = false,
                    syncedLines = synced,
                    plainText = plain,
                    rawText = raw,
                    error = null
                )
            }
        },
        onDeleteWithUndo = { ids -> deleteTracks(ids) },
        activeExcludedPaths = {
            val activePaths = HashSet<String>()
            _pendingUndoTracks.value.mapNotNullTo(activePaths) { it.localPath }
            val playingId = _playerState.value.currentTrackId
            if (playingId != null) {
                store.state.value.tracks.firstOrNull { it.id == playingId }?.localPath?.let { activePaths += it }
            }
            activePaths
        }
    )

    val dbState: StateFlow<AppDatabaseState> = store.state
    val vpnState: StateFlow<VpnRuntimeState> = networkUpdate.vpnState
    val batchStatus: StateFlow<HealWorker.BatchDownloadStatus?> = HealWorker.batchStatus
    val trackDownloadProgress: StateFlow<Map<String, HealWorker.TrackDownloadProgress>> = HealWorker.trackProgress
    val eqState: StateFlow<SaveWaveMediaService.EqUiState> = SaveWaveMediaService.eqState
    val stopAfterCurrent: StateFlow<Boolean> = SaveWaveMediaService.stopAfterCurrent
    private val playRequestSeq = AtomicLong(0L)
    private var priorityPlayJob: Job? = null
    @Volatile
    private var priorityPlayTrackId: String? = null
    private val _webRemoteStatus = MutableStateFlow(LanWebRemoteStatus())
    val webRemoteStatus: StateFlow<LanWebRemoteStatus> = _webRemoteStatus.asStateFlow()

    private val webRemoteServer = LanWebRemoteServer(
        stateProvider = {
            val p = _playerState.value
            PlaybackEngineState(
                currentTrackId = p.currentTrackId,
                title = p.title,
                artist = p.artist,
                isPlaying = p.isPlaying,
                positionMs = p.positionMs,
                durationMs = p.durationMs,
                shuffleEnabled = p.shuffleEnabled,
                repeatAll = p.repeatAll,
                playbackSpeed = p.playbackSpeed,
                playbackPitch = p.playbackPitch
            )
        },
        tracksProvider = {
            store.state.value.tracks
                .filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() && !it.localPath!!.startsWith("content://") }
                .map { RemoteTrackDto(it.id, it.artist, it.title, it.durationSec) }
        },
        trackFileProvider = { tid ->
            val p = store.state.value.tracks.firstOrNull { it.id == tid }?.localPath
            p?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { File(it) }?.takeIf { it.isFile }
        },
        allowedRootsProvider = { listOf(store.audioDir) },
        onControlCommand = { action, trackId ->
            viewModelScope.launch {
                when (action) {
                    "toggle" -> togglePlayPause()
                    "play" -> if (!_playerState.value.isPlaying) togglePlayPause()
                    "pause" -> if (_playerState.value.isPlaying) togglePlayPause()
                    "next" -> skipNext()
                    "prev" -> skipPrev()
                    "playTrack" -> {
                        val tr = trackId?.let { id -> store.state.value.tracks.firstOrNull { it.id == id } }
                        if (tr != null) playTracks(listOf(tr), startTrackId = tr.id)
                    }
                }
            }
        },
        onStatusChanged = { st -> _webRemoteStatus.value = st }
    )

    val stationCastState: StateFlow<StationCastUiState> = stationCast.state
    val lanCastState: StateFlow<LanCastState> = lanCast.state
    val lanSyncState: StateFlow<LanSyncUiState> = lanSync.uiState
    private val _cloudSyncBusy = MutableStateFlow(false)
    val cloudSyncBusy: StateFlow<Boolean> = _cloudSyncBusy.asStateFlow()
    private val _cloudRecoveryKeyToDisplay = MutableStateFlow<String?>(null)
    val cloudRecoveryKeyToDisplay: StateFlow<String?> = _cloudRecoveryKeyToDisplay.asStateFlow()
    val diagnosticsLogs: StateFlow<List<String>> = networkUpdate.diagnosticsLogs
    val diagnosticsReport: StateFlow<NetworkDiagnosticsReport?> = networkUpdate.diagnosticsReport
    val updateInfo: StateFlow<ReleaseUpdateInfo?> = networkUpdate.updateInfo

    private val _activeTransfer = MutableStateFlow<ActiveTransferUi?>(null)
    val activeTransfer: StateFlow<ActiveTransferUi?> = _activeTransfer.asStateFlow()

    val shazamState: StateFlow<ShazamUiState> = shazamYoutube.shazamState
    val youtubeOptions: StateFlow<YoutubeMediaOptions?> = shazamYoutube.youtubeOptions
    val lastSavedVideo: StateFlow<Pair<Uri, String>?> = shazamYoutube.lastSavedVideo

    private var activeTransferJob: Job? = null
    private var customBgJob: Job? = null
    private val customBgGen = AtomicInteger(0)

    val crossSearchResults: StateFlow<List<CrossSearchResult>> = importSearch.crossSearchResults
    val isSearchingCross: StateFlow<Boolean> = importSearch.isSearchingCross
    val lyricsOptions: StateFlow<List<com.savewave.app.media.LyricsSearchOption>> = libraryTools.lyricsOptions
    val isSearchingLyricsOptions: StateFlow<Boolean> = libraryTools.isSearchingLyrics
    val duplicateGroups: StateFlow<List<com.savewave.app.recognize.AudioDuplicateGroup>> = libraryTools.duplicateGroups
    val storageBreakdown: StateFlow<com.savewave.app.data.StorageBreakdown?> = libraryTools.storageBreakdown

    private val _sharedUrl = MutableStateFlow<String?>(null)
    val sharedUrl: StateFlow<String?> = _sharedUrl.asStateFlow()

    private val _pendingUndoTracks = MutableStateFlow<List<TrackItem>>(emptyList())
    val pendingUndoTracks: StateFlow<List<TrackItem>> = _pendingUndoTracks.asStateFlow()
    private var pendingAbAnchorMs: Long? = null

    private val _selectedPlaylistId = MutableStateFlow<String?>(null)
    val selectedPlaylistId: StateFlow<String?> = _selectedPlaylistId.asStateFlow()

    private val _libraryGrouping = MutableStateFlow(LibraryGrouping.PLAYLISTS)
    val libraryGrouping: StateFlow<LibraryGrouping> = _libraryGrouping.asStateFlow()

    private val _selectedFolder = MutableStateFlow<String?>(null)
    val selectedFolder: StateFlow<String?> = _selectedFolder.asStateFlow()

    private val _selectedArtist = MutableStateFlow<String?>(null)
    val selectedArtist: StateFlow<String?> = _selectedArtist.asStateFlow()

    private val _selectedSmartKind = MutableStateFlow(com.savewave.app.model.SmartPlaylistKind.RECENT_30_DAYS)
    val selectedSmartKind: StateFlow<com.savewave.app.model.SmartPlaylistKind> = _selectedSmartKind.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _statusFilter = MutableStateFlow(TrackFilter.ALL)
    val statusFilter: StateFlow<TrackFilter> = _statusFilter.asStateFlow()

    private val _selectedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedTrackIds: StateFlow<Set<String>> = _selectedTrackIds.asStateFlow()

    private val _busyMessage = MutableStateFlow<String?>(null)
    val busyMessage: StateFlow<String?> = _busyMessage.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _playerState = MutableStateFlow(PlayerUiState())
    val playerState: StateFlow<PlayerUiState> = _playerState.asStateFlow()

    private val _coverBitmap = MutableStateFlow<Bitmap?>(null)
    val coverBitmap: StateFlow<Bitmap?> = _coverBitmap.asStateFlow()

    private val _coverGlowTint = MutableStateFlow<Pair<Color, Color>?>(null)
    val coverGlowTint: StateFlow<Pair<Color, Color>?> = _coverGlowTint.asStateFlow()

    private val _artworkRevision = MutableStateFlow(0)
    val artworkRevision: StateFlow<Int> = _artworkRevision.asStateFlow()

    private val _lyricsState = MutableStateFlow(LyricsUiState())
    val lyricsState: StateFlow<LyricsUiState> = _lyricsState.asStateFlow()

    private val _showCarMode = MutableStateFlow(false)
    val showCarMode: StateFlow<Boolean> = _showCarMode.asStateFlow()

    val isGeneratingMix: StateFlow<Boolean> = dailyMixLib.isGeneratingMix

    val dismissedUpdateVersion: StateFlow<String?> = networkUpdate.dismissedUpdateVersion
    val updateProgress: StateFlow<com.savewave.app.network.ApkDownloadProgress?> = networkUpdate.updateProgress

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingControllerAction: ((MediaController) -> Unit)? = null
    private var lastLoadedTrackId: String? = null
    private var lastTelemetryPlayedId: String? = null
    private var lastTelemetryCompletedId: String? = null
    private var mediaLoadJob: Job? = null
    private var queueDirty = true

    private fun runWithController(bannerIfPending: String? = null, action: (MediaController) -> Unit) {
        val mc = controller
        if (mc != null) {
            action(mc)
        } else {
            pendingControllerAction = action
            if (bannerIfPending != null) {
                _bannerMessage.value = bannerIfPending
            }
        }
    }

    private fun replaceTransferJob(block: suspend () -> Unit) {
        activeTransferJob?.cancel()
        lateinit var launched: Job
        launched = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (activeTransferJob === launched) {
                    _activeTransfer.value = null
                }
            }
        }
        activeTransferJob = launched
        launched.start()
    }

    init {
        _selectedPlaylistId.value = store.state.value.playlists.firstOrNull()?.id
        connectPlayer()
        startProgressTicker()
        reconcileDownloads()
        ensureDailyMix(force = false)
        networkUpdate.checkAppUpdateSilently()
        viewModelScope.launch {
            SaveWaveMediaService.abLoopRange.collect { syncPlayerUi() }
        }
    }

    fun setCarModeVisible(visible: Boolean) {
        _showCarMode.value = visible
    }

    private fun connectPlayer() {
        val token = SessionToken(app, ComponentName(app, SaveWaveMediaService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    val mc = future.get()
                    controller = mc
                    mc.addListener(object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                                queueDirty = true
                            }
                            syncPlayerUi()
                        }
                    })
                    restoreSavedPlaybackIfEmpty(mc)
                    pendingControllerAction?.let { pending ->
                        pendingControllerAction = null
                        pending(mc)
                    }
                    syncPlayerUi()
                }
            },
            ContextCompat.getMainExecutor(app)
        )
    }

    private fun startProgressTicker() {
        viewModelScope.launch {
            while (true) {
                delay(500L)
                val mc = controller
                val hasSleep = SaveWaveMediaService.sleepDeadlineElapsedMs.value > 0L
                if ((mc != null && mc.isPlaying) || hasSleep) {
                    syncPlayerUi()
                }
            }
        }
    }

    private fun syncPlayerUi() {
        val mc = controller ?: return
        val item = mc.currentMediaItem
        val meta = item?.mediaMetadata
        val tid = item?.mediaId
        val prev = _playerState.value
        val count = mc.mediaItemCount
        val queue = if (queueDirty || count != prev.queue.size || tid != prev.currentTrackId) {
            queueDirty = false
            List(count) { idx ->
                val mi = mc.getMediaItemAt(idx)
                val m = mi.mediaMetadata
                QueueTrackUi(
                    index = idx,
                    trackId = mi.mediaId,
                    title = m.title?.toString()?.takeIf { it.isNotBlank() } ?: "Трек ${idx + 1}",
                    artist = m.artist?.toString()?.takeIf { it.isNotBlank() } ?: "TuneArk",
                    coverUrl = m.extras?.getString("coverUrl"),
                    queueKey = m.extras?.getString("queueUid")?.takeIf { it.isNotBlank() } ?: "${idx}_${mi.mediaId}"
                )
            }
        } else {
            prev.queue
        }
        val track = tid?.let { id -> store.state.value.tracks.firstOrNull { it.id == id } }
        val coverUrl = track?.coverUrl ?: meta?.extras?.getString("coverUrl")
        val deadline = SaveWaveMediaService.sleepDeadlineElapsedMs.value
        val remSec = if (deadline > 0L) {
            ((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L) / 1000L
        } else {
            0L
        }
        val posMs = mc.currentPosition.coerceAtLeast(0L)
        val durMs = mc.duration.coerceAtLeast(0L)
        if (tid != null && mc.isPlaying) {
            val curArtist = meta?.artist?.toString().orEmpty()
            val curTitle = meta?.title?.toString().orEmpty()
            if (tid != lastTelemetryPlayedId && curArtist.isNotBlank()) {
                lastTelemetryPlayedId = tid
                viewModelScope.launch(Dispatchers.IO) {
                    store.recordFeedbackEvent(tid, curArtist, curTitle, TrackFeedbackEventType.PLAY)
                    store.recordTrackPlayStats(tid, incrementPlayCount = true)
                }
            }
            if (durMs > 20_000L && posMs >= (durMs * 0.75).toLong() && tid != lastTelemetryCompletedId && curArtist.isNotBlank()) {
                lastTelemetryCompletedId = tid
                val albumForScrobble = track?.albumName
                viewModelScope.launch(Dispatchers.IO) {
                    store.recordFeedbackEvent(tid, curArtist, curTitle, TrackFeedbackEventType.COMPLETE)
                    store.recordTrackPlayStats(tid, listenedDeltaMs = durMs)
                    app.scrobbleManager.enqueueTrackScrobble(curArtist, curTitle, albumForScrobble, durMs / 1000L)
                    if (app.isNetworkAllowed()) {
                        runCatching { app.scrobbleManager.flushQueue() }
                    }
                }
            }
        }
        val abRange = SaveWaveMediaService.abLoopRange.value
        val activeAnchor = abRange?.first ?: pendingAbAnchorMs
        _playerState.value = PlayerUiState(
            isPlaying = mc.isPlaying,
            currentTrackId = tid,
            title = meta?.title?.toString()?.takeIf { it.isNotBlank() } ?: "Ничего не играет",
            artist = meta?.artist?.toString()?.takeIf { it.isNotBlank() } ?: "TuneArk",
            coverUrl = coverUrl,
            sourceLabel = track?.healedSource?.takeIf { it.isNotBlank() } ?: track?.sourcePlatform?.name,
            positionMs = posMs,
            durationMs = durMs,
            shuffleEnabled = mc.shuffleModeEnabled,
            repeatAll = mc.repeatMode != Player.REPEAT_MODE_OFF,
            playbackSpeed = mc.playbackParameters.speed,
            playbackPitch = mc.playbackParameters.pitch,
            abLoopStartMs = activeAnchor,
            abLoopEndMs = abRange?.second,
            currentIndex = mc.currentMediaItemIndex,
            queue = queue,
            sleepRemainingSec = remSec
        )
        if (tid != lastLoadedTrackId) {
            pendingAbAnchorMs = null
            loadArtworkAndLyricsForTrack(tid, coverUrl)
        }
    }

    private fun loadArtworkAndLyricsForTrack(trackId: String?, explicitCoverUrl: String?) {
        lastLoadedTrackId = trackId
        mediaLoadJob?.cancel()
        if (trackId == null) {
            _coverBitmap.value = null
            _coverGlowTint.value = null
            _lyricsState.value = LyricsUiState()
            return
        }
        val track = store.state.value.tracks.firstOrNull { it.id == trackId }
        mediaLoadJob = viewModelScope.launch {
            _coverBitmap.value = null
            _coverGlowTint.value = null
            _lyricsState.value = LyricsUiState(trackId = trackId, isLoading = true)
            val title = track?.title ?: _playerState.value.title
            val artist = track?.artist ?: _playerState.value.artist
            val primaryCover = explicitCoverUrl ?: track?.coverUrl
            val bmp = app.artworkLyricsRepo.loadTrackArtwork(
                localPath = track?.localPath,
                coverUrl = primaryCover,
                artist = artist,
                title = title,
                maxPx = 512,
                allowFallbackLookup = true
            )
            val glow = if (bmp != null && !bmp.isRecycled) {
                withContext(Dispatchers.Default) { extractBitmapGlowPair(bmp) }
            } else null
            if (lastLoadedTrackId == trackId) {
                _coverBitmap.value = bmp
                _coverGlowTint.value = glow
            }
            val lyrics = if (track != null) app.artworkLyricsRepo.getOrFetchLyrics(track) else null
            if (lastLoadedTrackId == trackId) {
                val synced = lyrics?.syncedLyrics?.let { ArtworkAndLyricsRepository.parseLrc(it) }.orEmpty()
                _lyricsState.value = LyricsUiState(
                    trackId = trackId,
                    isLoading = false,
                    syncedLines = synced,
                    plainText = lyrics?.plainLyrics,
                    rawText = lyrics?.syncedLyrics ?: lyrics?.plainLyrics,
                    offsetMs = track?.lyricsOffsetMs ?: 0,
                    error = if (synced.isEmpty() && lyrics?.plainLyrics.isNullOrBlank()) "Текст не найден (нужен интернет при первом поиске)" else null
                )
            }
        }
    }

    fun refreshLyrics(trackId: String?) {
        if (trackId == null) return
        loadArtworkAndLyricsForTrack(trackId, _playerState.value.coverUrl)
    }

    fun selectPlaylist(playlistId: String?) {
        _selectedPlaylistId.value = playlistId
        _selectedTrackIds.value = emptySet()
    }

    fun setLibraryGrouping(grouping: LibraryGrouping) {
        _libraryGrouping.value = grouping
        _selectedTrackIds.value = emptySet()
    }

    fun selectFolder(folder: String?) {
        _selectedFolder.value = folder
        _selectedTrackIds.value = emptySet()
    }

    fun selectArtist(artist: String?) {
        _selectedArtist.value = artist
        _selectedTrackIds.value = emptySet()
    }

    fun selectSmartKind(kind: com.savewave.app.model.SmartPlaylistKind) {
        _selectedSmartKind.value = kind
        _selectedTrackIds.value = emptySet()
    }

    fun setLibrarySort(sort: LibrarySort) {
        val cur = store.state.value
        val nextAsc = if (cur.librarySort == sort) {
            !cur.librarySortAscending
        } else {
            sort in setOf(LibrarySort.TITLE, LibrarySort.ARTIST, LibrarySort.ALBUM)
        }
        store.updateLibrarySort(sort, nextAsc)
    }

    fun createUserPlaylist(name: String, selectAfterCreate: Boolean = true): PlaylistEntry? {
        val entry = store.createUserPlaylist(name) ?: return null
        if (selectAfterCreate) {
            _libraryGrouping.value = LibraryGrouping.PLAYLISTS
            _selectedPlaylistId.value = entry.id
            _selectedTrackIds.value = emptySet()
        }
        _bannerMessage.value = "Плейлист «${entry.name}» создан"
        return entry
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        if (store.renamePlaylist(playlistId, newName)) {
            _bannerMessage.value = "Плейлист переименован"
        }
    }

    fun assignTracksToPlaylist(trackIds: Collection<String>, targetPlaylistId: String, copy: Boolean) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                store.assignTracksToPlaylist(trackIds, targetPlaylistId, copy)
            }
            if (!copy) _selectedTrackIds.value = emptySet()
            queueDirty = true
            val targetName = store.state.value.playlists.firstOrNull { it.id == targetPlaylistId }?.name ?: "плейлист"
            _bannerMessage.value = if (res.added > 0) {
                val verb = if (copy) "Скопировано" else "Перенесено"
                "$verb в «$targetName»: ${res.added}"
            } else {
                "Треки уже находятся в «$targetName»"
            }
        }
    }

    fun createPlaylistWithTracks(name: String, trackIds: Collection<String>, copy: Boolean) {
        viewModelScope.launch {
            val entry = withContext(Dispatchers.IO) { store.createUserPlaylist(name) } ?: return@launch
            if (trackIds.isNotEmpty()) {
                val res = withContext(Dispatchers.IO) {
                    store.assignTracksToPlaylist(trackIds, entry.id, copy)
                }
                if (!copy) _selectedTrackIds.value = emptySet()
                queueDirty = true
                _bannerMessage.value = "Создан «${entry.name}» (${res.added} трек.)"
            } else {
                _bannerMessage.value = "Плейлист «${entry.name}» создан"
            }
            _libraryGrouping.value = LibraryGrouping.PLAYLISTS
            _selectedPlaylistId.value = entry.id
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setStatusFilter(filter: TrackFilter) {
        _statusFilter.value = filter
    }

    fun toggleTrackSelection(trackId: String) {
        val cur = _selectedTrackIds.value
        _selectedTrackIds.value = if (trackId in cur) cur - trackId else cur + trackId
    }

    fun selectTracks(trackIds: Collection<String>) {
        _selectedTrackIds.value = _selectedTrackIds.value + trackIds
    }

    fun clearSelection() {
        _selectedTrackIds.value = emptySet()
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun showBanner(message: String) {
        _bannerMessage.value = message
    }

    fun getYmToken(): String = store.getYmToken()

    fun getWebDavPassword(): String = store.getWebDavPassword()

    fun setSharedUrl(url: String?) {
        if (!url.isNullOrBlank()) {
            _sharedUrl.value = url.trim()
        }
    }

    fun consumeSharedUrl() {
        _sharedUrl.value = null
    }

    fun importAnyLink(rawUrl: String, ymToken: String = "") =
        importSearch.importAnyLink(rawUrl, ymToken)

    fun importYandexPlaylist(urlOrLikes: String, token: String) =
        importSearch.importYandexPlaylist(urlOrLikes, token)

    fun importVkPublicPlaylist(url: String) =
        importSearch.importVkPublicPlaylist(url)

    fun importVkFromWebViewJson(rawJson: String, cookieHeader: String = "") =
        importSearch.importVkFromWebViewJson(rawJson, cookieHeader)

    fun importYmFromWebViewJson(rawJson: String, cookieHeader: String = "") =
        importSearch.importYmFromWebViewJson(rawJson, cookieHeader)

    fun searchAcrossPlatforms(query: String) =
        importSearch.searchAcrossPlatforms(query)

    fun cancelActiveTransfer() {
        activeTransferJob?.cancel()
        activeTransferJob = null
        _activeTransfer.value = null
        _busyMessage.value = null
    }

    fun downloadOrPlayCrossResult(item: CrossSearchResult, playImmediately: Boolean) =
        importSearch.downloadOrPlayCrossResult(item, playImmediately)

    fun startShazamRecognition(onRecognizedQuery: (String) -> Unit) =
        shazamYoutube.startShazamRecognition(onRecognizedQuery)

    fun cancelShazamRecognition() = shazamYoutube.cancelShazamRecognition()

    fun clearShazamMatch() = shazamYoutube.clearShazamMatch()

    fun inspectYoutubeLink(rawUrl: String): Unit = shazamYoutube.inspectYoutubeLink(rawUrl)

    fun dismissYoutubeOptions() = shazamYoutube.dismissYoutubeOptions()

    fun clearLastSavedVideo() = shazamYoutube.clearLastSavedVideo()

    fun downloadYoutubeOption(media: YoutubeMediaOptions, option: YoutubeFormatOption) =
        shazamYoutube.downloadYoutubeOption(media, option)

    fun importM3uOrText(playlistName: String, rawText: String) =
        importSearch.importM3uOrText(playlistName, rawText)

    fun importSharedUris(uris: List<Uri>, autoPlayFirst: Boolean) =
        importSearch.importSharedUris(uris, autoPlayFirst)

    fun startHealAndDownload(playlistId: String?, includeAvailable: Boolean) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим перед загрузкой"
            return
        }
        HealWorker.enqueue(app, playlistId, includeAvailable = includeAvailable)
        _bannerMessage.value = if (includeAvailable) {
            "Запущено восстановление и оффлайн-загрузка всех треков в фоне"
        } else {
            "Запущено восстановление заблокированных треков в фоне"
        }
    }

    fun downloadSelected(playlistId: String?, orderedIds: List<String>? = null) {
        val selected = _selectedTrackIds.value
        val ids = if (orderedIds != null) {
            orderedIds.filter { it in selected }.distinct()
        } else {
            selected.toList()
        }
        if (ids.isEmpty()) return
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим перед загрузкой"
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.setHealQueue(ids)
            }
            HealWorker.enqueueQueue(app, playlistId, append = false, cumulativeDone = 0, grandTotal = ids.size)
            _selectedTrackIds.value = emptySet()
            _bannerMessage.value = "Поставлено в загрузку: ${ids.size} треков"
        }
    }

    fun enqueueDownloadBatch(trackIds: List<String>, playlistId: String?) {
        val uniqueIds = trackIds.distinct()
        if (uniqueIds.isEmpty()) return
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим перед загрузкой"
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.setHealQueue(uniqueIds)
            }
            HealWorker.enqueueQueue(app, playlistId, append = false, cumulativeDone = 0, grandTotal = uniqueIds.size)
            _bannerMessage.value = "Поставлено в загрузку: ${uniqueIds.size} треков"
        }
    }

    fun retryFailed(playlistId: String?) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим перед загрузкой"
            return
        }
        viewModelScope.launch {
            val failedIds = store.state.value.tracks
                .filter { t ->
                    (playlistId == null || t.playlistId == playlistId) &&
                        (t.status == TrackStatus.UNRESOLVED || (t.lastError != null && !t.isPlayableOffline))
                }
                .map { it.id }
            if (failedIds.isEmpty()) return@launch
            withContext(Dispatchers.IO) {
                store.setHealQueue(failedIds)
            }
            HealWorker.enqueueQueue(app, playlistId, append = false, cumulativeDone = 0, grandTotal = failedIds.size)
            _bannerMessage.value = "Повтор загрузки: ${failedIds.size} треков"
        }
    }

    fun retryNetworkErrorsOnly(playlistId: String?) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим перед загрузкой"
            return
        }
        viewModelScope.launch {
            val netFailedIds = store.state.value.tracks
                .filter { t ->
                    (playlistId == null || t.playlistId == playlistId) &&
                        !t.isPlayableOffline &&
                        !t.lastError.isNullOrBlank() &&
                        BuiltInVpnManager.isNetworkOrBlockError(IllegalStateException(t.lastError))
                }
                .map { it.id }
            if (netFailedIds.isEmpty()) {
                _bannerMessage.value = "Сетевых ошибок для повтора не найдено"
                return@launch
            }
            withContext(Dispatchers.IO) {
                store.setHealQueue(netFailedIds)
            }
            HealWorker.enqueueQueue(app, playlistId, append = false, cumulativeDone = 0, grandTotal = netFailedIds.size)
            _bannerMessage.value = "Повтор сетевых ошибок: ${netFailedIds.size} треков"
        }
    }

    fun enrichMissingArtworkAndLyrics(playlistId: String?) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим для загрузки обложек и текстов"
            return
        }
        com.savewave.app.media.ArtworkLyricsEnrichWorker.enqueue(
            context = app,
            playlistId = playlistId,
            wifiOnly = store.state.value.wifiOnlyDownloads
        )
        _bannerMessage.value = "Запущена фоновая докачка недостающих обложек и текстов"
    }

    fun stopHealing() {
        HealWorker.cancelAll(app)
        viewModelScope.launch(Dispatchers.IO) {
            store.setHealQueue(emptyList())
            store.flushNow(withBackup = true)
        }
        _bannerMessage.value = "Загрузка остановлена"
    }

    fun confirmCandidate(trackId: String, candidate: MatchCandidate) {
        store.updateTrack(trackId) {
            it.copy(
                healedSource = candidate.source,
                healedUrl = candidate.url,
                matchConfidence = candidate.confidence,
                status = TrackStatus.BLOCKED_NEEDS_HEAL,
                lastError = null
            )
        }
        HealWorker.enqueue(app, null, includeAvailable = true)
        _bannerMessage.value = "Подтверждено: ${candidate.title}. Ставим в загрузку…"
    }

    fun clearTracks(playlistId: String?) {
        viewModelScope.launch {
            HealWorker.cancel(app, playlistId)
            val removedIds = withContext(Dispatchers.IO) {
                store.clearPlaylistsAndTracks(playlistId)
            }
            val mc = controller
            if (mc != null && (playlistId == null || removedIds.contains(mc.currentMediaItem?.mediaId))) {
                mc.stop()
                mc.clearMediaItems()
                queueDirty = true
                syncPlayerUi()
            }
            if (playlistId == null || _selectedPlaylistId.value == playlistId) {
                _selectedPlaylistId.value = if (playlistId == null) null else store.state.value.playlists.firstOrNull()?.id
            }
            _selectedTrackIds.value = _selectedTrackIds.value - removedIds
            _bannerMessage.value = if (playlistId == null) "Список песен очищен" else "Плейлист удалён"
        }
    }

    fun deleteTracks(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            val previousUndo = _pendingUndoTracks.value
            val idSet = trackIds.toSet()
            val snapshotToUndo = store.state.value.tracks.filter { it.id in idSet }
            val removedIds = withContext(Dispatchers.IO) {
                if (previousUndo.isNotEmpty()) {
                    store.cleanupOrphanAudioPaths(previousUndo.mapNotNull { it.localPath })
                }
                store.removeTracksByIds(trackIds, deleteLocalFiles = false)
            }
            if (removedIds.isEmpty()) return@launch
            val mc = controller
            if (mc != null && removedIds.contains(mc.currentMediaItem?.mediaId)) {
                mc.stop()
                mc.clearMediaItems()
                queueDirty = true
                syncPlayerUi()
            }
            _selectedTrackIds.value = _selectedTrackIds.value - removedIds
            _pendingUndoTracks.value = snapshotToUndo.filter { it.id in removedIds }
        }
    }

    fun undoLastDelete() {
        val items = _pendingUndoTracks.value
        if (items.isEmpty()) return
        _pendingUndoTracks.value = emptyList()
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) { store.restoreTracks(items) }
            if (restored > 0) {
                _bannerMessage.value = "Восстановлено треков: $restored"
            }
        }
    }

    fun dismissUndoDelete() {
        val items = _pendingUndoTracks.value
        if (items.isEmpty()) return
        _pendingUndoTracks.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            store.cleanupOrphanAudioPaths(items.mapNotNull { it.localPath })
        }
    }

    fun deleteDownloadedFiles(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            val resetIds = withContext(Dispatchers.IO) {
                store.resetDownloadedFiles(trackIds)
            }
            if (resetIds.isEmpty()) return@launch
            val mc = controller
            if (mc != null && resetIds.contains(mc.currentMediaItem?.mediaId)) {
                mc.stop()
                mc.clearMediaItems()
                queueDirty = true
                syncPlayerUi()
            }
            _selectedTrackIds.value = _selectedTrackIds.value - resetIds
            _bannerMessage.value = "Удалены файлы: ${resetIds.size} (возвращены в «Не скачано»)"
        }
    }

    fun reconcileDownloads() {
        viewModelScope.launch(Dispatchers.IO) {
            if (store.reconcileMissingLocalFiles() > 0) {
                withContext(Dispatchers.Main) { syncPlayerUi() }
            }
        }
    }

    fun isAppOwnedAudioPath(path: String?): Boolean = store.isAppOwnedAudioPath(path)

    fun clearFilteredTracks(
        trackIds: Collection<String>,
        deleteFilesOnly: Boolean,
        pruneEmptyPlaylists: Boolean
    ) {
        val idList = trackIds.distinct()
        if (idList.isEmpty()) return
        viewModelScope.launch {
            val idSet = idList.toSet()
            if (priorityPlayTrackId != null && priorityPlayTrackId in idSet) {
                playRequestSeq.incrementAndGet()
                priorityPlayJob?.cancel()
                priorityPlayJob = null
                priorityPlayTrackId = null
            }
            idList.forEach { id ->
                HealWorker.cancelTrack(id)
                HealWorker.clearTrackProgress(id)
            }
            val affectedIds = withContext(Dispatchers.IO) {
                store.removeFromHealQueue(idSet)
                if (deleteFilesOnly) {
                    store.resetDownloadedFiles(idSet, onlyAppOwned = true)
                } else {
                    store.removeTracksByIds(idSet, deleteLocalFiles = true, pruneEmptyPlaylists = pruneEmptyPlaylists)
                }
            }
            if (store.remainingHealQueueCount() == 0 && idSet.size >= 20) {
                HealWorker.cancelAll(app)
            }
            if (affectedIds.isEmpty()) {
                _bannerMessage.value = if (deleteFilesOnly) {
                    "Нет скачанных приложением файлов для удаления"
                } else {
                    "Не найдено подходящих треков для очистки"
                }
                return@launch
            }
            val mc = controller
            if (mc != null && affectedIds.contains(mc.currentMediaItem?.mediaId)) {
                mc.stop()
                mc.clearMediaItems()
                queueDirty = true
                syncPlayerUi()
            }
            val curPlId = _selectedPlaylistId.value
            if (!deleteFilesOnly && curPlId != null && store.state.value.playlists.none { it.id == curPlId }) {
                _selectedPlaylistId.value = store.state.value.playlists.firstOrNull()?.id
            }
            _selectedTrackIds.value = _selectedTrackIds.value - affectedIds
            _bannerMessage.value = if (deleteFilesOnly) {
                "Удалены скачанные файлы: ${affectedIds.size} (треки остались в списке)"
            } else {
                "Удалено треков: ${affectedIds.size}"
            }
        }
    }

    fun playOrDownloadTrack(queueTracks: List<TrackItem>, track: TrackItem) {
        val allowStream = app.isNetworkAllowed()
        val latestTrack = store.state.value.tracks.firstOrNull { it.id == track.id } ?: track
        if (latestTrack.isPlayableOffline || (allowStream && latestTrack.isStreamableSubsonic)) {
            playTracks(queueTracks, latestTrack.id)
            return
        }
        if (!allowStream) {
            _bannerMessage.value = "Отключите оффлайн-режим, чтобы скачать и включить трек"
            return
        }
        if (latestTrack.status == TrackStatus.METADATA_UNKNOWN) {
            _bannerMessage.value = "Недостаточно данных трека для поиска"
            return
        }
        val reqId = playRequestSeq.incrementAndGet()
        priorityPlayJob?.cancel()
        priorityPlayTrackId = latestTrack.id
        val queueIdsSnapshot = queueTracks.map { it.id }
        _bannerMessage.value = "Скачиваем и включаем: ${latestTrack.title.ifBlank { latestTrack.artist }}…"
        priorityPlayJob = viewModelScope.launch {
            var settled = false
            var instantStreamStarted = false
            val prevStatus = latestTrack.status
            try {
                suspend fun startInstantStreamIfCurrent(streamUrl: String) {
                    if (reqId != playRequestSeq.get()) return
                    val streamItem = SaveWaveMediaService.toDirectStreamMediaItem(latestTrack, streamUrl) ?: return
                    withContext(Dispatchers.Main) {
                        if (reqId != playRequestSeq.get()) return@withContext
                        val existingOffline = queueTracks
                            .filter { it.isPlayableOffline && it.id != latestTrack.id }
                            .mapNotNull { SaveWaveMediaService.toPlayableMediaItem(it) }
                        val insertPos = queueTracks.indexOfFirst { it.id == latestTrack.id }.coerceAtLeast(0)
                        val before = existingOffline.take(insertPos.coerceAtMost(existingOffline.size))
                        val after = existingOffline.drop(before.size)
                        val combined = before + streamItem + after
                        val startIdx = before.size
                        runWithController { mc ->
                            mc.setMediaItems(combined, startIdx, 0L)
                            mc.prepare()
                            mc.play()
                            queueDirty = true
                            syncPlayerUi()
                        }
                        instantStreamStarted = true
                        _bannerMessage.value = "Играем сразу + сохраняем в оффлайн: ${latestTrack.title.ifBlank { latestTrack.artist }}"
                    }
                }

                val downloadedTrack = withContext(Dispatchers.IO) {
                    HealWorker.cancelTrack(latestTrack.id)
                    store.removeFromHealQueue(listOf(latestTrack.id))
                    val curNow = store.state.value.tracks.firstOrNull { it.id == latestTrack.id } ?: return@withContext null
                    if (curNow.isPlayableOffline) {
                        settled = true
                        return@withContext curNow
                    }
                    if (!store.updateTrackIfPresent(curNow.id) { it.copy(status = TrackStatus.HEALING, lastError = null) }) {
                        return@withContext null
                    }
                    val onDlProgress: (Long, Long, Float?) -> Unit = { read, total, frac ->
                        HealWorker.updateTrackProgress(
                            curNow.id,
                            HealWorker.TrackDownloadProgress(stage = "Скачивание", bytesRead = read, totalBytes = total, fraction = frac)
                        )
                    }
                    val qualityMode = store.state.value.qualityMode
                    val ymToken = store.getYmToken()
                    val ymCookie = store.getYmCookieHeader()
                    val vkToken = store.getVkWebToken()
                    val vkClientId = store.getVkClientId()
                    val vkCookie = store.getVkCookieHeader()

                    suspend fun commitResult(
                        file: File,
                        ext: String,
                        sourceLabel: String,
                        sourceUrl: String,
                        confidence: Double,
                        alternatives: List<MatchCandidate> = curNow.pendingCandidates
                    ): TrackItem? {
                        HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Теги", fraction = 1f))
                        val integrity = AudioHealer.verifyAudioIntegrity(file)
                        if (integrity.isFailure) {
                            runCatching { file.delete() }
                            return null
                        }
                        val albumFallback = store.state.value.playlists.firstOrNull { it.id == curNow.playlistId }?.name
                        AudioTagWriter.writeTagsAndArtIfSupported(
                            context = app,
                            audioFile = file,
                            ext = ext,
                            track = curNow,
                            albumFallback = albumFallback,
                            artworkRepo = app.artworkLyricsRepo,
                            fastBatchMode = false
                        )
                        val rgInfo = AudioTagWriter.readReplayGainInfo(file)
                        ensureActive()
                        val kept = store.updateTrackIfPresent(curNow.id) {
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
                        if (!kept) {
                            runCatching { file.delete() }
                            return null
                        }
                        settled = true
                        store.flushNow(withBackup = false)
                        return store.state.value.tracks.firstOrNull { it.id == curNow.id }
                    }

                    suspend fun tryDirectAndYm(): TrackItem? {
                        val directUrl = curNow.directStreamUrl?.takeIf {
                            AudioHealer.isAllowedVkStreamUrl(it) ||
                                (curNow.sourcePlatform == SourcePlatform.BANDCAMP && AudioHealer.isSafePublicHttpsUrl(it, false)) ||
                                (curNow.sourcePlatform == SourcePlatform.OPENSUBSONIC && OpenSubsonicClient.isAllowedServerUrl(it))
                        }
                        if (!directUrl.isNullOrBlank()) {
                            HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Подключение"))
                            if (AudioHealer.isAllowedVkStreamUrl(directUrl) || curNow.sourcePlatform == SourcePlatform.BANDCAMP) {
                                startInstantStreamIfCurrent(directUrl)
                            }
                            val dl = if (AudioHealer.isAllowedVkStreamUrl(directUrl)) {
                                searchHealer.downloadDirectAudioFile(directUrl, store.audioDir, curNow.id, onProgress = onDlProgress)
                            } else {
                                val forcedExt = curNow.localExt?.takeIf { it.isNotBlank() } ?: "mp3"
                                searchHealer.downloadGenericDirectAudio(directUrl, store.audioDir, curNow.id, forcedExt = forcedExt, onProgress = onDlProgress)
                            }
                            dl.getOrNull()?.let { (file, ext) ->
                                val label = when (curNow.sourcePlatform) {
                                    SourcePlatform.BANDCAMP -> "Bandcamp"
                                    SourcePlatform.OPENSUBSONIC -> "Subsonic"
                                    else -> "VK"
                                }
                                commitResult(file, ext, label, directUrl, 1.0)?.let { return it }
                            }
                        }
                        val ymId = curNow.ymTrackId
                        if (curNow.sourcePlatform == SourcePlatform.YANDEX_MUSIC && curNow.originalAvailable &&
                            !ymId.isNullOrBlank() && (ymToken.isNotBlank() || ymCookie.isNotBlank())
                        ) {
                            HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Подключение"))
                            val ymStream = ymImporter.resolveDirectStream(ymId, ymToken, ymCookie, qualityMode)
                            if (ymStream != null) {
                                startInstantStreamIfCurrent(ymStream.url)
                                val dl = searchHealer.downloadGenericDirectAudio(ymStream.url, store.audioDir, curNow.id, forcedExt = ymStream.ext, onProgress = onDlProgress)
                                dl.getOrNull()?.let { (file, ext) ->
                                    val label = if (ext == "flac") "YM FLAC" else "YM ${ymStream.bitrateKbps}k"
                                    commitResult(file, ext, label, ymStream.url, 1.0)?.let { return it }
                                }
                            }
                        }
                        return null
                    }

                    tryDirectAndYm()?.let { return@withContext it }

                    suspend fun downloadCand(cand: MatchCandidate): Pair<Result<Pair<File, String>>, String> {
                        if (cand.source == "Яндекс" && !cand.ymTrackId.isNullOrBlank() && (ymToken.isNotBlank() || ymCookie.isNotBlank())) {
                            val stream = ymImporter.resolveDirectStream(cand.ymTrackId!!, ymToken, ymCookie, qualityMode)
                            if (stream != null) {
                                val label = if (stream.ext == "flac") "YM FLAC" else "YM ${stream.bitrateKbps}k"
                                return searchHealer.downloadGenericDirectAudio(stream.url, store.audioDir, curNow.id, forcedExt = stream.ext, onProgress = onDlProgress) to label
                            }
                            return Result.failure<Pair<File, String>>(IllegalStateException("Яндекс Музыка требует авторизацию")) to "Яндекс"
                        }
                        if (cand.source == "ВК" && !cand.directStreamUrl.isNullOrBlank() && AudioHealer.isAllowedVkStreamUrl(cand.directStreamUrl!!)) {
                            return searchHealer.downloadDirectAudioFile(cand.directStreamUrl!!, store.audioDir, curNow.id, onProgress = onDlProgress) to "ВК"
                        }
                        return searchHealer.downloadAudioToFile(cand.url, store.audioDir, curNow.id, qualityMode, onProgress = onDlProgress) to cand.source
                    }

                    val approvedUrl = curNow.healedUrl
                    if (!approvedUrl.isNullOrBlank()) {
                        val approvedCand = curNow.pendingCandidates.firstOrNull { it.url == approvedUrl } ?: MatchCandidate(
                            source = curNow.healedSource ?: curNow.sourcePlatform.name,
                            title = curNow.title,
                            uploader = curNow.artist,
                            url = approvedUrl,
                            durationSec = curNow.durationSec,
                            confidence = curNow.matchConfidence.coerceAtLeast(0.8),
                            reason = "approved",
                            ymTrackId = curNow.ymTrackId,
                            directStreamUrl = curNow.directStreamUrl
                        )
                        HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Подключение"))
                        var (dl, label) = downloadCand(approvedCand)
                        if (dl.isFailure && BuiltInVpnManager.isNetworkOrBlockError(dl.exceptionOrNull()) &&
                            store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                            !app.vpnManager.isRunning() && app.vpnManager.ensureConnectedForAutoFallback()
                        ) {
                            val retry = downloadCand(approvedCand)
                            dl = retry.first
                            label = retry.second
                        }
                        dl.getOrNull()?.let { (file, ext) ->
                            commitResult(file, ext, label, approvedUrl, curNow.matchConfidence.coerceAtLeast(0.8))?.let {
                                return@withContext it
                            }
                        }
                    }

                    val ymHasAuth = ymToken.isNotBlank() || ymCookie.isNotBlank()
                    val vkSearchFn: (suspend (String) -> List<CrossSearchResult>)? =
                        if ((vkToken.isNotBlank() && vkClientId.isNotBlank()) || vkCookie.isNotBlank()) {
                            { q -> vkImporter.searchVkAudio(q, vkToken, vkClientId, vkCookie, probeQuality = false) }
                        } else null

                    for (vpnPass in 0..1) {
                        ensureActive()
                        HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Поиск"))
                        var needVpnRetry = false
                        when (val res = searchHealer.findReplacements(curNow, ymHasAuth = ymHasAuth, extraSearch = vkSearchFn)) {
                            is HealResolution.AutoMatched -> {
                                val attempts = (listOf(res.candidate) + res.alternatives).distinctBy { it.url }.take(4)
                                var lastErr = "Ошибка скачивания"
                                var sawBlock = false
                                for (cand in attempts) {
                                    ensureActive()
                                    HealWorker.updateTrackProgress(curNow.id, HealWorker.TrackDownloadProgress(stage = "Подключение"))
                                    val (dl, label) = downloadCand(cand)
                                    val pair = dl.getOrNull()
                                    if (pair != null) {
                                        commitResult(pair.first, pair.second, label, cand.url, cand.confidence, res.alternatives)?.let {
                                            return@withContext it
                                        }
                                    } else {
                                        val err = dl.exceptionOrNull()
                                        if (BuiltInVpnManager.isNetworkOrBlockError(err)) sawBlock = true
                                        lastErr = "${cand.source}: ${err?.message ?: "ошибка"}"
                                    }
                                }
                                if (vpnPass == 0 && sawBlock && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                                    !app.vpnManager.isRunning() && app.vpnManager.ensureConnectedForAutoFallback()
                                ) {
                                    needVpnRetry = true
                                } else {
                                    store.updateTrackIfPresent(curNow.id) {
                                        it.copy(
                                            status = TrackStatus.UNRESOLVED,
                                            healedSource = res.candidate.source,
                                            healedUrl = null,
                                            matchConfidence = res.candidate.confidence,
                                            pendingCandidates = res.alternatives,
                                            lastError = lastErr
                                        )
                                    }
                                    settled = true
                                }
                            }
                            is HealResolution.NeedsConfirmation -> {
                                store.updateTrackIfPresent(curNow.id) {
                                    it.copy(
                                        status = TrackStatus.NEEDS_CONFIRMATION,
                                        pendingCandidates = res.candidates,
                                        matchConfidence = res.candidates.firstOrNull()?.confidence ?: 0.0,
                                        lastError = null
                                    )
                                }
                                settled = true
                            }
                            is HealResolution.Unresolved -> {
                                if (vpnPass == 0 && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                                    !app.vpnManager.isRunning() && app.vpnManager.ensureConnectedForAutoFallback()
                                ) {
                                    needVpnRetry = true
                                } else {
                                    store.updateTrackIfPresent(curNow.id) {
                                        it.copy(status = TrackStatus.UNRESOLVED, lastError = res.reason)
                                    }
                                    settled = true
                                }
                            }
                        }
                        if (!needVpnRetry) break
                    }
                    null
                }
                if (downloadedTrack != null && reqId == playRequestSeq.get()) {
                    if (!instantStreamStarted) {
                        val byId = store.state.value.tracks.associateBy { it.id }
                        val freshQueue = queueIdsSnapshot.mapNotNull { byId[it] }
                        playTracksInternal(freshQueue.ifEmpty { listOf(downloadedTrack) }, downloadedTrack.id)
                    } else {
                        _bannerMessage.value = "Сохранено в оффлайн: ${downloadedTrack.title.ifBlank { downloadedTrack.artist }}"
                    }
                } else if (downloadedTrack == null && reqId == playRequestSeq.get()) {
                    val updated = store.state.value.tracks.firstOrNull { it.id == latestTrack.id }
                    if (updated?.status == TrackStatus.NEEDS_CONFIRMATION) {
                        _bannerMessage.value = "Выберите подходящую версию трека в списке"
                    } else if (updated?.status == TrackStatus.UNRESOLVED) {
                        _bannerMessage.value = "Не удалось скачать: ${updated.lastError ?: "источник недоступен"}"
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                val supersededBySameTrack = priorityPlayTrackId == latestTrack.id && reqId != playRequestSeq.get()
                if (!supersededBySameTrack) {
                    HealWorker.clearTrackProgress(latestTrack.id)
                    if (!settled) {
                        withContext(Dispatchers.IO) {
                            store.updateTrackIfPresent(latestTrack.id) { cur ->
                                if (cur.status == TrackStatus.HEALING) cur.copy(status = prevStatus) else cur
                            }
                        }
                    }
                }
                if (reqId == playRequestSeq.get() && priorityPlayTrackId == latestTrack.id) {
                    priorityPlayTrackId = null
                }
            }
        }
    }

    fun playTracks(tracks: List<TrackItem>, startTrackId: String? = null) {
        playRequestSeq.incrementAndGet()
        playTracksInternal(tracks, startTrackId)
    }

    private fun playTracksInternal(tracks: List<TrackItem>, startTrackId: String? = null) {
        val allowStream = app.isNetworkAllowed()
        val playableTracks = tracks.filter { it.isPlayableOffline || (allowStream && it.isStreamableSubsonic) }
        if (playableTracks.isEmpty()) {
            _bannerMessage.value = "Сначала скачайте треки для оффлайна"
            return
        }
        val startIndex = if (startTrackId != null) {
            playableTracks.indexOfFirst { it.id == startTrackId }.coerceAtLeast(0)
        } else 0
        if (stationCastState.value.status == StationConnStatus.CONNECTED) {
            controller?.pause()
            app.stationCastManager.playQueue(playableTracks, startIndex)
            return
        }
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) {
            controller?.pause()
            lanCast.playQueue(playableTracks, startIndex)
            return
        }
        val mediaItems = playableTracks.mapNotNull { SaveWaveMediaService.toPlayableMediaItem(it) }
        if (mediaItems.isEmpty()) {
            _bannerMessage.value = "Сначала скачайте треки для оффлайна"
            return
        }
        val targetId = playableTracks.getOrNull(startIndex)?.id
        val mediaStartIdx = targetId?.let { tid -> mediaItems.indexOfFirst { it.mediaId == tid } }?.takeIf { it >= 0 } ?: 0
        val effectiveTrackId = mediaItems.getOrNull(mediaStartIdx)?.mediaId
        val resumeMs = if (effectiveTrackId != null) store.state.value.perTrackPositionsMs[effectiveTrackId] ?: 0L else 0L
        runWithController { mc ->
            mc.setMediaItems(mediaItems, mediaStartIdx, resumeMs)
            mc.prepare()
            mc.play()
            queueDirty = true
            syncPlayerUi()
        }
    }

    fun togglePlayPause() {
        val stCast = stationCastState.value
        if (stCast.status == StationConnStatus.CONNECTED) {
            if (stCast.playerState.status == "playing") app.stationCastManager.sendPause()
            else app.stationCastManager.sendPlay()
            return
        }
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) {
            lanCast.togglePlayPause()
            return
        }
        runWithController { mc ->
            if (mc.isPlaying) {
                playRequestSeq.incrementAndGet()
                mc.pause()
            } else {
                if (mc.mediaItemCount == 0) {
                    val pid = _selectedPlaylistId.value
                    val tracks = store.state.value.tracks.filter { pid == null || it.playlistId == pid }
                    playTracks(tracks)
                } else {
                    mc.play()
                }
            }
            syncPlayerUi()
        }
    }

    fun skipNext() {
        val cur = _playerState.value
        if (cur.currentTrackId != null && cur.durationMs > 30_000L && cur.positionMs < (cur.durationMs * 0.30).toLong()) {
            val tid = cur.currentTrackId
            val art = cur.artist
            val tit = cur.title
            viewModelScope.launch(Dispatchers.IO) {
                store.recordFeedbackEvent(tid, art, tit, TrackFeedbackEventType.SKIP)
            }
        }
        if (stationCastState.value.status == StationConnStatus.CONNECTED) {
            app.stationCastManager.sendNext()
            return
        }
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) {
            lanCast.next()
            return
        }
        controller?.let {
            if (it.hasNextMediaItem()) it.seekToNextMediaItem()
            syncPlayerUi()
        }
    }

    fun skipPrev() {
        if (stationCastState.value.status == StationConnStatus.CONNECTED) {
            app.stationCastManager.sendPrev()
            return
        }
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) {
            lanCast.prev()
            return
        }
        controller?.let {
            if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem()
            syncPlayerUi()
        }
    }

    fun seekTo(positionMs: Long) {
        if (stationCastState.value.status == StationConnStatus.CONNECTED) {
            app.stationCastManager.sendSeekSec((positionMs / 1000L).coerceAtLeast(0L))
            return
        }
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) {
            lanCast.seekMs(positionMs)
            return
        }
        controller?.seekTo(positionMs.coerceAtLeast(0L))
        syncPlayerUi()
    }

    fun toggleShuffle() {
        controller?.let {
            it.shuffleModeEnabled = !it.shuffleModeEnabled
            syncPlayerUi()
        }
    }

    fun toggleRepeat() {
        controller?.let {
            it.repeatMode = if (it.repeatMode == Player.REPEAT_MODE_OFF) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
            syncPlayerUi()
        }
    }

    fun seekToQueueIndex(index: Int) {
        controller?.let {
            if (index in 0 until it.mediaItemCount) {
                it.seekToDefaultPosition(index)
                it.prepare()
                it.play()
                syncPlayerUi()
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val mc = controller ?: return
        val count = mc.mediaItemCount
        if (fromIndex !in 0 until count || toIndex !in 0 until count || fromIndex == toIndex) return
        mc.moveMediaItem(fromIndex, toIndex)
        queueDirty = true
        syncPlayerUi()
    }

    fun removeQueueItem(index: Int) {
        val mc = controller ?: return
        val count = mc.mediaItemCount
        if (index !in 0 until count) return
        mc.removeMediaItem(index)
        queueDirty = true
        syncPlayerUi()
    }

    fun setPlaybackSpeed(speed: Float) =
        setPlaybackParams(speed = speed, pitch = _playerState.value.playbackPitch)

    fun setPlaybackPitch(pitch: Float) =
        setPlaybackParams(speed = _playerState.value.playbackSpeed, pitch = pitch)

    fun setPlaybackParams(speed: Float, pitch: Float) {
        val spd = speed.coerceIn(0.5f, 2.0f)
        val pit = pitch.coerceIn(0.5f, 2.0f)
        val mc = controller ?: return
        val args = Bundle().apply {
            putFloat(SaveWaveMediaService.EXTRA_SPEED, spd)
            putFloat(SaveWaveMediaService.EXTRA_PITCH, pit)
        }
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_SET_PLAYBACK_PARAMS, Bundle.EMPTY), args)
        syncPlayerUi()
    }

    fun toggleAbLoopStep() {
        val cur = _playerState.value
        val curPos = cur.positionMs.coerceAtLeast(0L)
        val activeLoop = SaveWaveMediaService.abLoopRange.value
        if (activeLoop != null) {
            clearAbLoop()
            return
        }
        val anchor = pendingAbAnchorMs
        if (anchor == null) {
            pendingAbAnchorMs = curPos
            syncPlayerUi()
            _bannerMessage.value = "Точка A: ${curPos / 1000L}с — нажмите ещё раз для B"
        } else {
            val a = minOf(anchor, curPos)
            val b = maxOf(anchor, curPos)
            if (b - a < 500L) {
                clearAbLoop()
                _bannerMessage.value = "Интервал A-B слишком короткий"
                return
            }
            pendingAbAnchorMs = a
            controller?.sendCustomCommand(
                SessionCommand(SaveWaveMediaService.ACTION_SET_AB_LOOP, Bundle.EMPTY),
                Bundle().apply {
                    putLong(SaveWaveMediaService.EXTRA_AB_START_MS, a)
                    putLong(SaveWaveMediaService.EXTRA_AB_END_MS, b)
                }
            )
            syncPlayerUi()
            _bannerMessage.value = "Петля A–B активна (${a / 1000L}с – ${b / 1000L}с)"
        }
    }

    fun clearAbLoop() {
        pendingAbAnchorMs = null
        controller?.sendCustomCommand(
            SessionCommand(SaveWaveMediaService.ACTION_SET_AB_LOOP, Bundle.EMPTY),
            Bundle().apply {
                putLong(SaveWaveMediaService.EXTRA_AB_START_MS, -1L)
                putLong(SaveWaveMediaService.EXTRA_AB_END_MS, -1L)
            }
        )
        syncPlayerUi()
    }

    fun playNextTrack(track: TrackItem) {
        if (!track.isPlayableOffline) {
            _bannerMessage.value = "Сначала скачайте трек «${track.title}»"
            return
        }
        val mc = controller ?: run {
            _bannerMessage.value = "Плеер ещё подключается"
            return
        }
        if (mc.mediaItemCount == 0) {
            playTracks(listOf(track), track.id)
            return
        }
        val item = SaveWaveMediaService.toPlayableMediaItem(track) ?: return
        val insertIdx = (mc.currentMediaItemIndex + 1).coerceIn(0, mc.mediaItemCount)
        mc.addMediaItem(insertIdx, item)
        queueDirty = true
        syncPlayerUi()
        _bannerMessage.value = "Следующим: ${track.artist} — ${track.title}"
    }

    fun playFromVoiceSearch(rawQuery: String) {
        val offline = store.state.value.tracks.filter { it.isPlayableOffline }
        if (offline.isEmpty()) {
            _bannerMessage.value = "Нет скачанных треков для голосового запуска"
            return
        }
        val matches = offline.filter { SaveWaveMediaService.matchesTrackQuery(it, rawQuery) }
        if (matches.isEmpty()) {
            _bannerMessage.value = "В библиотеке не найден трек по запросу «$rawQuery»"
            return
        }
        playTracks(matches, matches.first().id)
    }

    fun handoffToStation() {
        val st = store.state.value
        val cur = _playerState.value
        stationCast.handoffToStation(
            tracks = st.tracks,
            currentTrackId = cur.currentTrackId,
            positionMs = cur.positionMs,
            selectedPlaylistId = _selectedPlaylistId.value,
            onPauseLocalPlayer = { controller?.pause() }
        )
    }

    fun handoffFromStation() {
        stationCast.handoffFromStation(store.state.value.tracks) { queue, startId, posMs ->
            val mc = controller ?: return@handoffFromStation
            val items = queue.mapNotNull { SaveWaveMediaService.toPlayableMediaItem(it) }
            if (items.isEmpty()) return@handoffFromStation
            val startIdx = items.indexOfFirst { it.mediaId == startId }.coerceAtLeast(0)
            mc.setMediaItems(items, startIdx, posMs)
            mc.prepare()
            mc.play()
            queueDirty = true
            syncPlayerUi()
        }
    }

    fun setSleepTimer(minutes: Int) {
        val mc = controller ?: return
        val args = Bundle().apply { putInt(SaveWaveMediaService.EXTRA_SLEEP_MINUTES, minutes) }
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_SLEEP_TIMER, Bundle.EMPTY), args)
        syncPlayerUi()
    }

    fun updateEqualizer(
        enabled: Boolean,
        presetIndex: Int,
        bassStrength: Int,
        bandLevelsMb: List<Int>,
        deviceKey: String? = eqState.value.activeDeviceKey
    ) {
        val mc = controller
        if (mc == null) {
            store.saveEqProfile(
                deviceKey = deviceKey,
                config = EqProfileConfig(
                    enabled = enabled,
                    presetIndex = presetIndex,
                    bassStrength = bassStrength,
                    bandLevelsMb = bandLevelsMb,
                    bandCentersHz = eqState.value.bandCentersHz
                ),
                activeDeviceKey = eqState.value.activeDeviceKey
            )
            _bannerMessage.value = "Профиль эквалайзера сохранён для устройства"
            return
        }
        val args = Bundle().apply {
            putBoolean(SaveWaveMediaService.EXTRA_EQ_ENABLED, enabled)
            putInt(SaveWaveMediaService.EXTRA_EQ_PRESET, presetIndex)
            putInt(SaveWaveMediaService.EXTRA_EQ_BASS, bassStrength)
            putIntArray(SaveWaveMediaService.EXTRA_EQ_BANDS, bandLevelsMb.toIntArray())
            if (!deviceKey.isNullOrBlank()) putString(SaveWaveMediaService.EXTRA_EQ_DEVICE_KEY, deviceKey)
            else putString(SaveWaveMediaService.EXTRA_EQ_DEVICE_KEY, "")
        }
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_SET_EQ, Bundle.EMPTY), args)
    }

    fun updateQualityMode(mode: AudioQualityMode) = store.updateSettings(qualityMode = mode)

    fun updateExportTemplate(template: ExportFolderTemplate) = store.updateSettings(exportTemplate = template)

    fun updateAutoExportToPhoneMusic(enabled: Boolean) {
        store.updateSettings(autoExportToPhoneMusic = enabled)
        _bannerMessage.value = if (enabled) {
            "Новые скачанные треки будут автоматически сохраняться в Music/TuneArk"
        } else {
            "Автосохранение в Music/TuneArk отключено (треки остаются внутри TuneArk)"
        }
    }

    fun updateAmoledTheme(amoled: Boolean) = store.updateSettings(amoledTheme = amoled)

    fun updateTheme(themeId: AppThemeId) = store.updateSettings(themeId = themeId)

    fun updateAtmosphere(
        fogSpeed: Float? = null,
        fogIntensity: Float? = null,
        subtleAnimations: Boolean? = null,
        dynamicCoverFog: Boolean? = null
    ) = store.updateAtmosphere(fogSpeed, fogIntensity, subtleAnimations, dynamicCoverFog)

    fun saveCustomTheme(config: CustomThemeConfig, activate: Boolean = true) =
        store.updateCustomTheme(config, activate)

    fun setCustomBackground(uri: Uri) {
        val gen = customBgGen.incrementAndGet()
        customBgJob?.cancel()
        customBgJob = viewModelScope.launch {
            _busyMessage.value = "Готовим фоновое изображение…"
            try {
                val res = withContext(Dispatchers.IO) {
                    synchronized(customBgGen) {
                        if (gen != customBgGen.get() || !isActive) {
                            return@synchronized null
                        }
                        val saved = customBgStorage.saveFromUri(app, uri)
                        if (gen != customBgGen.get() || !isActive) {
                            customBgStorage.pruneUnused(store.state.value.customBgPath)
                            return@synchronized null
                        }
                        saved.onSuccess { newPath ->
                            store.updateCustomBackground(path = newPath)
                            customBgStorage.pruneUnused(store.state.value.customBgPath)
                        }
                        saved
                    }
                } ?: return@launch
                ensureActive()
                if (gen != customBgGen.get()) return@launch
                res.onSuccess {
                    _bannerMessage.value = "Собственный фон установлен"
                }.onFailure { err ->
                    _bannerMessage.value = "Не удалось установить фон: ${err.message}"
                }
            } finally {
                if (gen == customBgGen.get()) {
                    _busyMessage.value = null
                }
            }
        }
    }

    fun clearCustomBackground() {
        val gen = customBgGen.incrementAndGet()
        customBgJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(customBgGen) {
                if (gen == customBgGen.get()) {
                    store.updateCustomBackground(clearPath = true)
                    customBgStorage.pruneUnused(null)
                }
            }
        }
        _busyMessage.value = null
        _bannerMessage.value = "Фон сброшен на стандартный"
    }

    fun updateCustomBackgroundParams(
        dim: Float? = null,
        blurDp: Float? = null,
        fogOverlay: Boolean? = null
    ) = store.updateCustomBackground(dim = dim, blurDp = blurDp, fogOverlay = fogOverlay)

    suspend fun loadArtworkBitmapForUi(
        localPath: String?,
        coverUrl: String?,
        artist: String? = null,
        title: String? = null,
        maxPx: Int = 256
    ): Bitmap? = app.artworkLyricsRepo.loadTrackArtwork(
        localPath = localPath,
        coverUrl = coverUrl,
        artist = artist,
        title = title,
        maxPx = maxPx,
        allowFallbackLookup = false
    )

    fun isTrackLiked(artist: String, title: String): Boolean = dailyMixLib.isTrackLiked(artist, title)

    fun ensureDailyMix(force: Boolean = false) = dailyMixLib.ensureDailyMix(force)

    fun dislikeDailyMixItem(item: DailyMixItem) = dailyMixLib.dislikeDailyMixItem(item)

    fun playAllDailyMix() = dailyMixLib.playAllDailyMix()

    fun playDailyMixItem(item: DailyMixItem) = dailyMixLib.playDailyMixItem(item)

    fun toggleLikeDailyMixItem(item: DailyMixItem) = dailyMixLib.toggleLikeDailyMixItem(item)

    fun toggleLikeTrack(track: TrackItem) = dailyMixLib.toggleLikeTrack(track)

    fun toggleLikeCurrentTrack() = dailyMixLib.toggleLikeCurrentTrack(_playerState.value)

    fun updateProxyConfig(proxy: ProxyConfig) = networkUpdate.updateProxyConfig(proxy)

    fun connectBuiltInVpn() = networkUpdate.connectBuiltInVpn()

    fun disconnectBuiltInVpn() = networkUpdate.disconnectBuiltInVpn()

    fun selectVpnNode(index: Int) = networkUpdate.selectVpnNode(index)

    fun refreshVpnSubscription() = networkUpdate.refreshVpnSubscription()

    fun testProxyConnection(host: String, port: Int) = networkUpdate.testProxyConnection(host, port)

    fun exportToPhone(playlistId: String?) = backupExport.exportToPhone(playlistId)

    fun exportM3u8(playlistId: String?) = backupExport.exportM3u8(playlistId)

    fun saveAndUploadWebDav(config: WebDavConfig, password: String, playlistId: String?) =
        backupExport.saveAndUploadWebDav(config, password, playlistId)

    private fun restoreSavedPlaybackIfEmpty(mc: MediaController) {
        if (mc.mediaItemCount > 0) return
        val state = store.state.value
        val snap = state.playback
        val targetId = snap.currentTrackId ?: return
        val targetTrack = state.tracks.firstOrNull { it.id == targetId && it.isPlayableOffline } ?: return
        val scopeTracks = state.tracks.filter { it.playlistId == targetTrack.playlistId && it.isPlayableOffline }
        val items = scopeTracks.mapNotNull { SaveWaveMediaService.toPlayableMediaItem(it) }
        val idx = items.indexOfFirst { it.mediaId == targetId }
        if (idx >= 0) {
            val safePos = snap.positionMs.coerceAtLeast(0L)
            val bundle = Bundle().apply { putLong(SaveWaveMediaService.EXTRA_POSITION_MS, safePos) }
            mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_RESTORE_LAST_POSITION, Bundle.EMPTY), bundle)
            mc.setMediaItems(items, idx, safePos)
            mc.prepare()
            queueDirty = true
        }
    }

    fun seekRelative(deltaMs: Long) {
        val mc = controller ?: return
        val target = (mc.currentPosition + deltaMs).coerceIn(0L, mc.duration.coerceAtLeast(0L))
        mc.seekTo(target)
        syncPlayerUi()
    }

    fun toggleStopAfterCurrent() {
        val mc = controller ?: return
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_TOGGLE_STOP_AFTER_CURRENT, Bundle.EMPTY), Bundle.EMPTY)
    }

    fun adjustLyricsOffset(trackId: String?, deltaMs: Int) {
        if (trackId.isNullOrBlank()) return
        val cur = _lyricsState.value
        val next = ((cur.offsetMs + deltaMs).coerceIn(-30_000, 30_000))
        _lyricsState.value = cur.copy(offsetMs = next)
        store.updateTrackIfPresent(trackId) { it.copy(lyricsOffsetMs = next) }
    }

    fun resetLyricsOffset(trackId: String?) {
        if (trackId.isNullOrBlank()) return
        _lyricsState.value = _lyricsState.value.copy(offsetMs = 0)
        store.updateTrackIfPresent(trackId) { it.copy(lyricsOffsetMs = 0) }
    }

    fun updateAudioDsp(skipSilence: Boolean? = null, crossfadeSec: Int? = null, replayGainEnabled: Boolean? = null) {
        store.updateAudioDspSettings(skipSilence, crossfadeSec, replayGainEnabled)
        controller?.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_APPLY_DSP, Bundle.EMPTY), Bundle.EMPTY)
    }

    fun updateBehavior(autoResumeBluetooth: Boolean? = null, wifiOnlyDownloads: Boolean? = null, offlineOnly: Boolean? = null) {
        store.updateBehaviorSettings(autoResumeBluetooth, wifiOnlyDownloads, offlineOnly)
    }

    fun syncPlaylistByUrl(playlistId: String) = importSearch.syncPlaylistByUrl(playlistId)

    fun dedupeLibrary(playlistId: String?) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { store.mergeDuplicates(playlistId) }
            queueDirty = true
            syncPlayerUi()
            _bannerMessage.value = if (res.removedCount > 0) {
                "Удалено дублей: ${res.removedCount} (объединено групп: ${res.mergedGroups})"
            } else {
                "Дубликаты не найдены"
            }
        }
    }

    fun scanLocalAudioLibrary(groupByFolders: Boolean = false) {
        viewModelScope.launch {
            _busyMessage.value = "Сканируем музыку на устройстве…"
            val scanRes = LocalAudioImporter.scanAndAdoptMediaStore(app, store.audioDir, groupByFolders = groupByFolders)
            _busyMessage.value = null
            scanRes.onSuccess { scan ->
                val adoptRes = withContext(Dispatchers.IO) { store.adoptLocalScan(scan, replaceStaleLocal = true) }
                if (groupByFolders) {
                    _libraryGrouping.value = LibraryGrouping.FOLDERS
                    _selectedFolder.value = null
                } else {
                    _selectedPlaylistId.value = scan.playlists.firstOrNull()?.id ?: LocalAudioImporter.LOCAL_PLAYLIST_ID
                }
                queueDirty = true
                _bannerMessage.value = "Сканирование: найдено ${scan.tracks.size}, новых ${adoptRes.added}, пропущено шума ${scan.skippedCount}"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка сканирования: ${err.message}"
            }
        }
    }

    fun cancelSingleDownload(trackId: String) {
        var cancelled = HealWorker.cancelTrack(trackId)
        if (priorityPlayTrackId == trackId) {
            playRequestSeq.incrementAndGet()
            priorityPlayJob?.cancel()
            priorityPlayJob = null
            priorityPlayTrackId = null
            cancelled = true
        }
        HealWorker.clearTrackProgress(trackId)
        store.updateTrackIfPresent(trackId) { cur ->
            if (cur.status == TrackStatus.HEALING) {
                cur.copy(
                    status = if (cur.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL,
                    lastError = "Остановлено"
                )
            } else cur
        }
        if (cancelled) _bannerMessage.value = "Загрузка трека остановлена"
    }

    fun editTrackMetadataAndRetag(
        trackId: String,
        artist: String,
        title: String,
        albumName: String?,
        coverUrl: String?,
        customSourceUrl: String?,
        redownload: Boolean
    ) {
        viewModelScope.launch {
            val cleanCustomUrl = customSourceUrl?.trim()?.takeIf { it.isNotBlank() }
            if (cleanCustomUrl != null && !AudioHealer.isSafePublicHttpsUrl(cleanCustomUrl, vkHostsOnly = false)) {
                _bannerMessage.value = "Укажите безопасную HTTPS-ссылку (YouTube / SoundCloud / прямой поток)"
                return@launch
            }
            val mc = controller
            if (mc != null && mc.currentMediaItem?.mediaId == trackId && mc.isPlaying) {
                mc.pause()
            }
            val updated = withContext(Dispatchers.IO) {
                store.updateTrackMetadata(trackId, artist, title, albumName, coverUrl, cleanCustomUrl)
            } ?: return@launch

            val lp = updated.localPath
            if (!redownload && !lp.isNullOrBlank() && !lp.startsWith("content://")) {
                val f = File(lp)
                if (f.isFile) {
                    val albumFallback = store.state.value.playlists.firstOrNull { it.id == updated.playlistId }?.name
                    withContext(Dispatchers.IO) {
                        AudioTagWriter.writeTagsAndArtIfSupported(app, f, updated.localExt ?: f.extension, updated, albumFallback, app.artworkLyricsRepo)
                    }
                }
            }
            if (redownload) {
                if (!app.isNetworkAllowed()) {
                    _bannerMessage.value = "Отключите оффлайн-режим для загрузки"
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    store.updateTrackIfPresent(trackId) { cur ->
                        cur.copy(
                            status = TrackStatus.BLOCKED_NEEDS_HEAL,
                            healedUrl = cleanCustomUrl ?: cur.healedUrl,
                            localPath = null,
                            localExt = null,
                            lastError = null
                        )
                    }
                }
                HealWorker.enqueueSingleTrack(app, trackId)
                _bannerMessage.value = "Обновлено и поставлено в перекачивание"
            } else {
                _bannerMessage.value = "Метаданные и теги обновлены"
            }
        }
    }

    fun startSimilarWave(track: TrackItem) = dailyMixLib.startSimilarWave(track)

    fun startSimilarWaveById(trackId: String?) {
        val tr = trackId?.let { id -> store.state.value.tracks.firstOrNull { it.id == id } } ?: return
        dailyMixLib.startSimilarWave(tr)
    }

    fun buildBackupJson(playlistId: String? = null, passphrase: String? = null): String =
        backupExport.buildBackupPayload(playlistId, passphrase)

    fun embedTrackCoverFromUri(trackId: String, imageUri: Uri) {
        val track = store.state.value.tracks.firstOrNull { it.id == trackId } ?: return
        val path = track.localPath?.takeIf { it.isNotBlank() && !it.startsWith("content://") } ?: run {
            _bannerMessage.value = "Обложку можно вшить только в скачанный файл"
            return
        }
        val audioFile = File(path)
        if (!audioFile.isFile) {
            _bannerMessage.value = "Аудиофайл не найден на диске"
            return
        }
        viewModelScope.launch {
            _busyMessage.value = "Вшиваем обложку в тег…"
            try {
                val jpegBytes = withContext(Dispatchers.IO) { decodeAndEncodeCoverJpeg(imageUri, maxDimPx = 600) }
                if (jpegBytes == null || jpegBytes.isEmpty()) {
                    _bannerMessage.value = "Не удалось прочитать выбранное изображение"
                    return@launch
                }
                val mc = controller
                val needRelease = mc != null && (0 until mc.mediaItemCount).any { mc.getMediaItemAt(it).mediaId == trackId }
                val savedItems = if (needRelease && mc != null) List(mc.mediaItemCount) { mc.getMediaItemAt(it) } else emptyList()
                val savedIdx = if (needRelease && mc != null) mc.currentMediaItemIndex.coerceAtLeast(0) else 0
                val savedPos = if (needRelease && mc != null) mc.currentPosition.coerceAtLeast(0L) else 0L
                val wasPlaying = if (needRelease && mc != null) (mc.isPlaying || mc.playWhenReady) else false
                if (needRelease && mc != null) {
                    mc.stop()
                    mc.clearMediaItems()
                }
                val ok = try {
                    val ext = track.localExt ?: audioFile.extension
                    withContext(Dispatchers.IO) { AudioTagWriter.writeCoverBytesIfSupported(audioFile, ext, jpegBytes) }
                } finally {
                    if (needRelease && mc != null && savedItems.isNotEmpty() && mc.mediaItemCount == 0) {
                        val byId = store.state.value.tracks.associateBy { it.id }
                        val restored = savedItems.map { mi ->
                            byId[mi.mediaId]?.let { SaveWaveMediaService.toPlayableMediaItem(it) } ?: mi
                        }
                        if (restored.isNotEmpty()) {
                            mc.playWhenReady = wasPlaying
                            mc.setMediaItems(restored, savedIdx.coerceIn(0, restored.lastIndex), savedPos)
                            mc.prepare()
                            queueDirty = true
                            syncPlayerUi()
                        }
                    }
                }
                if (ok) {
                    app.artworkLyricsRepo.clearMemCache()
                    clearTrackTintCache()
                    _artworkRevision.value = _artworkRevision.value + 1
                    if (lastLoadedTrackId == trackId) {
                        loadArtworkAndLyricsForTrack(trackId, _playerState.value.coverUrl)
                    }
                    _bannerMessage.value = "Обложка вшита в файл"
                } else {
                    _bannerMessage.value = "Формат файла не поддерживает запись обложки"
                }
            } finally {
                _busyMessage.value = null
            }
        }
    }

    private fun decodeAndEncodeCoverJpeg(imageUri: Uri, maxDimPx: Int = 600): ByteArray? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val src = ImageDecoder.createSource(app.contentResolver, imageUri)
            val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                val w = info.size.width
                val h = info.size.height
                if (w > maxDimPx || h > maxDimPx) {
                    val scale = maxDimPx.toFloat() / maxOf(w, h).toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
            return@runCatching try {
                ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, out); out.toByteArray() }
            } finally {
                bmp.recycle()
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sample > maxDimPx * 2) sample *= 2
        val raw = app.contentResolver.openInputStream(imageUri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return@runCatching null
        val orient = app.contentResolver.openInputStream(imageUri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val angle = when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val curMax = maxOf(raw.width, raw.height)
        val scale = if (curMax > maxDimPx) maxDimPx.toFloat() / curMax.toFloat() else 1f
        val finalBmp = if (angle != 0f || scale < 1f) {
            val m = Matrix().apply {
                if (angle != 0f) postRotate(angle)
                if (scale < 1f) postScale(scale, scale)
            }
            val transformed = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            if (transformed !== raw) raw.recycle()
            transformed
        } else raw
        try {
            ByteArrayOutputStream().use { out -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 88, out); out.toByteArray() }
        } finally {
            finalBmp.recycle()
        }
    }.getOrNull()

    val needsEncryptedBackupPassphrase: StateFlow<Boolean>
        get() = _needsEncryptedPassphrase.asStateFlow()

    private val _needsEncryptedPassphrase = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            backupExport.pendingEncryptedRestore.collect { pending ->
                _needsEncryptedPassphrase.value = pending != null
            }
        }
    }

    fun restoreBackupJson(rawJson: String, mergeOnly: Boolean = false) =
        backupExport.restoreBackupJson(rawJson, mergeOnly)

    fun unlockEncryptedBackup(passphrase: String) =
        backupExport.unlockEncryptedRestore(passphrase)

    fun dismissEncryptedBackupPrompt() =
        backupExport.dismissEncryptedRestorePrompt()

    fun uploadBackupToWebDav(passphrase: String? = null) = backupExport.uploadBackupToWebDav(passphrase)

    fun restoreBackupFromWebDav(mergeOnly: Boolean = false) =
        backupExport.restoreBackupFromWebDav(mergeOnly)

    fun batchEditTrackMetadata(trackIds: Collection<String>, artist: String?, album: String?, coverUrl: String?) =
        libraryTools.batchEditTags(trackIds, artist, album, coverUrl)

    fun searchLyricsAlternatives(trackId: String?) = libraryTools.searchLyricsAlternatives(trackId)

    fun applyLyricsAlternative(trackId: String?, option: com.savewave.app.media.LyricsSearchOption) =
        libraryTools.applyLyricsAlternative(trackId, option)

    fun autoTagUnknownTracksWithShazam(playlistId: String?) =
        libraryTools.autoTagUnknownTracksWithShazam(playlistId)

    fun findAndMergeAudioDuplicates(playlistId: String?) =
        libraryTools.findAndMergeAudioDuplicates(playlistId)

    fun confirmMergeAudioDuplicates(removeIds: Collection<String>) =
        libraryTools.confirmMergeAudioDuplicates(removeIds)

    fun dismissAudioDuplicates() = libraryTools.dismissAudioDuplicates()

    fun saveCustomLyrics(trackId: String?, rawText: String) {
        val isOpen = controller?.currentMediaItem?.mediaId == trackId && (_playerState.value.isPlaying || controller?.playbackState == Player.STATE_READY)
        libraryTools.saveCustomLyrics(trackId, rawText, isCurrentlyOpenInPlayer = isOpen)
    }

    fun refreshStorageBreakdown() = libraryTools.refreshStorageBreakdown()

    fun clearAppCaches() = libraryTools.clearAppCaches()

    fun pruneOrphanAudioFiles() = libraryTools.pruneOrphanAudioFiles()

    fun updateScrobbleSettings(
        listenBrainzEnabled: Boolean,
        lbToken: String?,
        lastFmEnabled: Boolean,
        lastFmUser: String,
        lfmKey: String?,
        lfmSecret: String?,
        lfmSession: String?
    ) = libraryTools.updateScrobbleSettings(listenBrainzEnabled, lbToken, lastFmEnabled, lastFmUser, lfmKey, lfmSecret, lfmSession)

    fun flushScrobblesNow() = libraryTools.flushScrobblesNow()

    fun updateAutoBackup(enabled: Boolean, intervalDays: Int, uploadToWebDav: Boolean) =
        libraryTools.updateAutoBackup(enabled, intervalDays, uploadToWebDav)

    fun updatePlaylistAutoSync(enabled: Boolean, autoDownloadWifiOnly: Boolean, intervalHours: Int = 24) {
        viewModelScope.launch(Dispatchers.IO) {
            store.updatePlaylistAutoSync(enabled, autoDownloadWifiOnly, intervalHours)
        }
        com.savewave.app.sync.PlaylistAutoSyncWorker.schedule(app, enabled, intervalHours, autoDownloadWifiOnly)
        _bannerMessage.value = if (enabled) {
            "Автосинхронизация плейлистов включена (раз в ${intervalHours}ч)"
        } else {
            "Автосинхронизация плейлистов отключена"
        }
    }

    fun runPlaylistAutoSyncNow() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим для проверки обновлений плейлистов"
            return
        }
        com.savewave.app.sync.PlaylistAutoSyncWorker.enqueueImmediateCheck(app)
        _bannerMessage.value = "Проверяем новые треки в плейлистах ЯМ / ВК / Spotify…"
    }

    fun runNetworkDiagnostics() = networkUpdate.runNetworkDiagnostics()

    fun clearDiagnosticsLogs() = networkUpdate.clearDiagnosticsLogs()

    fun buildDiagnosticsSummary(): String = networkUpdate.buildDiagnosticsSummary()

    fun buildGitHubIssueUrl(): String = networkUpdate.buildGitHubIssueUrl()

    fun exportDiagnosticsZip(onReady: (File) -> Unit) = networkUpdate.exportDiagnosticsZip(onReady)

    fun dismissUpdateBanner(version: String) = networkUpdate.dismissUpdateBanner(version)

    fun checkAppUpdate() = networkUpdate.checkAppUpdate()

    fun downloadAndInstallUpdate(onApkReady: (File) -> Unit) = networkUpdate.downloadAndInstallUpdate(onApkReady)

    fun cancelUpdateDownload() = networkUpdate.cancelUpdateDownload()

    fun saveYmOAuthToken(token: String) {
        store.saveYmToken(token)
        _bannerMessage.value = "Яндекс-аккаунт подключён для Станций и ЯМ"
        discoverStations()
    }

    fun discoverStations() = stationCast.discover()

    fun connectStation(station: DiscoveredStation) {
        if (lanCastState.value.status == LanCastConnStatus.CONNECTED) lanCast.disconnect()
        stationCast.connect(
            station = station,
            tracks = store.state.value.tracks,
            currentTrackId = _playerState.value.currentTrackId ?: store.state.value.playback.currentTrackId,
            selectedPlaylistId = _selectedPlaylistId.value,
            onPauseLocalPlayer = { controller?.pause() }
        )
    }

    fun discoverLanCast() = lanCast.discover()

    fun connectLanCast(device: LanCastDevice) {
        if (stationCastState.value.status == StationConnStatus.CONNECTED) stationCast.disconnect()
        val pid = _selectedPlaylistId.value
        val curTracks = store.state.value.tracks.filter { pid == null || it.playlistId == pid }
        val activeTid = _playerState.value.currentTrackId ?: store.state.value.playback.currentTrackId
        lanCast.connect(device, curTracks, activeTid) { controller?.pause() }
    }

    fun disconnectLanCast() = lanCast.disconnect()
    fun setLanCastVolume(volume01: Float) = lanCast.setVolume(volume01)

    fun resetStationPinAndConnect(station: DiscoveredStation) =
        stationCast.resetPinAndConnect(station) { controller?.pause() }

    fun disconnectStation() = stationCast.disconnect()

    fun setStationVolume(volume01: Double) = stationCast.setVolume(volume01)

    fun switchStationToBluetooth() = stationCast.switchToBluetooth()

    fun startLanDiscovery() = lanSync.ensureDiscoveryStarted()
    fun startLanSyncHost() = lanSync.startHosting()
    fun stopLanSyncHost() = lanSync.stopHosting()
    fun rotateLanSyncPin() = lanSync.rotatePin()
    fun syncFromLanPeer(host: String, port: Int, pin: String) = lanSync.syncFromPeer(host, port, pin)

    fun startWebRemote() {
        val st = webRemoteServer.start()
        _webRemoteStatus.value = st
        _bannerMessage.value = "Web Remote: ${st.url} (PIN ${st.pin})"
    }

    fun stopWebRemote() {
        webRemoteServer.stop()
        _webRemoteStatus.value = webRemoteServer.currentStatus()
    }

    fun testOpenSubsonic(serverUrl: String, username: String, password: String) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим"
            return
        }
        val cfg = OpenSubsonicConfig(serverUrl.trim(), username.trim())
        val effectivePass = password.ifBlank { store.getOpenSubsonicPassword() }
        store.updateOpenSubsonicConfig(cfg, password.takeIf { it.isNotBlank() })
        viewModelScope.launch {
            _busyMessage.value = "Проверяем OpenSubsonic / Navidrome…"
            val res = subsonicClient.ping(cfg, effectivePass)
            _busyMessage.value = null
            res.onSuccess { info -> _bannerMessage.value = "Подключено: $info" }
                .onFailure { err -> _bannerMessage.value = "OpenSubsonic: ${err.message}" }
        }
    }

    fun importOpenSubsonicPlaylists(serverUrl: String, username: String, password: String) {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим"
            return
        }
        val cfg = OpenSubsonicConfig(serverUrl.trim(), username.trim())
        val effectivePass = password.ifBlank { store.getOpenSubsonicPassword() }
        store.updateOpenSubsonicConfig(cfg, password.takeIf { it.isNotBlank() })
        viewModelScope.launch {
            _busyMessage.value = "Загружаем плейлисты OpenSubsonic…"
            val res = subsonicClient.getPlaylists(cfg, effectivePass)
            res.onSuccess { playlists ->
                var importedPlaylists = 0
                var importedTracks = 0
                for (pl in playlists.take(25)) {
                    subsonicClient.getPlaylistTracks(cfg, effectivePass, pl.id).onSuccess { (entry, tracks) ->
                        if (tracks.isNotEmpty()) {
                            withContext(Dispatchers.IO) { store.upsertPlaylistAndTracks(entry, tracks) }
                            importedPlaylists++
                            importedTracks += tracks.size
                        }
                    }
                }
                _busyMessage.value = null
                _bannerMessage.value = "OpenSubsonic: импортировано $importedPlaylists плейлистов ($importedTracks треков)"
            }.onFailure { err ->
                _busyMessage.value = null
                _bannerMessage.value = "Ошибка OpenSubsonic: ${err.message}"
            }
        }
    }

    fun registerCloudAccount(serverUrl: String, username: String, password: String) {
        if (!app.isNetworkAllowed()) { _bannerMessage.value = "Отключите оффлайн-режим"; return }
        if (_cloudSyncBusy.value) return
        _cloudSyncBusy.value = true
        viewModelScope.launch {
            val chars = password.toCharArray()
            try {
                val res = cloudClient.registerRest(serverUrl, username, chars)
                res.onSuccess { reg ->
                    store.saveCloudSecrets(authToken = reg.authToken, vaultKeyB64 = reg.vaultKeyB64, recoveryKey = reg.recoveryKey)
                    store.updateCloudAccountConfig(reg.config)
                    com.savewave.app.sync.CloudSyncWorker.schedule(app, reg.config, true)
                    _cloudRecoveryKeyToDisplay.value = reg.recoveryKey
                    syncCloudNow()
                }.onFailure { _bannerMessage.value = "Регистрация: ${it.message}" }
            } finally {
                chars.fill('\u0000')
                _cloudSyncBusy.value = false
            }
        }
    }

    fun loginCloudAccount(serverUrl: String, username: String, password: String, recoveryKey: String = "") {
        if (!app.isNetworkAllowed()) { _bannerMessage.value = "Отключите оффлайн-режим"; return }
        if (_cloudSyncBusy.value) return
        _cloudSyncBusy.value = true
        viewModelScope.launch {
            val chars = password.toCharArray()
            try {
                val res = cloudClient.loginRest(serverUrl, username, chars, recoveryKey.takeIf { it.isNotBlank() })
                res.onSuccess { login ->
                    store.saveCloudSecrets(authToken = login.authToken, vaultKeyB64 = login.vaultKeyB64)
                    store.updateCloudAccountConfig(login.config)
                    com.savewave.app.sync.CloudSyncWorker.schedule(app, login.config, true)
                    syncCloudNow()
                }.onFailure { _bannerMessage.value = "Вход: ${it.message}" }
            } finally {
                chars.fill('\u0000')
                _cloudSyncBusy.value = false
            }
        }
    }

    fun setupWebDavE2eeSync(
        webDavUrl: String,
        username: String,
        webDavPassword: String,
        remoteFolder: String,
        vaultPassphrase: String,
        recoveryKey: String = ""
    ) {
        if (!app.isNetworkAllowed()) { _bannerMessage.value = "Отключите оффлайн-режим"; return }
        if (_cloudSyncBusy.value) return
        _cloudSyncBusy.value = true
        val effPass = webDavPassword.ifBlank { store.getWebDavPassword() }
        val chars = vaultPassphrase.toCharArray()
        viewModelScope.launch {
            try {
                store.updateWebDavConfig(WebDavConfig(webDavUrl.trim(), username.trim(), remoteFolder.trim().ifBlank { "TuneArkVault" }), effPass.takeIf { it.isNotBlank() })
                val res = cloudClient.setupWebDavE2ee(webDavUrl, username, effPass, remoteFolder, chars, recoveryKey.takeIf { it.isNotBlank() })
                res.onSuccess { reg ->
                    store.saveCloudSecrets(vaultKeyB64 = reg.vaultKeyB64, recoveryKey = reg.recoveryKey.takeIf { it.isNotBlank() })
                    store.updateCloudAccountConfig(reg.config)
                    com.savewave.app.sync.CloudSyncWorker.schedule(app, reg.config, true)
                    if (reg.recoveryKey.isNotBlank()) _cloudRecoveryKeyToDisplay.value = reg.recoveryKey
                    syncCloudNow()
                }.onFailure { _bannerMessage.value = "WebDAV E2EE: ${it.message}" }
            } finally {
                chars.fill('\u0000')
                _cloudSyncBusy.value = false
            }
        }
    }

    fun syncCloudNow() {
        if (!app.isNetworkAllowed()) { _bannerMessage.value = "Отключите оффлайн-режим"; return }
        viewModelScope.launch {
            _cloudSyncBusy.value = true
            try {
                app.cloudSyncMutex.withLock {
                    val cfg = store.state.value.cloudAccount
                    val audioFiles = withContext(Dispatchers.IO) { store.audioDir.listFiles()?.filter { it.isFile }.orEmpty() }
                    val res = cloudClient.syncNow(
                        localState = store.state.value,
                        config = cfg,
                        authToken = store.getCloudAuthToken(),
                        vaultKeyB64 = store.getCloudVaultKeyB64(),
                        webDavPassword = store.getWebDavPassword(),
                        matchLocalFile = { b ->
                            audioFiles.firstOrNull { it.nameWithoutExtension.contains(b.id) }?.let { f ->
                                LocalAudioFileMatch(f.absolutePath, f.extension.lowercase())
                            }
                        }
                    )
                    res.onSuccess { out ->
                        withContext(Dispatchers.IO) { store.applyCloudSyncedState(out.mergedState, out.updatedConfig) }
                        _bannerMessage.value = "Облако E2EE (rev ${out.revision}): +${out.syncResult.added} новых, ${out.syncResult.kept} обновл."
                    }.onFailure { err ->
                        _bannerMessage.value = "Облачная синхронизация: ${err.message}"
                    }
                }
            } finally {
                _cloudSyncBusy.value = false
            }
        }
    }

    fun updateCloudAutoSyncWifi(wifiOnly: Boolean) {
        val next = store.state.value.cloudAccount.copy(autoSyncOnWifi = wifiOnly)
        store.updateCloudAccountConfig(next)
        com.savewave.app.sync.CloudSyncWorker.schedule(app, next, store.getCloudVaultKeyB64().isNotBlank())
    }

    fun dismissRecoveryKeyDialog() {
        _cloudRecoveryKeyToDisplay.value = null
    }

    fun logoutCloudAccount() {
        store.saveCloudSecrets(clearAll = true)
        val cleared = CloudAccountConfig()
        store.updateCloudAccountConfig(cleared)
        com.savewave.app.sync.CloudSyncWorker.schedule(app, cleared, false)
        _bannerMessage.value = "Облачный аккаунт отключён от этого устройства"
    }

    override fun onCleared() {
        val pendingUndo = _pendingUndoTracks.value
        if (pendingUndo.isNotEmpty()) {
            store.cleanupOrphanAudioPathsAsync(pendingUndo.mapNotNull { it.localPath })
        }
        webRemoteServer.stop()
        lanCast.close()
        lanSync.close()
        shazamYoutube.close()
        dailyMixLib.close()
        importSearch.close()
        customBgJob?.cancel()
        activeTransferJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }
}
