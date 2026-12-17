package com.savewave.app.ui

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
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
import com.savewave.app.export.ExportManager
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.healer.DownloadedYoutubeMedia
import com.savewave.app.healer.HealResolution
import com.savewave.app.healer.HealWorker
import com.savewave.app.healer.YoutubeFormatOption
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.healer.YoutubeMediaOptions
import com.savewave.app.importer.LinkResolver
import com.savewave.app.importer.LocalAudioImporter
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.importer.ResolvedLink
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.ArtworkAndLyricsRepository
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.media.LyricLine
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.*
import com.savewave.app.network.AppUpdater
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.NetworkDiagnostics
import com.savewave.app.network.NetworkDiagnosticsReport
import com.savewave.app.network.ReleaseUpdateInfo
import com.savewave.app.player.SaveWaveMediaService
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.StationCastUiState
import com.savewave.app.station.StationConnStatus
import java.io.File
import com.savewave.app.recognize.ShazamMatchResult
import com.savewave.app.recognize.ShazamRecognizer
import com.savewave.app.vpn.BuiltInVpnManager
import com.savewave.app.vpn.VpnRuntimeState
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

data class QueueTrackUi(
    val index: Int,
    val trackId: String,
    val title: String,
    val artist: String,
    val coverUrl: String?
)

data class LyricsUiState(
    val trackId: String? = null,
    val isLoading: Boolean = false,
    val syncedLines: List<LyricLine> = emptyList(),
    val plainText: String? = null,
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

    val dbState: StateFlow<AppDatabaseState> = store.state
    val vpnState: StateFlow<VpnRuntimeState> = app.vpnManager.state
    val batchStatus: StateFlow<HealWorker.BatchDownloadStatus?> = HealWorker.batchStatus
    val eqState: StateFlow<SaveWaveMediaService.EqUiState> = SaveWaveMediaService.eqState
    val stopAfterCurrent: StateFlow<Boolean> = SaveWaveMediaService.stopAfterCurrent
    val stationCastState: StateFlow<StationCastUiState> = app.stationCastManager.state
    val diagnosticsLogs: StateFlow<List<String>> = DiagnosticsLog.logs

    private val _diagnosticsReport = MutableStateFlow<NetworkDiagnosticsReport?>(null)
    val diagnosticsReport: StateFlow<NetworkDiagnosticsReport?> = _diagnosticsReport.asStateFlow()

    private val _updateInfo = MutableStateFlow<ReleaseUpdateInfo?>(null)
    val updateInfo: StateFlow<ReleaseUpdateInfo?> = _updateInfo.asStateFlow()

    private val _activeTransfer = MutableStateFlow<ActiveTransferUi?>(null)
    val activeTransfer: StateFlow<ActiveTransferUi?> = _activeTransfer.asStateFlow()

    private val _shazamState = MutableStateFlow(ShazamUiState())
    val shazamState: StateFlow<ShazamUiState> = _shazamState.asStateFlow()

    private val _youtubeOptions = MutableStateFlow<YoutubeMediaOptions?>(null)
    val youtubeOptions: StateFlow<YoutubeMediaOptions?> = _youtubeOptions.asStateFlow()

    private val _lastSavedVideo = MutableStateFlow<Pair<Uri, String>?>(null)
    val lastSavedVideo: StateFlow<Pair<Uri, String>?> = _lastSavedVideo.asStateFlow()

    private var activeTransferJob: Job? = null
    private var shazamJob: Job? = null

    private val _crossSearchResults = MutableStateFlow<List<CrossSearchResult>>(emptyList())
    val crossSearchResults: StateFlow<List<CrossSearchResult>> = _crossSearchResults.asStateFlow()

    private val _isSearchingCross = MutableStateFlow(false)
    val isSearchingCross: StateFlow<Boolean> = _isSearchingCross.asStateFlow()

    private val _sharedUrl = MutableStateFlow<String?>(null)
    val sharedUrl: StateFlow<String?> = _sharedUrl.asStateFlow()

    private val _selectedPlaylistId = MutableStateFlow<String?>(null)
    val selectedPlaylistId: StateFlow<String?> = _selectedPlaylistId.asStateFlow()

    private val _libraryGrouping = MutableStateFlow(LibraryGrouping.PLAYLISTS)
    val libraryGrouping: StateFlow<LibraryGrouping> = _libraryGrouping.asStateFlow()

    private val _selectedFolder = MutableStateFlow<String?>(null)
    val selectedFolder: StateFlow<String?> = _selectedFolder.asStateFlow()

    private val _selectedArtist = MutableStateFlow<String?>(null)
    val selectedArtist: StateFlow<String?> = _selectedArtist.asStateFlow()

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

    private val _lyricsState = MutableStateFlow(LyricsUiState())
    val lyricsState: StateFlow<LyricsUiState> = _lyricsState.asStateFlow()

    private val _showCarMode = MutableStateFlow(false)
    val showCarMode: StateFlow<Boolean> = _showCarMode.asStateFlow()

    private val _isGeneratingMix = MutableStateFlow(false)
    val isGeneratingMix: StateFlow<Boolean> = _isGeneratingMix.asStateFlow()

    private val _dismissedUpdateVersion = MutableStateFlow<String?>(null)
    val dismissedUpdateVersion: StateFlow<String?> = _dismissedUpdateVersion.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var lastLoadedTrackId: String? = null
    private var lastTelemetryPlayedId: String? = null
    private var lastTelemetryCompletedId: String? = null
    private var mediaLoadJob: Job? = null
    private var mixJob: Job? = null
    private var queueDirty = true

    init {
        _selectedPlaylistId.value = store.state.value.playlists.firstOrNull()?.id
        connectPlayer()
        startProgressTicker()
        reconcileDownloads()
        ensureDailyMix(force = false)
        checkAppUpdateSilently()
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
                    coverUrl = m.extras?.getString("coverUrl")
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
                }
            }
            if (durMs > 20_000L && posMs >= (durMs * 0.75).toLong() && tid != lastTelemetryCompletedId && curArtist.isNotBlank()) {
                lastTelemetryCompletedId = tid
                viewModelScope.launch(Dispatchers.IO) {
                    store.recordFeedbackEvent(tid, curArtist, curTitle, TrackFeedbackEventType.COMPLETE)
                }
            }
        }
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
            currentIndex = mc.currentMediaItemIndex,
            queue = queue,
            sleepRemainingSec = remSec
        )
        if (tid != lastLoadedTrackId) {
            loadArtworkAndLyricsForTrack(tid, coverUrl)
        }
    }

    private fun loadArtworkAndLyricsForTrack(trackId: String?, explicitCoverUrl: String?) {
        lastLoadedTrackId = trackId
        mediaLoadJob?.cancel()
        if (trackId == null) {
            _coverBitmap.value = null
            _lyricsState.value = LyricsUiState()
            return
        }
        val track = store.state.value.tracks.firstOrNull { it.id == trackId }
        mediaLoadJob = viewModelScope.launch {
            _coverBitmap.value = null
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
            if (lastLoadedTrackId == trackId) {
                _coverBitmap.value = bmp
            }
            val lyrics = if (track != null) app.artworkLyricsRepo.getOrFetchLyrics(track) else null
            if (lastLoadedTrackId == trackId) {
                val synced = lyrics?.syncedLyrics?.let { ArtworkAndLyricsRepository.parseLrc(it) }.orEmpty()
                _lyricsState.value = LyricsUiState(
                    trackId = trackId,
                    isLoading = false,
                    syncedLines = synced,
                    plainText = lyrics?.plainLyrics,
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

    fun importAnyLink(rawUrl: String, ymToken: String = "") {
        viewModelScope.launch {
            if (ymToken.isNotBlank()) store.saveYmToken(ymToken)
            _busyMessage.value = "Определяем площадку и загружаем треки…"
            val unwrapped = multiImporter.unwrapShortLinkIfNeeded(rawUrl)
            val resolvedRes = LinkResolver.resolve(unwrapped)
            if (resolvedRes.isFailure) {
                _busyMessage.value = null
                _bannerMessage.value = resolvedRes.exceptionOrNull()?.message ?: "Не удалось распознать ссылку"
                return@launch
            }
            val link = resolvedRes.getOrThrow()
            var res = runResolvedImport(link, ymToken)
            if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
            ) {
                _busyMessage.value = "Площадка недоступна — подключаем встроенный VPN…"
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    _busyMessage.value = "Повторяем импорт через VPN…"
                    res = runResolvedImport(link, ymToken)
                }
            }
            _busyMessage.value = null
            res.onSuccess { (playlist, tracks) ->
                val alreadyExists = store.state.value.playlists.any { it.id == playlist.id }
                if (alreadyExists) {
                    val syncRes = store.syncPlaylistIncremental(playlist, tracks)
                    _selectedPlaylistId.value = playlist.id
                    _bannerMessage.value = "Обновлён «${playlist.name}»: новых +${syncRes.added}, сохранено ${syncRes.kept}"
                } else {
                    store.upsertPlaylistAndTracks(playlist, tracks)
                    _selectedPlaylistId.value = playlist.id
                    val blocked = tracks.count { !it.originalAvailable }
                    val spotifyNote = if (link is ResolvedLink.Spotify && tracks.size >= 100) {
                        " (Spotify embed отдаёт первые ~100 треков)"
                    } else ""
                    val blockedNote = if (blocked > 0) ", из них заблокировано на источнике: $blocked" else ""
                    _bannerMessage.value = "Импортировано ${tracks.size} треков («${playlist.name}»)$blockedNote$spotifyNote"
                }
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка импорта: ${err.message}"
            }
        }
    }

    private suspend fun runResolvedImport(link: ResolvedLink, ymToken: String) = when (link) {
        is ResolvedLink.VkPlaylist -> vkImporter.importPublicUrl(link.canonicalUrl)
        is ResolvedLink.YandexMusic -> ymImporter.importFromUrlOrLikes(link.canonicalUrl, ymToken.ifBlank { store.getYmToken() })
        is ResolvedLink.Spotify -> multiImporter.importSpotify(link)
        is ResolvedLink.Deezer -> multiImporter.importDeezer(link)
        is ResolvedLink.YouTubePlaylist -> multiImporter.importNewPipePlaylist(link.canonicalUrl, SourcePlatform.YOUTUBE)
        is ResolvedLink.YouTubeTrack -> multiImporter.importNewPipeSingleTrack(link.canonicalUrl, SourcePlatform.YOUTUBE)
        is ResolvedLink.SoundCloudSet -> multiImporter.importNewPipePlaylist(link.canonicalUrl, SourcePlatform.SOUNDCLOUD)
        is ResolvedLink.SoundCloudTrack -> multiImporter.importNewPipeSingleTrack(link.canonicalUrl, SourcePlatform.SOUNDCLOUD)
        is ResolvedLink.AppleMusic -> multiImporter.importAppleMusic(link)
        is ResolvedLink.Bandcamp -> multiImporter.importBandcamp(link)
    }

    fun importYandexPlaylist(urlOrLikes: String, token: String) {
        viewModelScope.launch {
            if (token.isNotBlank()) store.saveYmToken(token)
            _busyMessage.value = "Загружаем плейлист Яндекс Музыки…"
            val res = ymImporter.importFromUrlOrLikes(urlOrLikes, token.ifBlank { store.getYmToken() })
            _busyMessage.value = null
            res.onSuccess { (playlist, tracks) ->
                store.upsertPlaylistAndTracks(playlist, tracks)
                _selectedPlaylistId.value = playlist.id
                val blocked = tracks.count { !it.originalAvailable }
                _bannerMessage.value = "Импортировано ${tracks.size} треков («${playlist.name}»), из них заблокировано/удалено: $blocked"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка ЯМ: ${err.message}"
            }
        }
    }

    fun importVkPublicPlaylist(url: String) {
        viewModelScope.launch {
            _busyMessage.value = "Читаем публичный плейлист ВК…"
            val res = vkImporter.importPublicUrl(url)
            _busyMessage.value = null
            res.onSuccess { (playlist, tracks) ->
                store.upsertPlaylistAndTracks(playlist, tracks)
                _selectedPlaylistId.value = playlist.id
                val blocked = tracks.count { !it.originalAvailable }
                _bannerMessage.value = "ВК: загружено ${tracks.size} треков («${playlist.name}»), недоступных: $blocked"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка ВК: ${err.message}"
            }
        }
    }

    fun importVkFromWebViewJson(rawJson: String, cookieHeader: String = "") {
        viewModelScope.launch {
            runCatching {
                val (entry, tracks) = withContext(Dispatchers.IO) {
                    runCatching {
                        val root = org.json.JSONObject(rawJson)
                        val tok = root.optString("vkAccessToken", "")
                        val cid = root.optString("vkClientId", "")
                        val ck = cookieHeader.ifBlank {
                            runCatching { CookieManager.getInstance().getCookie("https://m.vk.ru").orEmpty() }.getOrDefault("")
                        }
                        store.saveVkWebAuth(tok, cid, ck)
                    }
                    val playlistId = "vk_" + UUID.randomUUID().toString().take(8)
                    val (name, parsedTracks) = PlaylistParsers.parseVkScrapedJson(playlistId, rawJson)
                    require(parsedTracks.isNotEmpty()) { "На открытой странице не найдены аудиозаписи. Прокрутите список треков и попробуйте снова." }
                    val playlistEntry = PlaylistEntry(id = playlistId, name = name, sourcePlatform = SourcePlatform.VK, sourceUrl = "webview")
                    store.upsertPlaylistAndTracks(playlistEntry, parsedTracks)
                    playlistEntry to parsedTracks
                }
                _selectedPlaylistId.value = entry.id
                val blocked = tracks.count { !it.originalAvailable }
                _bannerMessage.value = "ВК («${entry.name}»): загружено ${tracks.size} треков, недоступно на ВК: $blocked"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка разбора ВК: ${err.message}"
            }
        }
    }

    fun importYmFromWebViewJson(rawJson: String, cookieHeader: String = "") {
        viewModelScope.launch {
            _busyMessage.value = "Загружаем треки Яндекс Музыки…"
            try {
                val (entry, allTracks) = withContext(Dispatchers.IO) {
                    if (cookieHeader.isNotBlank()) store.saveYmCookieHeader(cookieHeader)
                    val playlistId = "ym_" + UUID.randomUUID().toString().take(8)
                    val (name, parsedTracks) = PlaylistParsers.parseYmWebViewJson(playlistId, rawJson)
                    val pendingIds = runCatching {
                        val arr = org.json.JSONObject(rawJson).optJSONArray("pendingTrackIds")
                        if (arr == null) emptyList()
                        else (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }
                    }.getOrDefault(emptyList())
                    val existingYmIds = parsedTracks.mapNotNull { it.ymTrackId }.toSet()
                    val missingIds = pendingIds.filterNot { it in existingYmIds }
                    val hydrated = if (missingIds.isNotEmpty()) {
                        ymImporter.hydrateTrackIds(playlistId, missingIds, name)
                    } else {
                        emptyList()
                    }
                    val merged = (parsedTracks + hydrated).distinctBy { it.ymTrackId ?: it.id }
                    require(merged.isNotEmpty()) { "Треки Яндекс Музыки не найдены. Откройте «Мне нравится» или плейлист." }
                    val playlistEntry = PlaylistEntry(
                        id = playlistId,
                        name = name,
                        sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                        sourceUrl = "webview"
                    )
                    store.upsertPlaylistAndTracks(playlistEntry, merged)
                    playlistEntry to merged
                }
                _selectedPlaylistId.value = entry.id
                _bannerMessage.value = "ЯМ («${entry.name}»): загружено ${allTracks.size} треков"
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _bannerMessage.value = "Ошибка разбора ЯМ: ${err.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun searchAcrossPlatforms(query: String) {
        val clean = query.trim()
        if (clean.isBlank()) return
        if (YoutubeMediaDownloader.isYoutubeVideoUrl(clean)) {
            inspectYoutubeLink(clean)
            return
        }
        viewModelScope.launch {
            _isSearchingCross.value = true
            val vkToken = store.getVkWebToken()
            val vkClientId = store.getVkClientId()
            val vkCookie = store.getVkCookieHeader().ifBlank {
                runCatching { CookieManager.getInstance().getCookie("https://m.vk.ru").orEmpty() }.getOrDefault("")
            }
            val ymHasAuth = store.getYmToken().isNotBlank() || store.getYmCookieHeader().isNotBlank()
            val (vkRes, initialOtherRes) = coroutineScope {
                val vkDeferred = async {
                    if (vkToken.isNotBlank() || vkCookie.isNotBlank()) {
                        vkImporter.searchVkAudio(clean, vkToken, vkClientId, vkCookie)
                    } else {
                        emptyList()
                    }
                }
                val otherDeferred = async { searchHealer.searchAcrossServices(clean, ymHasAuth) }
                vkDeferred.await() to otherDeferred.await()
            }
            var otherRes = initialOtherRes
            if (otherRes.isEmpty() && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO && !app.vpnManager.isRunning()) {
                _busyMessage.value = "Подключаем встроенный VPN для поиска…"
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    otherRes = searchHealer.searchAcrossServices(clean, ymHasAuth)
                }
                _busyMessage.value = null
            }
            val combined = (vkRes + otherRes).distinctBy { "${it.source}|${it.url}|${it.directStreamUrl.orEmpty()}" }
            _crossSearchResults.value = combined
            _isSearchingCross.value = false
            if (combined.isEmpty()) {
                _bannerMessage.value = "Ничего не найдено по запросу «$clean»"
            }
        }
    }

    fun cancelActiveTransfer() {
        activeTransferJob?.cancel()
        activeTransferJob = null
        _activeTransfer.value = null
        _busyMessage.value = null
    }

    fun downloadOrPlayCrossResult(item: CrossSearchResult, playImmediately: Boolean) {
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            val playlistId = "search_tuneark"
            val srcPlatform = when (item.source) {
                "ВК" -> SourcePlatform.VK
                "SoundCloud" -> SourcePlatform.SOUNDCLOUD
                "YouTube" -> SourcePlatform.YOUTUBE
                "Deezer" -> SourcePlatform.DEEZER
                "Яндекс" -> SourcePlatform.YANDEX_MUSIC
                else -> SourcePlatform.MANUAL
            }
            val directCandUrl = item.url.takeIf { item.source == "SoundCloud" || item.source == "YouTube" }
            val trackId = PlaylistParsers.stableTrackId(playlistId, item.artist, item.title, item.url.hashCode())
            val incoming = TrackItem(
                id = trackId,
                playlistId = playlistId,
                artist = item.artist,
                title = item.title,
                albumName = item.albumName,
                ymTrackId = item.ymTrackId,
                durationSec = item.durationSec,
                sourcePlatform = srcPlatform,
                originalAvailable = true,
                directStreamUrl = item.directStreamUrl,
                coverUrl = item.coverUrl,
                status = TrackStatus.AVAILABLE_ORIGINAL,
                healedSource = item.source.takeIf { directCandUrl != null || item.directStreamUrl != null },
                healedUrl = directCandUrl,
                matchConfidence = if (directCandUrl != null || item.directStreamUrl != null) 1.0 else 0.0
            )
            val saved = withContext(Dispatchers.IO) {
                store.upsertSingleTrack(
                    PlaylistEntry(playlistId, "Найденное (TuneArk)", SourcePlatform.MANUAL, "search"),
                    incoming
                )
            }
            if (saved.isPlayableOffline && playImmediately) {
                playTracks(listOf(saved), saved.id)
                return@launch
            }
            if (!playImmediately) {
                withContext(Dispatchers.IO) { store.setHealQueue(listOf(saved.id)) }
                HealWorker.enqueueQueue(app, playlistId)
                _bannerMessage.value = "Трек «${saved.title}» поставлен в загрузку"
                return@launch
            }
            withContext(Dispatchers.IO) {
                store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.HEALING, lastError = null) }
            }
            _activeTransfer.value = ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Получаем поток (${item.source})…")
            try {
                val qualityMode = store.state.value.qualityMode
                var attempt = attemptCrossDownload(saved, item, qualityMode)
                if (attempt.filePair == null && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO && !app.vpnManager.isRunning()) {
                    _activeTransfer.value = ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Подключаем встроенный VPN…")
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        _activeTransfer.value = ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Повторяем загрузку через VPN…")
                        attempt = attemptCrossDownload(saved, item, qualityMode)
                    }
                }
                val readyPair = attempt.filePair
                if (readyPair != null) {
                    val (file, ext) = readyPair
                    _activeTransfer.value = ActiveTransferUi(saved.id, "${saved.artist} — ${saved.title}", "Записываем теги и обложку…")
                    withContext(Dispatchers.IO) {
                        AudioTagWriter.writeTagsAndArtIfSupported(app, file, ext, saved, "TuneArk", app.artworkLyricsRepo)
                    }
                    val finalTrack = saved.copy(
                        status = TrackStatus.READY_OFFLINE,
                        healedSource = attempt.usedSource,
                        healedUrl = attempt.usedUrl.ifBlank { null },
                        localPath = file.absolutePath,
                        localExt = ext,
                        lastError = null
                    )
                    withContext(Dispatchers.IO) {
                        store.updateTrackIfPresent(saved.id) { finalTrack }
                        store.flushNow(withBackup = false)
                    }
                    playTracks(listOf(finalTrack), finalTrack.id)
                } else {
                    withContext(Dispatchers.IO) {
                        store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.UNRESOLVED, lastError = attempt.lastErr) }
                    }
                    _bannerMessage.value = "Не удалось воспроизвести: ${attempt.lastErr}"
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                withContext(Dispatchers.IO) {
                    store.updateTrackIfPresent(saved.id) { it.copy(status = TrackStatus.AVAILABLE_ORIGINAL) }
                }
                throw ce
            } finally {
                _activeTransfer.value = null
            }
        }
    }

    fun startShazamRecognition(onRecognizedQuery: (String) -> Unit) {
        shazamJob?.cancel()
        shazamJob = viewModelScope.launch {
            try {
                _shazamState.value = ShazamUiState(stage = ShazamUiStage.LISTENING, micProgress = 0f)
                val sig = shazamRecognizer.captureSignatureFromMic(app, durationSec = 8) { p ->
                    _shazamState.value = ShazamUiState(stage = ShazamUiStage.LISTENING, micProgress = p)
                }
                _shazamState.value = ShazamUiState(stage = ShazamUiStage.RECOGNIZING, micProgress = 1f)
                var res = shazamRecognizer.recognizeSignature(sig)
                if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                    !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
                ) {
                    _busyMessage.value = "Подключаем встроенный VPN для распознавания…"
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        res = shazamRecognizer.recognizeSignature(sig)
                    }
                    _busyMessage.value = null
                }
                res.onSuccess { match ->
                    if (match != null) {
                        _shazamState.value = ShazamUiState(stage = ShazamUiStage.MATCHED, match = match)
                        val q = "${match.artist} - ${match.title}"
                        onRecognizedQuery(q)
                        searchAcrossPlatforms(q)
                    } else {
                        _shazamState.value = ShazamUiState()
                        _bannerMessage.value = "Трек не распознан — поднесите телефон ближе к звуку"
                    }
                }.onFailure { err ->
                    _shazamState.value = ShazamUiState()
                    _bannerMessage.value = "Ошибка распознавания: ${err.message}"
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                _shazamState.value = ShazamUiState()
                throw ce
            } catch (t: Throwable) {
                _shazamState.value = ShazamUiState()
                _bannerMessage.value = t.message ?: "Ошибка записи микрофона"
            }
        }
    }

    fun cancelShazamRecognition() {
        shazamJob?.cancel()
        shazamJob = null
        _shazamState.value = ShazamUiState()
    }

    fun clearShazamMatch() {
        _shazamState.value = ShazamUiState()
    }

    fun inspectYoutubeLink(rawUrl: String) {
        viewModelScope.launch {
            _busyMessage.value = "Читаем доступные форматы YouTube…"
            var res = ytDownloader.inspectYoutubeUrl(rawUrl)
            if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
            ) {
                _busyMessage.value = "Подключаем встроенный VPN для YouTube…"
                if (app.vpnManager.ensureConnectedForAutoFallback()) {
                    res = ytDownloader.inspectYoutubeUrl(rawUrl)
                }
            }
            _busyMessage.value = null
            res.onSuccess { opts ->
                _youtubeOptions.value = opts
            }.onFailure { err ->
                _bannerMessage.value = "YouTube: ${err.message ?: "не удалось получить форматы"}"
            }
        }
    }

    fun dismissYoutubeOptions() {
        _youtubeOptions.value = null
    }

    fun clearLastSavedVideo() {
        _lastSavedVideo.value = null
    }

    fun downloadYoutubeOption(media: YoutubeMediaOptions, option: YoutubeFormatOption) {
        _youtubeOptions.value = null
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            val playlistId = "search_tuneark"
            val trackId = PlaylistParsers.stableTrackId(playlistId, media.author, media.title, media.pageUrl.hashCode())
            val transferKey = if (option.isVideo) "yt_vid_${media.pageUrl.hashCode()}" else trackId
            _activeTransfer.value = ActiveTransferUi(transferKey, media.title, "Подготовка (${option.title})…")
            try {
                var res = ytDownloader.downloadOption(app, media, option, store.audioDir, trackId) { stage, r, tot ->
                    _activeTransfer.value = ActiveTransferUi(transferKey, media.title, stage, r, tot)
                }
                if (res.isFailure && store.state.value.proxy.mode == ProxyMode.BUILTIN_AUTO &&
                    !app.vpnManager.isRunning() && BuiltInVpnManager.isNetworkOrBlockError(res.exceptionOrNull())
                ) {
                    _activeTransfer.value = ActiveTransferUi(transferKey, media.title, "Подключаем встроенный VPN…")
                    if (app.vpnManager.ensureConnectedForAutoFallback()) {
                        res = ytDownloader.downloadOption(app, media, option, store.audioDir, trackId) { stage, r, tot ->
                            _activeTransfer.value = ActiveTransferUi(transferKey, media.title, stage, r, tot)
                        }
                    }
                }
                res.onSuccess { downloaded ->
                    when (downloaded) {
                        is DownloadedYoutubeMedia.Audio -> {
                            val item = TrackItem(
                                id = trackId,
                                playlistId = playlistId,
                                artist = media.author,
                                title = media.title,
                                durationSec = media.durationSec,
                                sourcePlatform = SourcePlatform.YOUTUBE,
                                originalAvailable = true,
                                coverUrl = media.coverUrl,
                                status = TrackStatus.READY_OFFLINE,
                                healedSource = "YouTube (${option.containerExt.uppercase()})",
                                healedUrl = media.pageUrl,
                                matchConfidence = 1.0,
                                localPath = downloaded.file.absolutePath,
                                localExt = downloaded.ext
                            )
                            withContext(Dispatchers.IO) {
                                AudioTagWriter.writeTagsAndArtIfSupported(app, downloaded.file, downloaded.ext, item, "TuneArk", app.artworkLyricsRepo)
                                store.upsertSingleTrack(
                                    PlaylistEntry(playlistId, "Найденное (TuneArk)", SourcePlatform.MANUAL, "search"),
                                    item
                                )
                            }
                            playTracks(listOf(item), item.id)
                            _bannerMessage.value = "Аудио скачано (${option.title}) и добавлено в плеер"
                        }
                        is DownloadedYoutubeMedia.Video -> {
                            _lastSavedVideo.value = downloaded.contentUri to downloaded.displayName
                            _bannerMessage.value = "Видео сохранено в Фильмы/TuneArk: ${downloaded.displayName}"
                        }
                    }
                }.onFailure { err ->
                    _bannerMessage.value = "Ошибка YouTube: ${err.message ?: "сбой загрузки"}"
                }
            } finally {
                _activeTransfer.value = null
            }
        }
    }

    private data class CrossDownloadAttempt(
        val filePair: Pair<java.io.File, String>?,
        val usedUrl: String,
        val usedSource: String,
        val lastErr: String
    )

    private suspend fun attemptCrossDownload(
        saved: TrackItem,
        item: CrossSearchResult,
        qualityMode: AudioQualityMode
    ): CrossDownloadAttempt {
        var downloadedPair: Pair<java.io.File, String>? = null
        var usedUrl = saved.healedUrl ?: ""
        var usedSource = saved.healedSource ?: item.source
        var lastErr = "Не удалось получить аудио-поток"

        if (!saved.directStreamUrl.isNullOrBlank() && AudioHealer.isAllowedVkStreamUrl(saved.directStreamUrl)) {
            searchHealer.downloadDirectAudioFile(saved.directStreamUrl, store.audioDir, saved.id)
                .onSuccess {
                    downloadedPair = it
                    usedUrl = saved.directStreamUrl
                    usedSource = "VK"
                }
                .onFailure { lastErr = "ВК: ${it.message ?: "ошибка"}" }
        }
        if (downloadedPair == null && !saved.ymTrackId.isNullOrBlank()) {
            val ymToken = store.getYmToken()
            val ymCookie = store.getYmCookieHeader()
            if (ymToken.isNotBlank() || ymCookie.isNotBlank()) {
                val ymStream = ymImporter.resolveDirectStream(saved.ymTrackId, ymToken, ymCookie, qualityMode)
                if (ymStream != null) {
                    searchHealer.downloadGenericDirectAudio(ymStream.url, store.audioDir, saved.id, ymStream.ext)
                        .onSuccess {
                            downloadedPair = it
                            usedUrl = ymStream.url
                            usedSource = if (it.second == "flac") "YM FLAC" else "YM ${ymStream.bitrateKbps}k"
                        }
                        .onFailure { lastErr = it.message ?: lastErr }
                }
            }
        }
        if (downloadedPair == null && !saved.healedUrl.isNullOrBlank()) {
            searchHealer.downloadAudioToFile(saved.healedUrl, store.audioDir, saved.id, qualityMode)
                .onSuccess { downloadedPair = it }
                .onFailure { lastErr = "${item.source}: ${it.message ?: "ошибка"}" }
        }
        if (downloadedPair == null) {
            val candidates = when (val res = searchHealer.findReplacements(saved, preferSoundCloud = true)) {
                is HealResolution.AutoMatched -> listOf(res.candidate) + res.alternatives
                is HealResolution.NeedsConfirmation -> res.candidates
                is HealResolution.Unresolved -> emptyList()
            }.filter { it.url != saved.healedUrl }.distinctBy { it.url }.take(4)
            for (cand in candidates) {
                val resDl = searchHealer.downloadAudioToFile(cand.url, store.audioDir, saved.id, qualityMode)
                if (resDl.isSuccess) {
                    downloadedPair = resDl.getOrNull()
                    usedUrl = cand.url
                    usedSource = cand.source
                    break
                } else {
                    lastErr = "${cand.source}: ${resDl.exceptionOrNull()?.message ?: "ошибка"}"
                }
            }
        }
        return CrossDownloadAttempt(downloadedPair, usedUrl, usedSource, lastErr)
    }

    fun importM3uOrText(playlistName: String, rawText: String) {
        viewModelScope.launch {
            runCatching {
                val playlistId = "txt_" + UUID.randomUUID().toString().take(8)
                val tracks = PlaylistParsers.parseM3uOrText(playlistId, rawText, SourcePlatform.MANUAL)
                require(tracks.isNotEmpty()) { "Не найдено строк вида «Исполнитель - Название»." }
                val entry = PlaylistEntry(
                    id = playlistId,
                    name = playlistName.trim().ifBlank { "Мой список" },
                    sourcePlatform = SourcePlatform.MANUAL
                )
                store.upsertPlaylistAndTracks(entry, tracks)
                _selectedPlaylistId.value = playlistId
                _bannerMessage.value = "Добавлено ${tracks.size} треков в «${entry.name}»"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка импорта: ${err.message}"
            }
        }
    }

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

    fun downloadSelected(playlistId: String?) {
        val ids = _selectedTrackIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.setHealQueue(ids)
            }
            HealWorker.enqueueQueue(app, playlistId)
            _selectedTrackIds.value = emptySet()
            _bannerMessage.value = "Поставлено в загрузку: ${ids.size} треков"
        }
    }

    fun retryFailed(playlistId: String?) {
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
            HealWorker.enqueueQueue(app, playlistId)
            _bannerMessage.value = "Повтор загрузки: ${failedIds.size} треков"
        }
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
            val removedIds = withContext(Dispatchers.IO) {
                store.removeTracksByIds(trackIds)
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
            _bannerMessage.value = "Удалено треков: ${removedIds.size}"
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

    fun playTracks(tracks: List<TrackItem>, startTrackId: String? = null) {
        val playableTracks = tracks.filter { it.isPlayableOffline }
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
        val mc = controller ?: run {
            _bannerMessage.value = "Плеер ещё подключается, попробуйте через секунду"
            return
        }
        val mediaItems = playableTracks.mapNotNull { SaveWaveMediaService.toPlayableMediaItem(it) }
        if (mediaItems.isEmpty()) {
            _bannerMessage.value = "Сначала скачайте треки для оффлайна"
            return
        }
        mc.setMediaItems(mediaItems, startIndex, 0L)
        mc.prepare()
        mc.play()
        queueDirty = true
        syncPlayerUi()
    }

    fun togglePlayPause() {
        val stCast = stationCastState.value
        if (stCast.status == StationConnStatus.CONNECTED) {
            if (stCast.playerState.status == "playing") app.stationCastManager.sendPause()
            else app.stationCastManager.sendPlay()
            return
        }
        val mc = controller ?: return
        if (mc.isPlaying) {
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

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        controller?.let {
            it.setPlaybackSpeed(clamped)
            syncPlayerUi()
        }
    }

    fun setSleepTimer(minutes: Int) {
        val mc = controller ?: return
        val args = Bundle().apply { putInt(SaveWaveMediaService.EXTRA_SLEEP_MINUTES, minutes) }
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_SLEEP_TIMER, Bundle.EMPTY), args)
        syncPlayerUi()
    }

    fun updateEqualizer(enabled: Boolean, presetIndex: Int, bassStrength: Int, bandLevelsMb: List<Int>) {
        val mc = controller ?: run {
            _bannerMessage.value = "Запустите любой трек, чтобы включить эквалайзер"
            return
        }
        val args = Bundle().apply {
            putBoolean(SaveWaveMediaService.EXTRA_EQ_ENABLED, enabled)
            putInt(SaveWaveMediaService.EXTRA_EQ_PRESET, presetIndex)
            putInt(SaveWaveMediaService.EXTRA_EQ_BASS, bassStrength)
            putIntArray(SaveWaveMediaService.EXTRA_EQ_BANDS, bandLevelsMb.toIntArray())
        }
        mc.sendCustomCommand(SessionCommand(SaveWaveMediaService.ACTION_SET_EQ, Bundle.EMPTY), args)
    }

    fun updateQualityMode(mode: AudioQualityMode) = store.updateSettings(qualityMode = mode)

    fun updateExportTemplate(template: ExportFolderTemplate) = store.updateSettings(exportTemplate = template)

    fun updateAmoledTheme(amoled: Boolean) = store.updateSettings(amoledTheme = amoled)

    fun updateTheme(themeId: AppThemeId) = store.updateSettings(themeId = themeId)

    fun saveCustomTheme(config: CustomThemeConfig, activate: Boolean = true) =
        store.updateCustomTheme(config, activate)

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
        mixJob = viewModelScope.launch {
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
                    _bannerMessage.value = if (nextMix.items.isNotEmpty()) {
                        "Плейлист дня обновлён: ${nextMix.items.size} треков"
                    } else {
                        "Добавьте или скачайте несколько треков для персонального микса"
                    }
                }
            } finally {
                _isGeneratingMix.value = false
            }
        }
    }

    fun dislikeDailyMixItem(item: DailyMixItem) {
        viewModelScope.launch(Dispatchers.IO) { store.dislikeDailyMixItem(item) }
        _bannerMessage.value = "Убрано из рекомендаций: ${item.artist}"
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
            playTracks(ready)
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
            playTracks(listOf(libMatch), libMatch.id)
            return
        }
        findMixCachedFile(item.id)?.let { cached ->
            val ep = mixItemAsEphemeralTrack(item, cached)
            playTracks(listOf(ep), ep.id)
            return
        }
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим, чтобы загрузить рекомендацию"
            return
        }
        activeTransferJob?.cancel()
        activeTransferJob = viewModelScope.launch {
            _activeTransfer.value = ActiveTransferUi(item.id, "${item.artist} — ${item.title}", "Готовим трек из плейлиста дня…")
            try {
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
                val downloaded = resolveAndDownloadToDir(stub, item.sourceUrl, store.mixCacheDir, qualityMode)
                if (downloaded != null) {
                    val (file, ext) = downloaded
                    withContext(Dispatchers.IO) {
                        AudioTagWriter.writeTagsAndArtIfSupported(app, file, ext, stub, "TuneArk", app.artworkLyricsRepo)
                    }
                    val ep = mixItemAsEphemeralTrack(item, file)
                    playTracks(listOf(ep), ep.id)
                } else {
                    _bannerMessage.value = "Не удалось подобрать источник для «${item.title}»"
                }
            } finally {
                _activeTransfer.value = null
            }
        }
    }

    private suspend fun resolveAndDownloadToDir(
        track: TrackItem,
        hintUrl: String?,
        destDir: File,
        qualityMode: AudioQualityMode
    ): Pair<File, String>? {
        if (!track.ymTrackId.isNullOrBlank()) {
            val ymToken = store.getYmToken()
            val ymCookie = store.getYmCookieHeader()
            if (ymToken.isNotBlank() || ymCookie.isNotBlank()) {
                val s = ymImporter.resolveDirectStream(track.ymTrackId, ymToken, ymCookie, qualityMode)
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
        viewModelScope.launch {
            val currentlyLiked = isTrackLiked(item.artist, item.title)
            if (currentlyLiked) {
                withContext(Dispatchers.IO) { store.unlikeTrack(item.artist, item.title) }
                _bannerMessage.value = "Убрано из «Мне нравится»"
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
            if (outcome.needsDownload) {
                HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                _bannerMessage.value = "♥ Добавлено в «Мне нравится» (аудиотека) и поставлено в загрузку"
            } else {
                _bannerMessage.value = "♥ Добавлено в «Мне нравится» (доступно оффлайн)"
            }
        }
    }

    fun toggleLikeTrack(track: TrackItem) {
        viewModelScope.launch {
            if (isTrackLiked(track.artist, track.title)) {
                withContext(Dispatchers.IO) { store.unlikeTrack(track.artist, track.title) }
                _bannerMessage.value = "Убрано из «Мне нравится»"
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
                _bannerMessage.value = if (outcome.needsDownload) {
                    HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                    "♥ Добавлено в «Мне нравится» и поставлено в загрузку"
                } else {
                    "♥ Добавлено в «Мне нравится»"
                }
            }
        }
    }

    fun toggleLikeCurrentTrack() {
        val cur = _playerState.value
        if (cur.currentTrackId == null || cur.artist.isBlank()) return
        val fromStore = store.state.value.tracks.firstOrNull { it.id == cur.currentTrackId }
        if (fromStore != null) {
            toggleLikeTrack(fromStore)
            return
        }
        val mixItem = store.state.value.dailyMix.items.firstOrNull { it.id == cur.currentTrackId }
        if (mixItem != null) {
            toggleLikeDailyMixItem(mixItem)
            return
        }
        viewModelScope.launch {
            if (isTrackLiked(cur.artist, cur.title)) {
                withContext(Dispatchers.IO) { store.unlikeTrack(cur.artist, cur.title) }
                _bannerMessage.value = "Убрано из «Мне нравится»"
            } else {
                val cached = findMixCachedFile(cur.currentTrackId)
                val outcome = withContext(Dispatchers.IO) {
                    store.likeTrackToLibrary(
                        artist = cur.artist,
                        title = cur.title,
                        durationSec = cur.durationMs / 1000L,
                        coverUrl = cur.coverUrl,
                        cachedAudioFile = cached
                    )
                }
                if (outcome.needsDownload) HealWorker.enqueueSingleTrack(app, outcome.savedTrack.id)
                _bannerMessage.value = "♥ Добавлено в «Мне нравится» (аудиотека)"
            }
        }
    }

    fun updateProxyConfig(proxy: ProxyConfig) {
        store.updateProxyConfig(proxy)
        viewModelScope.launch {
            when (proxy.mode) {
                ProxyMode.BUILTIN_ALWAYS -> app.vpnManager.connect(proxy.selectedNodeIndex)
                ProxyMode.BUILTIN_AUTO -> Unit
                else -> app.vpnManager.stop()
            }
        }
    }

    fun connectBuiltInVpn() {
        viewModelScope.launch {
            val ok = app.vpnManager.connect()
            _bannerMessage.value = if (ok) {
                "Встроенный VPN подключён: ${app.vpnManager.state.value.activeNodeName}"
            } else {
                app.vpnManager.state.value.lastError ?: "Не удалось подключить встроенный VPN"
            }
        }
    }

    fun disconnectBuiltInVpn() {
        viewModelScope.launch {
            app.vpnManager.stop()
            _bannerMessage.value = "Встроенный VPN отключён"
        }
    }

    fun selectVpnNode(index: Int) {
        viewModelScope.launch {
            val always = store.state.value.proxy.mode == ProxyMode.BUILTIN_ALWAYS
            val ok = app.vpnManager.switchNode(index, reconnectIfActive = always)
            if (ok && app.vpnManager.isRunning()) {
                _bannerMessage.value = "Сервер: ${app.vpnManager.state.value.activeNodeName}"
            }
        }
    }

    fun refreshVpnSubscription() {
        viewModelScope.launch {
            _busyMessage.value = "Обновляем подписку VPN…"
            val res = app.vpnManager.refreshSubscription(app.httpClient)
            _busyMessage.value = null
            res.onSuccess { cnt ->
                _bannerMessage.value = "Подписка обновлена: $cnt серверов"
            }.onFailure { err ->
                _bannerMessage.value = "Не удалось обновить подписку: ${err.message}"
            }
        }
    }

    fun testProxyConnection(host: String, port: Int) {
        viewModelScope.launch {
            val cleanHost = host.trim()
            if (cleanHost.isBlank() || port !in 1..65535) {
                _bannerMessage.value = "Укажите корректный хост и порт (1..65535)"
                return@launch
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Socket().use { s ->
                        s.connect(InetSocketAddress(cleanHost, port), 2500)
                    }
                    true
                }.getOrDefault(false)
            }
            _bannerMessage.value = if (ok) {
                "Прокси $cleanHost:$port доступен и отвечает!"
            } else {
                "Не удалось подключиться к $cleanHost:$port (запустите Happ / Hiddify / ByeByeDPI)"
            }
        }
    }

    fun exportToPhone(playlistId: String?) {
        viewModelScope.launch {
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            _busyMessage.value = "Экспортируем в Музыку телефона…"
            val res = exporter.exportToPhoneMusic(tracks, plName, state.exportTemplate)
            _busyMessage.value = null
            res.onSuccess { count ->
                _bannerMessage.value = "Сохранено в Music/TuneArk ($plName): $count треков"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка экспорта: ${err.message}"
            }
        }
    }

    fun exportM3u8(playlistId: String?) {
        viewModelScope.launch {
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "TuneArk_All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            val res = exporter.exportM3u8Playlist(tracks, plName, state.exportTemplate)
            res.onSuccess { path ->
                _bannerMessage.value = "Плейлист сохранён: $path"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка M3U8: ${err.message}"
            }
        }
    }

    fun saveAndUploadWebDav(config: WebDavConfig, password: String, playlistId: String?) {
        viewModelScope.launch {
            store.updateWebDavConfig(config, password.takeIf { it.isNotBlank() })
            val state = store.state.value
            val plName = state.playlists.firstOrNull { it.id == playlistId }?.name ?: "All"
            val tracks = state.tracks.filter { playlistId == null || it.playlistId == playlistId }
            val effectivePass = password.ifBlank { store.getWebDavPassword() }
            _busyMessage.value = "Загружаем в облако WebDAV…"
            val res = exporter.uploadToWebDav(tracks, config, effectivePass, plName) { tr, remotePath ->
                store.updateTrack(tr.id) { it.copy(cloudUploadedPath = remotePath) }
            }
            _busyMessage.value = null
            res.onSuccess { count ->
                _bannerMessage.value = "Загружено в облако ($plName): $count треков"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка WebDAV: ${err.message}"
            }
        }
    }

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

    fun syncPlaylistByUrl(playlistId: String) {
        val pl = store.state.value.playlists.firstOrNull { it.id == playlistId } ?: return
        if (pl.id == LocalAudioImporter.LOCAL_PLAYLIST_ID || pl.sourcePlatform == SourcePlatform.LOCAL_FILE) {
            scanLocalAudioLibrary()
            return
        }
        if (pl.sourceUrl.isBlank()) {
            _bannerMessage.value = "У этого плейлиста нет ссылки источника для обновления"
            return
        }
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим для синхронизации"
            return
        }
        importAnyLink(pl.sourceUrl)
    }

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
        val cancelled = HealWorker.cancelTrack(trackId)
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

            if (!redownload && !updated.localPath.isNullOrBlank() && !updated.localPath.startsWith("content://")) {
                val f = File(updated.localPath)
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

    fun buildBackupJson(): String = store.exportBackupJson()

    fun restoreBackupJson(rawJson: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { store.importBackupJson(rawJson) }
            res.onSuccess { s ->
                _selectedPlaylistId.value = store.state.value.playlists.firstOrNull()?.id
                _bannerMessage.value = "Восстановлено из бэкапа: новых треков ${s.added}, уже в базе ${s.kept}"
            }.onFailure { err ->
                _bannerMessage.value = "Ошибка чтения бэкапа: ${err.message}"
            }
        }
    }

    fun uploadBackupToWebDav() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим"
            return
        }
        viewModelScope.launch {
            val state = store.state.value
            val pass = store.getWebDavPassword()
            _busyMessage.value = "Отправляем бэкап библиотеки в WebDAV…"
            val jsonText = withContext(Dispatchers.IO) { store.exportBackupJson() }
            val res = exporter.uploadBackupJsonToWebDav(jsonText, state.webDav, pass)
            _busyMessage.value = null
            res.onSuccess { path -> _bannerMessage.value = "Бэкап сохранён: $path" }
                .onFailure { err -> _bannerMessage.value = "Ошибка WebDAV бэкапа: ${err.message}" }
        }
    }

    fun restoreBackupFromWebDav() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим"
            return
        }
        viewModelScope.launch {
            val state = store.state.value
            val pass = store.getWebDavPassword()
            _busyMessage.value = "Загружаем бэкап из WebDAV…"
            val res = exporter.downloadBackupJsonFromWebDav(state.webDav, pass)
            _busyMessage.value = null
            res.onSuccess { restoreBackupJson(it) }
                .onFailure { err -> _bannerMessage.value = "Ошибка восстановления WebDAV: ${err.message}" }
        }
    }

    fun runNetworkDiagnostics() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Включён оффлайн-режим — диагностика сети отключена"
            return
        }
        viewModelScope.launch {
            _busyMessage.value = "Проверяем сеть и доступность площадок…"
            _diagnosticsReport.value = NetworkDiagnostics.runDiagnostics(app.httpClient)
            _busyMessage.value = null
        }
    }

    fun clearDiagnosticsLogs() = DiagnosticsLog.clear()

    fun dismissUpdateBanner(version: String) {
        _dismissedUpdateVersion.value = version
    }

    private fun checkAppUpdateSilently() {
        if (!app.isNetworkAllowed()) return
        viewModelScope.launch {
            AppUpdater.checkLatestRelease(app.httpClient).onSuccess { info ->
                _updateInfo.value = info
                if (info.isNewer && !info.apkUrl.isNullOrBlank()) {
                    AppUpdater.postUpdateNotification(app, info)
                }
            }
        }
    }

    fun checkAppUpdate() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим для проверки обновлений"
            return
        }
        _dismissedUpdateVersion.value = null
        viewModelScope.launch {
            _busyMessage.value = "Проверяем релизы TuneArk на GitHub…"
            val res = AppUpdater.checkLatestRelease(app.httpClient)
            _busyMessage.value = null
            res.onSuccess { info ->
                _updateInfo.value = info
                if (info.isNewer && !info.apkUrl.isNullOrBlank()) {
                    AppUpdater.postUpdateNotification(app, info)
                }
                _bannerMessage.value = if (info.isNewer) "Доступно обновление v${info.version}" else "У вас актуальная версия (v${BuildConfig.VERSION_NAME})"
            }.onFailure { err ->
                _bannerMessage.value = "Не удалось проверить обновления: ${err.message}"
            }
        }
    }

    fun downloadAndInstallUpdate(onApkReady: (File) -> Unit) {
        val info = _updateInfo.value ?: return
        val apkUrl = info.apkUrl ?: return
        if (!app.isNetworkAllowed()) return
        viewModelScope.launch {
            HealWorker.cancelAll(app)
            _busyMessage.value = "Скачиваем APK v${info.version}…"
            val res = AppUpdater.downloadAndVerifyApk(app, app.httpClient, apkUrl, info.expectedSha256)
            _busyMessage.value = null
            res.onSuccess(onApkReady)
                .onFailure { err -> _bannerMessage.value = "Ошибка обновления: ${err.message}" }
        }
    }

    fun saveYmOAuthToken(token: String) {
        store.saveYmToken(token)
        _bannerMessage.value = "Яндекс-аккаунт подключён для Станций и ЯМ"
        discoverStations()
    }

    fun discoverStations() {
        if (!app.isNetworkAllowed()) {
            _bannerMessage.value = "Отключите оффлайн-режим для поиска Станций"
            return
        }
        viewModelScope.launch {
            val res = app.stationCastManager.discoverStations()
            res.onFailure { err -> _bannerMessage.value = err.message ?: "Станции не найдены" }
        }
    }

    fun connectStation(station: DiscoveredStation) {
        controller?.pause()
        val stateTracks = store.state.value.tracks
        val curId = _playerState.value.currentTrackId ?: store.state.value.playback.currentTrackId
        val curTrack = curId?.let { id -> stateTracks.firstOrNull { it.id == id && it.isPlayableOffline } }
        val pid = curTrack?.playlistId ?: _selectedPlaylistId.value
        val queue = stateTracks.filter { (pid == null || it.playlistId == pid) && it.isPlayableOffline }
        if (queue.isNotEmpty()) {
            val idx = curTrack?.let { ct -> queue.indexOfFirst { it.id == ct.id }.coerceAtLeast(0) } ?: 0
            app.stationCastManager.playQueue(queue, idx)
        }
        app.stationCastManager.connect(station)
    }

    fun resetStationPinAndConnect(station: DiscoveredStation) {
        controller?.pause()
        app.stationCastManager.resetPinAndConnect(station)
    }

    fun disconnectStation() = app.stationCastManager.disconnect()

    fun setStationVolume(volume01: Double) = app.stationCastManager.sendVolume(volume01)

    fun switchStationToBluetooth() {
        app.stationCastManager.enableStationBluetooth()
        _bannerMessage.value = "Отправлена команда Bluetooth на Станцию. Выберите Станцию в Bluetooth телефона"
    }

    override fun onCleared() {
        shazamJob?.cancel()
        activeTransferJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }
}
