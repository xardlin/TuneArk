package com.savewave.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import javax.swing.JFileChooser
import com.savewave.app.cast.DlnaCastClient
import com.savewave.app.cast.FileCastMediaSource
import com.savewave.app.cast.GoogleCastV2Client
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.cast.LanCastProtocol
import com.savewave.app.cast.LanCastTrackRef
import com.savewave.app.cast.LanMediaStreamServer
import com.savewave.app.cast.MdnsCastDiscovery
import com.savewave.app.crypto.BackupCrypto
import com.savewave.app.data.AtomicFiles
import com.savewave.app.model.CloudAccountConfig
import com.savewave.app.network.DesktopReleaseAsset
import com.savewave.app.network.DesktopReleaseCheckResult
import com.savewave.app.network.DesktopUpdateChecker
import com.savewave.app.network.DiagnosticsBundleBuilder
import com.savewave.app.network.DiagnosticsEnvironment
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.remote.LanWebRemoteServer
import com.savewave.app.remote.LanWebRemoteStatus
import com.savewave.app.sync.CloudSyncClient
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncClient
import com.savewave.app.sync.LanSyncServer
import com.savewave.app.sync.LocalAudioFileMatch
import com.savewave.desktop.DesktopTrackStore
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import com.savewave.desktop.cast.DesktopYandexStationCastManager
import com.savewave.desktop.healer.DesktopHealManager
import com.savewave.desktop.importer.DesktopCdpAuthBridge
import com.savewave.desktop.importer.DesktopPlaylistImporter
import com.savewave.desktop.media.DesktopArtworkAndLyrics
import com.savewave.desktop.media.DesktopArtworkData
import com.savewave.desktop.media.DesktopLyricsResult
import com.savewave.desktop.media.DesktopSelfUpdater
import com.savewave.desktop.media.SystemMediaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

@Composable
fun TuneArkDesktopApp(
    store: DesktopTrackStore,
    engine: LibMpvPlaybackEngine,
    discovery: LanDiscovery,
    lanServer: LanSyncServer,
    serverStatusFlow: StateFlow<LanServerStatus>,
    webRemoteServer: LanWebRemoteServer,
    webRemoteStatusFlow: StateFlow<LanWebRemoteStatus>,
    castMediaServer: LanMediaStreamServer,
    brandIcon: Painter,
    volume01: Float,
    animateFog: Boolean = true,
    hostWindow: java.awt.Window? = null,
    searchFocusRequestSignal: Int = 0,
    onTextInputActiveChanged: (Boolean) -> Unit = {},
    onArtworkPathChanged: (String?) -> Unit = {},
    onRequestExitApp: () -> Unit = {},
    onVolumeChange: (Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val db by store.state.collectAsState()
    val player by engine.state.collectAsState()
    val peers by discovery.peers.collectAsState()
    val serverStatus by serverStatusFlow.collectAsState()
    val webRemoteStatus by webRemoteStatusFlow.collectAsState()

    var activeSection by remember { mutableStateOf(DesktopNavSection.LIBRARY) }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var inspectorOpen by remember { mutableStateOf(true) }
    var inspectorTab by remember { mutableIntStateOf(0) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingImportAuthHint by remember { mutableStateOf<String?>(null) }
    var playlistToRename by remember { mutableStateOf<com.savewave.app.model.PlaylistEntry?>(null) }
    var isDraggingFiles by remember { mutableStateOf(false) }
    var searchFieldFocused by remember { mutableStateOf(false) }
    var internalSearchFocusSignal by remember { mutableIntStateOf(0) }

    var isSyncing by remember { mutableStateOf(false) }
    var cloudBusy by remember { mutableStateOf(false) }
    var castDevices by remember { mutableStateOf<List<LanCastDevice>>(emptyList()) }
    var activeCastDevice by remember { mutableStateOf<LanCastDevice?>(null) }
    var isDiscoveringCast by remember { mutableStateOf(false) }
    val cloudClient = remember { CloudSyncClient() }
    val dlnaClient = remember { DlnaCastClient() }
    val googleCastClient = remember { GoogleCastV2Client() }
    val yandexStationClient = remember { DesktopYandexStationCastManager(store, castMediaServer) }
    val artworkLyricsRepo = remember { DesktopArtworkAndLyrics(store.dataDir) }
    val healManager = remember { DesktopHealManager(store, artworkLyricsRepo) }
    val healQueueState by healManager.queueState.collectAsState()
    val playlistImporter = remember { DesktopPlaylistImporter() }
    val updateHttp = remember { OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build() }
    val selfUpdater = remember { DesktopSelfUpdater(store.dataDir) }
    val updateDownloadState by selfUpdater.state.collectAsState()
    val trackProgressMap by healManager.trackProgress.collectAsState()
    LaunchedEffect(db.crossfadeSec) { engine.setCrossfadeSec(db.crossfadeSec) }
    var updateInfo by remember { mutableStateOf<DesktopReleaseCheckResult?>(null) }
    var updateBannerDismissed by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var onlineSearchQuery by remember { mutableStateOf("") }
    var onlineSearchResults by remember { mutableStateOf<List<com.savewave.app.healer.CrossSearchResult>>(emptyList()) }
    var isSearchingOnline by remember { mutableStateOf(false) }
    var onlineSearchJob by remember { mutableStateOf<Job?>(null) }
    var authBusy by remember { mutableStateOf(false) }
    var authStatus by remember { mutableStateOf<String?>(null) }
    var authJob by remember { mutableStateOf<Job?>(null) }
    var currentArtwork by remember { mutableStateOf<DesktopArtworkData?>(null) }
    var currentLyrics by remember { mutableStateOf(DesktopLyricsResult()) }
    var lyricsLoading by remember { mutableStateOf(false) }
    val currentAppVersion = "1.7.1"
    val audioDir by store.audioDirState.collectAsState()
    val diagnosticsLogs by DiagnosticsLog.logs.collectAsState()
    var migratingAudioDir by remember { mutableStateOf(false) }
    var eqBands by remember { mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f)) }
    val localIp = remember { LanDiscovery.findLocalLanIpv4() }

    DisposableEffect(engine) {
        engine.onUnavailableAction = { msg ->
            scope.launch { snackbar.showSnackbar(msg) }
        }
        onDispose {
            engine.onUnavailableAction = null
        }
    }

    LaunchedEffect(searchFocusRequestSignal) {
        if (searchFocusRequestSignal > 0) {
            if (activeSection != DesktopNavSection.LIBRARY &&
                activeSection != DesktopNavSection.FAVORITES &&
                activeSection != DesktopNavSection.SEARCH
            ) {
                activeSection = DesktopNavSection.LIBRARY
            }
            internalSearchFocusSignal++
        }
    }

    LaunchedEffect(searchFieldFocused, showCreatePlaylist, showImportDialog, playlistToRename, activeSection) {
        val textActive = searchFieldFocused ||
            showCreatePlaylist ||
            showImportDialog ||
            playlistToRename != null ||
            activeSection == DesktopNavSection.SYNC ||
            activeSection == DesktopNavSection.SETTINGS
        onTextInputActiveChanged(textActive)
    }

    LaunchedEffect(Unit) {
        val sec = withContext(Dispatchers.IO) { store.loadSecrets() }
        val now = System.currentTimeMillis()
        if (now - sec.lastUpdateCheckMs < 86_400_000L && sec.cachedUpdateVersion.isNotBlank()) {
            if (DesktopUpdateChecker.isNewerVersion(sec.cachedUpdateVersion, currentAppVersion)) {
                updateInfo = DesktopReleaseCheckResult(
                    latestVersion = sec.cachedUpdateVersion,
                    isNewer = true,
                    releasePageUrl = sec.cachedUpdateUrl.ifBlank { "https://github.com/xardlin/TuneArk/releases" },
                    matchingAsset = sec.cachedUpdateAssetUrl.takeIf { it.isNotBlank() }?.let { url ->
                        val fname = url.substringAfterLast('/').substringBefore('?').ifBlank { "TuneArk-update" }
                        DesktopReleaseAsset(fname, url)
                    },
                    notes = ""
                )
            }
        } else {
            DesktopUpdateChecker.checkLatestRelease(updateHttp, currentAppVersion).onSuccess { res ->
                updateInfo = res
                withContext(Dispatchers.IO) {
                    store.saveSecrets {
                        it.copy(
                            lastUpdateCheckMs = now,
                            cachedUpdateVersion = res.latestVersion,
                            cachedUpdateUrl = res.releasePageUrl,
                            cachedUpdateAssetUrl = res.matchingAsset?.downloadUrl.orEmpty()
                        )
                    }
                }
                if (res.isNewer) snackbar.showSnackbar("Доступна новая версия TuneArk v${res.latestVersion}")
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            authJob?.cancel()
            onlineSearchJob?.cancel()
            healManager.dispose()
            yandexStationClient.stopAndDisconnect()
            googleCastClient.disconnect()
            artworkLyricsRepo.close()
        }
    }

    val discoverCastDevices: () -> Unit = {
        if (!isDiscoveringCast) {
            isDiscoveringCast = true
            scope.launch {
                try {
                    val list = coroutineScope {
                        val ys = async { yandexStationClient.discoverStations(3000) }
                        val dlna = async { dlnaClient.discoverDevices(2200) }
                        val gc = async { MdnsCastDiscovery.discover(2200) }
                        (ys.await() + gc.await() + dlna.await()).distinctBy { it.id }
                    }
                    castDevices = list
                    val active = activeCastDevice
                    if (active != null && list.none { it.id == active.id }) {
                        castDevices = list + active
                    }
                    val ysCount = list.count { it.protocol == LanCastProtocol.YANDEX_STATION }
                    snackbar.showSnackbar(
                        if (ysCount > 0) "Найдено колонок: ${list.size} (Яндекс Станций: $ysCount)"
                        else "Найдено устройств трансляции: ${list.size}"
                    )
                } finally {
                    isDiscoveringCast = false
                }
            }
        }
    }

    val playOnCastDevice: (LanCastDevice) -> Unit = { dev ->
        scope.launch {
            val track = player.currentTrackId?.let { id -> store.state.value.tracks.firstOrNull { it.id == id } }
                ?: store.state.value.tracks.firstOrNull { it.isPlayableOffline }
            val f = track?.localPath?.let { File(it) }?.takeIf { it.isFile }
            val ip = LanDiscovery.findLanIpv4ForPeer(dev.host) ?: localIp ?: LanDiscovery.findLocalLanIpv4()
            if (track == null || f == null || ip == null) {
                snackbar.showSnackbar("Нет локального трека или Wi-Fi сети для трансляции")
                return@launch
            }
            val prev = activeCastDevice
            if (prev != null && prev.id != dev.id) {
                when (prev.protocol) {
                    LanCastProtocol.DLNA -> dlnaClient.stop(prev)
                    LanCastProtocol.GOOGLE_CAST -> googleCastClient.disconnect()
                    LanCastProtocol.YANDEX_STATION -> yandexStationClient.stopAndDisconnect()
                }
            }
            val ref = LanCastTrackRef(track.id, track.title, track.artist, track.albumName, track.durationSec, ext = f.extension.lowercase().ifBlank { "mp3" })
            engine.pause()
            val res = when (dev.protocol) {
                LanCastProtocol.YANDEX_STATION -> yandexStationClient.playFile(dev, f, ref)
                LanCastProtocol.DLNA -> {
                    val url = castMediaServer.registerSingleTrack(ip, track.id, FileCastMediaSource(f)) ?: return@launch
                    dlnaClient.playMedia(dev, url, ref)
                }
                LanCastProtocol.GOOGLE_CAST -> {
                    val url = castMediaServer.registerSingleTrack(ip, track.id, FileCastMediaSource(f)) ?: return@launch
                    googleCastClient.connect(dev).fold(onSuccess = { googleCastClient.loadAndPlay(url, ref) }, onFailure = { Result.failure(it) })
                }
            }
            res.onSuccess {
                activeCastDevice = dev
                snackbar.showSnackbar("Трансляция на ${dev.name}")
            }.onFailure {
                snackbar.showSnackbar("${dev.protocol.label}: ${it.message}")
            }
        }
    }

    val stopCastPlayback: () -> Unit = {
        val dev = activeCastDevice
        if (dev != null) {
            castMediaServer.clearSession()
            scope.launch {
                when (dev.protocol) {
                    LanCastProtocol.DLNA -> dlnaClient.stop(dev)
                    LanCastProtocol.GOOGLE_CAST -> googleCastClient.disconnect()
                    LanCastProtocol.YANDEX_STATION -> yandexStationClient.stopAndDisconnect()
                }
                activeCastDevice = null
            }
        }
    }

    LaunchedEffect(player.currentTrackId, db.tracks.size) {
        val tr = player.currentTrackId?.let { id -> db.tracks.firstOrNull { it.id == id } }
        if (tr == null) {
            currentArtwork = null
            currentLyrics = DesktopLyricsResult()
            lyricsLoading = false
            onArtworkPathChanged(null)
            return@LaunchedEffect
        }
        lyricsLoading = true
        try {
            coroutineScope {
                val artJob = async { artworkLyricsRepo.loadArtwork(tr) }
                val lyrJob = async { artworkLyricsRepo.loadLyrics(tr) }
                val artFileJob = async { artworkLyricsRepo.resolveArtworkCacheFile(tr) }
                currentArtwork = artJob.await()
                currentLyrics = lyrJob.await()
                onArtworkPathChanged(artFileJob.await()?.absolutePath)
            }
        } finally {
            lyricsLoading = false
        }
    }

    LaunchedEffect(db.replayGainEnabled) {
        engine.setReplayGainEnabled(db.replayGainEnabled)
    }

    val dynamicTint = if (db.dynamicCoverFog && currentArtwork != null) {
        currentArtwork!!.accentPrimary to currentArtwork!!.accentSecondary
    } else null

    val runPickFolder: () -> Unit = {
        chooseMusicFolderDialog { folder ->
            scope.launch {
                val added = store.scanLocalFolder(folder)
                snackbar.showSnackbar("Сканирование завершено: добавлено треков $added")
            }
        }
    }
    val runImportUrl: (String, String) -> Unit = { rawUrl, ymToken ->
        if (!isImporting) {
            isImporting = true
            scope.launch {
                val progressJob = launch {
                    snackbar.showSnackbar("Загружаем плейлист…")
                }
                try {
                    val rawTok = ymToken.trim()
                    val cleanToken = DesktopPlaylistImporter.extractYandexOAuthToken(rawTok) ?: rawTok
                    if (cleanToken.isNotBlank()) {
                        withContext(Dispatchers.IO) { store.saveSecrets { it.copy(ymOAuthToken = cleanToken) } }
                    }
                    val effectiveToken = cleanToken.ifBlank { withContext(Dispatchers.IO) { store.loadSecrets().ymOAuthToken } }
                    playlistImporter.importUrl(rawUrl, effectiveToken).onSuccess { (pl, tracks) ->
                        progressJob.cancel()
                        val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                        selectedPlaylistId = pl.id
                        activeSection = DesktopNavSection.LIBRARY
                        val missing = tracks.count { !it.isPlayableOffline }
                        val hint = if (missing > 0) " — нажмите «Скачать ($missing)» для офлайн-загрузки" else ""
                        snackbar.showSnackbar("Импортирован «${pl.name}»: +${s.added} треков$hint")
                    }.onFailure {
                        progressJob.cancel()
                        snackbar.showSnackbar("Импорт: ${it.message}")
                    }
                } finally {
                    progressJob.cancel()
                    isImporting = false
                }
            }
        }
    }
    val runImportFile: (File) -> Unit = { file ->
        if (!isImporting) {
            isImporting = true
            scope.launch {
                try {
                    playlistImporter.importPlaylistFile(file).onSuccess { (pl, tracks) ->
                        val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                        selectedPlaylistId = pl.id
                        activeSection = DesktopNavSection.LIBRARY
                        snackbar.showSnackbar("Импортирован «${pl.name}»: +${s.added} треков")
                    }.onFailure { snackbar.showSnackbar("Файл: ${it.message}") }
                } finally { isImporting = false }
            }
        }
    }
    val runImportTextList: (String, String) -> Unit = { plName, rawText ->
        if (!isImporting) {
            isImporting = true
            scope.launch {
                try {
                    playlistImporter.importTextList(plName, rawText).onSuccess { (pl, tracks) ->
                        val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                        selectedPlaylistId = pl.id
                        activeSection = DesktopNavSection.LIBRARY
                        snackbar.showSnackbar("Создан «${pl.name}»: +${s.added} треков — нажмите «Скачать»")
                    }.onFailure { snackbar.showSnackbar("Список: ${it.message}") }
                } finally { isImporting = false }
            }
        }
    }
    val runHandleDroppedFiles: (List<File>) -> Unit = { dropped ->
        scope.launch {
            var addedAudio = 0
            var importedPlaylists = 0
            val singleAudioFiles = mutableListOf<File>()
            for (f in dropped) {
                when {
                    f.isDirectory -> addedAudio += store.scanLocalFolder(f)
                    f.isFile && f.extension.lowercase() in setOf("m3u", "m3u8", "cue") -> {
                        playlistImporter.importPlaylistFile(f).onSuccess { (pl, tracks) ->
                            withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                            selectedPlaylistId = pl.id
                            activeSection = DesktopNavSection.LIBRARY
                            importedPlaylists++
                        }
                    }
                    f.isFile && f.extension.lowercase() in DesktopTrackStore.SUPPORTED_EXTS -> singleAudioFiles += f
                }
            }
            if (singleAudioFiles.isNotEmpty()) {
                addedAudio += store.importLocalAudioFiles(singleAudioFiles, targetPlaylistId = selectedPlaylistId)
            }
            val msg = buildList {
                if (addedAudio > 0) add("аудиофайлов: +$addedAudio")
                if (importedPlaylists > 0) add("плейлистов: +$importedPlaylists")
            }.joinToString(", ")
            snackbar.showSnackbar(
                if (msg.isNotBlank()) "Добавлено перетаскиванием ($msg)"
                else "Не найдено поддерживаемых аудиофайлов или M3U/CUE"
            )
        }
    }

    val runOnlineSearch: (String) -> Unit = { rawQ ->
        val q = rawQ.trim()
        onlineSearchQuery = rawQ
        activeSection = DesktopNavSection.SEARCH
        selectedPlaylistId = null
        if (q.isNotBlank()) {
            onlineSearchJob?.cancel()
            isSearchingOnline = true
            onlineSearchJob = scope.launch {
                try {
                    val res = healManager.searchOnline(q)
                    onlineSearchResults = res
                    if (res.isEmpty()) snackbar.showSnackbar("По запросу «$q» в интернете ничего не найдено")
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    snackbar.showSnackbar("Поиск: ${t.message}")
                } finally {
                    isSearchingOnline = false
                }
            }
        }
    }

    val runDownloadOrPlaySearchResult: (com.savewave.app.healer.CrossSearchResult) -> Unit = { item ->
        val tr = store.upsertSearchTrack(item)
        if (tr.isPlayableOffline) {
            val all = store.state.value.tracks.filter { it.isPlayableOffline }
            val idx = all.indexOfFirst { it.id == tr.id }.coerceAtLeast(0)
            if (all.isNotEmpty()) engine.playQueue(all, idx)
        } else {
            scope.launch { snackbar.showSnackbar("Скачиваем «${tr.artist} — ${tr.title}»…") }
            healManager.healSingle(tr) { ok, msg ->
                scope.launch {
                    if (ok) {
                        val updated = store.state.value.tracks.firstOrNull { it.id == tr.id }
                        if (updated != null && updated.isPlayableOffline) {
                            engine.playQueue(listOf(updated), 0)
                        }
                    }
                    snackbar.showSnackbar(msg)
                }
            }
        }
    }

    val runLoginYandexInUserBrowser: () -> Unit = {
        val opened = SystemMediaBridge.openMusicServiceUrl(DesktopPlaylistImporter.YANDEX_OAUTH_URL)
        pendingImportAuthHint = if (opened) {
            "Открыто в вашем обычном браузере (с вашими куками): 1) Нажмите «Разрешить» • 2) Скопируйте адресную строку (#access_token=…) • 3) Нажмите «Вставить токен ЯМ и войти» ниже."
        } else {
            "Не удалось открыть системный браузер — используйте «Окно ЯМ (авто)» ниже."
        }
        showImportDialog = true
    }

    val runAutoLoginYandex: () -> Unit = {
        if (!authBusy) {
            if (DesktopCdpAuthBridge.findChromiumBinary() == null) {
                showImportDialog = true
                SystemMediaBridge.openMusicServiceUrl(DesktopPlaylistImporter.YANDEX_OAUTH_URL)
                scope.launch { snackbar.showSnackbar("Edge/Chrome не найден — войдите в открывшемся браузере и вставьте ссылку") }
            } else {
                showImportDialog = false
                authBusy = true
                authStatus = "Запускаем окно входа Яндекс Музыки…"
                authJob = scope.launch {
                    try {
                        val tokRes = DesktopCdpAuthBridge.loginYandexMusicAuto(store.dataDir) { st ->
                            authStatus = st
                        }
                        tokRes.onSuccess { token ->
                            withContext(Dispatchers.IO) { store.saveSecrets { it.copy(ymOAuthToken = token) } }
                            authStatus = "Загружаем «Мне нравится» из Яндекс Музыки…"
                            playlistImporter.importUrl("likes", token).onSuccess { (pl, tracks) ->
                                val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                                selectedPlaylistId = pl.id
                                activeSection = DesktopNavSection.LIBRARY
                                val missing = tracks.count { !it.isPlayableOffline }
                                snackbar.showSnackbar("ЯМ подключена! Загружено «${pl.name}»: +${s.added} треков" + if (missing > 0) " — нажмите «Скачать ($missing)»" else "")
                            }.onFailure { err ->
                                snackbar.showSnackbar("Токен ЯМ сохранён, но загрузка лайков: ${err.message}")
                            }
                        }.onFailure { err ->
                            snackbar.showSnackbar("Вход ЯМ: ${err.message}")
                        }
                    } finally {
                        authBusy = false
                        authStatus = null
                    }
                }
            }
        }
    }

    val runAutoLoginVk: () -> Unit = {
        if (!authBusy) {
            if (DesktopCdpAuthBridge.findChromiumBinary() == null) {
                showImportDialog = true
                SystemMediaBridge.openMusicServiceUrl(DesktopPlaylistImporter.VK_MUSIC_URL)
                scope.launch { snackbar.showSnackbar("Edge/Chrome не найден — скопируйте ссылку на плейлист ВК") }
            } else {
                showImportDialog = false
                authBusy = true
                authStatus = "Запускаем окно входа ВКонтакте…"
                authJob = scope.launch {
                    try {
                        val vkRes = DesktopCdpAuthBridge.loginVkAndExtractAuto(store.dataDir) { st ->
                            authStatus = st
                        }
                        vkRes.onSuccess { extracted ->
                            if (extracted.cookieHeader.isNotBlank()) {
                                withContext(Dispatchers.IO) { store.saveSecrets { it.copy(vkCookieHeader = extracted.cookieHeader) } }
                            }
                            playlistImporter.parseVkExtractedJson(extracted.rawJson).onSuccess { (pl, tracks) ->
                                val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                                selectedPlaylistId = pl.id
                                activeSection = DesktopNavSection.LIBRARY
                                val missing = tracks.count { !it.isPlayableOffline }
                                snackbar.showSnackbar("ВК («${pl.name}»): +${s.added} треков" + if (missing > 0) " — нажмите «Скачать ($missing)»" else "")
                            }.onFailure { err ->
                                snackbar.showSnackbar("Разбор ВК: ${err.message}")
                            }
                        }.onFailure { err ->
                            snackbar.showSnackbar("Вход ВК: ${err.message}")
                        }
                    } finally {
                        authBusy = false
                        authStatus = null
                    }
                }
            }
        }
    }

    val runInstallUpdateInApp: () -> Unit = {
        if (!updateDownloadState.isDownloading) {
            scope.launch {
                val liveInfo = if (updateInfo?.matchingAsset != null) updateInfo
                else DesktopUpdateChecker.checkLatestRelease(updateHttp, currentAppVersion).getOrNull()?.also { updateInfo = it }
                val asset = liveInfo?.matchingAsset
                if (asset == null) {
                    val url = liveInfo?.releasePageUrl ?: "https://github.com/xardlin/TuneArk/releases"
                    SystemMediaBridge.openExternalUrl(url)
                    snackbar.showSnackbar("Открыта страница релиза на GitHub")
                    return@launch
                }
                selfUpdater.downloadInstaller(asset).onSuccess { file ->
                    selfUpdater.launchInstaller(file).onSuccess { shouldExit ->
                        if (shouldExit) {
                            onRequestExitApp()
                        } else {
                            snackbar.showSnackbar("Установщик открыт: ${file.name}")
                        }
                    }.onFailure { err ->
                        snackbar.showSnackbar("Запуск установщика: ${err.message}")
                    }
                }.onFailure { err ->
                    snackbar.showSnackbar("Ошибка загрузки обновления: ${err.message}")
                }
            }
        }
    }

    if (hostWindow != null) {
        InstallDesktopFileDropTarget(
            window = hostWindow,
            onDraggingChanged = { isDraggingFiles = it },
            onFilesDropped = runHandleDroppedFiles
        )
    }

    DesktopLiquidBackdrop(
        themeId = db.effectiveTheme,
        fogSpeed = db.effectiveFogSpeed,
        fogIntensity = db.effectiveFogIntensity,
        dynamicGlowTint = dynamicTint,
        animateFog = animateFog
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if ((updateInfo?.isNewer == true && !updateBannerDismissed) || updateDownloadState.isDownloading) {
                val uPal = LocalDesktopPalette.current
                val bShape = RoundedCornerShape(14.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(bShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                        .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), bShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (updateDownloadState.isDownloading) updateDownloadState.stage.ifBlank { "Загрузка обновления…" }
                            else "Доступна новая версия TuneArk v${updateInfo?.latestVersion.orEmpty()}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = uPal.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (!updateDownloadState.isDownloading) {
                            Button(onClick = runInstallUpdateInApp, shape = RoundedCornerShape(10.dp)) {
                                Text("Обновить сейчас")
                            }
                            TextButton(onClick = { updateBannerDismissed = true }) { Text("Позже") }
                        }
                    }
                    if (updateDownloadState.isDownloading) {
                        LinearProgressIndicator(
                            progress = { updateDownloadState.progress01.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                        )
                    }
                }
            }

            if (authBusy && !authStatus.isNullOrBlank()) {
                val aShape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(aShape)
                        .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f))
                        .border(0.8.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f), aShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        authStatus!!,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { authJob?.cancel() }) {
                        Text("Отмена", color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val allowInspector = maxWidth >= 1060.dp
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DesktopSidebar(
                        brandIcon = brandIcon,
                        activeSection = activeSection,
                        selectedPlaylistId = selectedPlaylistId,
                        playlists = db.playlists,
                        hasUpdateBadge = updateInfo?.isNewer == true,
                        isImporting = isImporting,
                        onSelectSection = { sec ->
                            activeSection = sec
                            if (sec != DesktopNavSection.LIBRARY) selectedPlaylistId = null
                            else selectedPlaylistId = null
                        },
                        onSelectPlaylist = { pid ->
                            activeSection = DesktopNavSection.LIBRARY
                            selectedPlaylistId = pid
                        },
                        onOpenNewPlaylist = { showCreatePlaylist = true },
                        onOpenImport = { if (!isImporting) showImportDialog = true },
                        onPickFolder = { if (!isImporting) runPickFolder() }
                    )

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        when (activeSection) {
                            DesktopNavSection.LIBRARY, DesktopNavSection.FAVORITES -> DesktopLibraryTab(
                                db = db,
                                currentTrackId = player.currentTrackId,
                                favoritesOnly = activeSection == DesktopNavSection.FAVORITES,
                                selectedPlaylistId = selectedPlaylistId,
                                isImporting = isImporting || authBusy,
                                healQueueState = healQueueState,
                                trackProgressMap = trackProgressMap,
                                searchFocusSignal = internalSearchFocusSignal,
                                onSearchFocusChanged = { searchFieldFocused = it },
                                onSearchOnline = runOnlineSearch,
                                onAutoLoginYandex = runLoginYandexInUserBrowser,
                                onAutoLoginVk = runAutoLoginVk,
                                onClearPlaylistFilter = { selectedPlaylistId = null },
                                onPickFolder = { if (!isImporting) runPickFolder() },
                                onOpenImport = { if (!isImporting) showImportDialog = true },
                                onGoToSyncTab = { activeSection = DesktopNavSection.SYNC; selectedPlaylistId = null },
                                onPlayQueue = { list, idx -> engine.playQueue(list, idx) },
                                onHealTrack = { tr ->
                                    healManager.healSingle(tr) { _, msg ->
                                        scope.launch { snackbar.showSnackbar(msg) }
                                    }
                                },
                                onHealAllMissing = { list ->
                                    healManager.healBatch(list) { ok, fail ->
                                        scope.launch {
                                            snackbar.showSnackbar("Восстановление завершено: скачано $ok, ошибок $fail")
                                        }
                                    }
                                },
                                onCancelHeal = {
                                    healManager.cancelAll()
                                    scope.launch { snackbar.showSnackbar("Очередь загрузок остановлена") }
                                },
                                onToggleLike = { tr -> store.toggleLike(tr) },
                                onRequestRenamePlaylist = { pl -> playlistToRename = pl },
                                onDeletePlaylist = { pid ->
                                    val removed = store.deletePlaylist(pid)
                                    scope.launch { snackbar.showSnackbar("Плейлист удалён (треков: $removed)") }
                                },
                                onRemoveTrack = { tid -> store.removeTrack(tid) },
                                onClearFiltered = { ids, filesOnly, pruneEmpty ->
                                    scope.launch {
                                        val count = withContext(Dispatchers.IO) {
                                            if (filesOnly) store.resetDownloadedFiles(ids, onlyAppOwned = true).size
                                            else store.removeTracksByIds(ids, deleteLocalFiles = true, pruneEmptyPlaylists = pruneEmpty).size
                                        }
                                        if (!filesOnly && selectedPlaylistId != null && store.state.value.playlists.none { it.id == selectedPlaylistId }) {
                                            selectedPlaylistId = null
                                        }
                                        snackbar.showSnackbar(
                                            if (filesOnly) "Удалены скачанные файлы: $count (список сохранён)"
                                            else "Удалено треков: $count"
                                        )
                                    }
                                },
                                isAppOwnedPath = { p -> store.isAppOwnedAudioPath(p) },
                                onAddTrackToPlaylist = { tid, pid ->
                                    if (store.addTrackToPlaylist(tid, pid, copy = true)) {
                                        scope.launch { snackbar.showSnackbar("Трек скопирован в плейлист") }
                                    }
                                }
                            )
                            DesktopNavSection.SEARCH -> DesktopSearchTab(
                                db = db,
                                query = onlineSearchQuery,
                                results = onlineSearchResults,
                                isSearching = isSearchingOnline,
                                healQueueState = healQueueState,
                                authBusy = authBusy,
                                authStatus = authStatus,
                                searchFocusSignal = internalSearchFocusSignal,
                                onQueryChange = { onlineSearchQuery = it },
                                onSearchFocusChanged = { searchFieldFocused = it },
                                onRunSearch = runOnlineSearch,
                                onDownloadOrPlayResult = runDownloadOrPlaySearchResult,
                                onAutoLoginYandex = runLoginYandexInUserBrowser,
                                onAutoLoginVk = runAutoLoginVk,
                                onOpenImportDialog = { if (!isImporting) showImportDialog = true }
                            )
                            DesktopNavSection.INSIGHTS -> DesktopInsightsTab(db)
                            DesktopNavSection.SYNC -> DesktopLanSyncTab(
                                serverStatus = serverStatus,
                                webRemoteStatus = webRemoteStatus,
                                localIp = localIp,
                                peers = peers,
                                isSyncing = isSyncing,
                                onStartHost = {
                                    val st = lanServer.start()
                                    discovery.startBroadcast(
                                        portProvider = { lanServer.listeningPort },
                                        trackCountProvider = { store.state.value.tracks.count { it.isPlayableOffline } }
                                    )
                                    scope.launch { snackbar.showSnackbar("LAN-сервер запущен (PIN ${st.pin})") }
                                },
                                onStopHost = {
                                    discovery.stopBroadcast()
                                    lanServer.stop()
                                },
                                onRotatePin = {
                                    val st = lanServer.rotatePin()
                                    scope.launch { snackbar.showSnackbar("Новый PIN: ${st.pin}") }
                                },
                                onStartWebRemote = {
                                    val st = webRemoteServer.start()
                                    scope.launch { snackbar.showSnackbar("Web Remote: ${st.url} (PIN ${st.pin})") }
                                },
                                onStopWebRemote = { webRemoteServer.stop() },
                                onSyncPeer = { host, port, pin ->
                                    if (isSyncing) return@DesktopLanSyncTab
                                    isSyncing = true
                                    scope.launch {
                                        try {
                                            val existing = store.state.value.tracks
                                                .filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() && File(it.localPath!!).isFile }
                                                .mapTo(HashSet()) { it.id }
                                            val res = LanSyncClient().syncFromPeer(
                                                host = host,
                                                port = port,
                                                pin = pin,
                                                destAudioDir = store.audioDir,
                                                existingLocalTrackIds = existing
                                            )
                                            res.onSuccess { pull ->
                                                val sync = withContext(Dispatchers.IO) {
                                                    val s = store.importBackupJson(pull.backupJson, mergeOnly = true).getOrThrow()
                                                    store.linkSyncedFiles(pull.downloadedFiles)
                                                    s
                                                }
                                                snackbar.showSnackbar("Синхронизировано: новых ${sync.added}, аудио ${pull.downloadedFiles.size}")
                                            }.onFailure { err ->
                                                snackbar.showSnackbar("Ошибка LAN Sync: ${err.message}")
                                            }
                                        } finally {
                                            isSyncing = false
                                        }
                                    }
                                },
                                cloudAccount = db.cloudAccount,
                                cloudBusy = cloudBusy,
                                castDevices = castDevices,
                                activeCastDevice = activeCastDevice,
                                onRegisterCloud = { url, user, pass ->
                                    if (cloudBusy) return@DesktopLanSyncTab
                                    cloudBusy = true
                                    scope.launch {
                                        val chars = pass.toCharArray()
                                        try {
                                            cloudClient.registerRest(url, user, chars).onSuccess { reg ->
                                                store.saveSecrets { it.copy(cloudAuthToken = reg.authToken, cloudVaultKeyB64 = reg.vaultKeyB64, cloudRecoveryKey = reg.recoveryKey) }
                                                store.updateCloudAccountConfig(reg.config)
                                                snackbar.showSnackbar("Аккаунт создан! Recovery Key: ${reg.recoveryKey}")
                                            }.onFailure { snackbar.showSnackbar("Регистрация: ${it.message}") }
                                        } finally { chars.fill('\u0000'); cloudBusy = false }
                                    }
                                },
                                onLoginCloud = { url, user, pass ->
                                    if (cloudBusy) return@DesktopLanSyncTab
                                    cloudBusy = true
                                    scope.launch {
                                        val chars = pass.toCharArray()
                                        try {
                                            cloudClient.loginRest(url, user, chars).onSuccess { lg ->
                                                store.saveSecrets { it.copy(cloudAuthToken = lg.authToken, cloudVaultKeyB64 = lg.vaultKeyB64) }
                                                store.updateCloudAccountConfig(lg.config)
                                                val files = withContext(Dispatchers.IO) { store.audioDir.listFiles()?.filter { it.isFile }.orEmpty() }
                                                val sec = store.loadSecrets()
                                                cloudClient.syncNow(
                                                    localState = store.state.value, config = lg.config,
                                                    authToken = sec.cloudAuthToken, vaultKeyB64 = sec.cloudVaultKeyB64,
                                                    matchLocalFile = { b -> files.firstOrNull { it.nameWithoutExtension.contains(b.id) }?.let { LocalAudioFileMatch(it.absolutePath, it.extension.lowercase()) } }
                                                ).onSuccess { out ->
                                                    store.applyCloudSyncedState(out.mergedState, out.updatedConfig)
                                                    snackbar.showSnackbar("Синхронизировано (rev ${out.revision}): +${out.syncResult.added}")
                                                }.onFailure { snackbar.showSnackbar("Синк: ${it.message}") }
                                            }.onFailure { snackbar.showSnackbar("Вход: ${it.message}") }
                                        } finally { chars.fill('\u0000'); cloudBusy = false }
                                    }
                                },
                                onSetupWebDavCloud = { url, user, davPass, folder, pass ->
                                    if (cloudBusy) return@DesktopLanSyncTab
                                    cloudBusy = true
                                    scope.launch {
                                        val chars = pass.toCharArray()
                                        try {
                                            val effDavPass = davPass.ifBlank { store.loadSecrets().webDavPassword }
                                            if (davPass.isNotBlank()) store.saveSecrets { it.copy(webDavPassword = davPass) }
                                            cloudClient.setupWebDavE2ee(url, user, effDavPass, folder, chars).onSuccess { reg ->
                                                store.saveSecrets { it.copy(cloudVaultKeyB64 = reg.vaultKeyB64, cloudRecoveryKey = reg.recoveryKey.ifBlank { it.cloudRecoveryKey }) }
                                                store.updateCloudAccountConfig(reg.config)
                                                val msg = if (reg.recoveryKey.isNotBlank()) "WebDAV E2EE готов. Recovery: ${reg.recoveryKey}" else "WebDAV E2EE подключён"
                                                snackbar.showSnackbar(msg)
                                            }.onFailure { snackbar.showSnackbar("WebDAV E2EE: ${it.message}") }
                                        } finally { chars.fill('\u0000'); cloudBusy = false }
                                    }
                                },
                                onSyncCloudNow = {
                                    if (cloudBusy) return@DesktopLanSyncTab
                                    cloudBusy = true
                                    scope.launch {
                                        try {
                                            val sec = store.loadSecrets()
                                            val files = withContext(Dispatchers.IO) { store.audioDir.listFiles()?.filter { it.isFile }.orEmpty() }
                                            cloudClient.syncNow(
                                                localState = store.state.value, config = store.state.value.cloudAccount,
                                                authToken = sec.cloudAuthToken, vaultKeyB64 = sec.cloudVaultKeyB64, webDavPassword = sec.webDavPassword,
                                                matchLocalFile = { b -> files.firstOrNull { it.nameWithoutExtension.contains(b.id) }?.let { LocalAudioFileMatch(it.absolutePath, it.extension.lowercase()) } }
                                            ).onSuccess { out ->
                                                store.applyCloudSyncedState(out.mergedState, out.updatedConfig)
                                                snackbar.showSnackbar("Облако rev ${out.revision}: +${out.syncResult.added} новых")
                                            }.onFailure { snackbar.showSnackbar("Синк: ${it.message}") }
                                        } finally { cloudBusy = false }
                                    }
                                },
                                onLogoutCloud = {
                                    store.saveSecrets { it.copy(cloudAuthToken = "", cloudVaultKeyB64 = "", cloudRecoveryKey = "") }
                                    store.updateCloudAccountConfig(CloudAccountConfig())
                                },
                                onDiscoverCast = discoverCastDevices,
                                onPlayOnCast = playOnCastDevice,
                                onStopCast = stopCastPlayback
                            )
                            DesktopNavSection.SETTINGS -> DesktopBackupAndSettingsTab(
                                db = db,
                                mpvAvailable = engine.available,
                                mpvStatus = engine.statusMessage,
                                dataDir = store.dataDir,
                                audioDir = audioDir,
                                isCustomAudioDir = store.isCustomAudioDir,
                                audioDirAccessible = store.isAudioDirAccessible(),
                                migratingAudioDir = migratingAudioDir,
                                diagnosticsLogs = diagnosticsLogs,
                                currentAppVersion = currentAppVersion,
                                updateInfo = updateInfo,
                                updateDownloadState = updateDownloadState,
                                isCheckingUpdate = checkingUpdate,
                                onCheckUpdates = {
                                    if (checkingUpdate) return@DesktopBackupAndSettingsTab
                                    checkingUpdate = true
                                    scope.launch {
                                        try {
                                            DesktopUpdateChecker.checkLatestRelease(updateHttp, currentAppVersion)
                                                .onSuccess { res ->
                                                    updateInfo = res
                                                    updateBannerDismissed = false
                                                    withContext(Dispatchers.IO) {
                                                        store.saveSecrets {
                                                            it.copy(
                                                                lastUpdateCheckMs = System.currentTimeMillis(),
                                                                cachedUpdateVersion = res.latestVersion,
                                                                cachedUpdateUrl = res.releasePageUrl,
                                                                cachedUpdateAssetUrl = res.matchingAsset?.downloadUrl.orEmpty()
                                                            )
                                                        }
                                                    }
                                                    val msg = when {
                                                        res.rateLimited -> "Лимит GitHub API исчерпан — попробуйте позже"
                                                        res.isNewer -> "Доступна новая версия v${res.latestVersion}"
                                                        else -> "Установлена актуальная версия v$currentAppVersion"
                                                    }
                                                    snackbar.showSnackbar(msg)
                                                }
                                                .onFailure { snackbar.showSnackbar("Проверка обновлений: ${it.message}") }
                                        } finally { checkingUpdate = false }
                                    }
                                },
                                onInstallUpdateInApp = runInstallUpdateInApp,
                                onOpenUpdateUrl = { url -> SystemMediaBridge.openExternalUrl(url) },
                                onOpenAudioDir = {
                                    val opened = SystemMediaBridge.openDirectory(audioDir)
                                    if (!opened) {
                                        scope.launch { snackbar.showSnackbar("Не удалось открыть папку: ${audioDir.absolutePath}") }
                                    }
                                },
                                onCountMigrableTracks = { target -> store.countMigrableTracks(target) },
                                onChangeAudioDir = { target, migrate ->
                                    if (migratingAudioDir) return@DesktopBackupAndSettingsTab
                                    migratingAudioDir = true
                                    scope.launch {
                                        try {
                                            if (migrate) {
                                                engine.pause()
                                                healManager.cancelAll()
                                            }
                                            store.changeAudioDir(target, migrateExisting = migrate)
                                                .onSuccess { res ->
                                                    val msg = if (migrate) {
                                                        "Папка изменена: перенесено ${res.movedCount} треков" +
                                                            if (res.failedCount > 0) " (ошибок: ${res.failedCount})" else ""
                                                    } else {
                                                        "Новая папка сохранена (для новых загрузок)"
                                                    }
                                                    snackbar.showSnackbar(msg)
                                                }
                                                .onFailure { err ->
                                                    snackbar.showSnackbar("Ошибка смены папки: ${err.message}")
                                                }
                                        } finally {
                                            migratingAudioDir = false
                                        }
                                    }
                                },
                                onResetAudioDir = { migrate ->
                                    if (migratingAudioDir) return@DesktopBackupAndSettingsTab
                                    migratingAudioDir = true
                                    scope.launch {
                                        try {
                                            if (migrate) {
                                                engine.pause()
                                                healManager.cancelAll()
                                            }
                                            store.resetAudioDirToDefault(migrateExisting = migrate)
                                                .onSuccess { res ->
                                                    snackbar.showSnackbar(
                                                        if (migrate) "Возвращена стандартная папка (перенесено ${res.movedCount})"
                                                        else "Возвращена стандартная папка (для новых загрузок)"
                                                    )
                                                }
                                                .onFailure { err -> snackbar.showSnackbar("Сброс папки: ${err.message}") }
                                        } finally {
                                            migratingAudioDir = false
                                        }
                                    }
                                },
                                onExportDiagnosticsZip = {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val diagDir = File(store.dataDir, "diagnostics").apply { mkdirs() }
                                                DiagnosticsBundleBuilder.pruneOldBundles(diagDir, maxKeep = 5)
                                                val outZip = File(diagDir, DiagnosticsBundleBuilder.defaultBundleFileName())
                                                val env = DiagnosticsEnvironment(
                                                    appVersion = "v$currentAppVersion",
                                                    platform = "Desktop",
                                                    osInfo = "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
                                                    arch = System.getProperty("os.arch").orEmpty(),
                                                    audioEngineStatus = "libmpv available=${engine.available} (${engine.statusMessage})",
                                                    trackCount = db.tracks.size,
                                                    offlineTrackCount = db.tracks.count { it.isPlayableOffline },
                                                    extraLines = listOf("CustomAudioDir: ${store.isCustomAudioDir} | Accessible: ${store.isAudioDirAccessible()}")
                                                )
                                                DiagnosticsBundleBuilder.exportZipBundle(outZip, env, DiagnosticsLog.fileSink)
                                            }
                                        }
                                        res.onSuccess { zip ->
                                            SystemMediaBridge.revealFileInFileManager(zip)
                                            snackbar.showSnackbar("Пакет диагностики сохранён: ${zip.name}")
                                        }.onFailure { err ->
                                            snackbar.showSnackbar("Ошибка сохранения логов: ${err.message}")
                                        }
                                    }
                                },
                                onCopyDiagnosticsSummary = {
                                    val env = DiagnosticsEnvironment(
                                        appVersion = "v$currentAppVersion",
                                        platform = "Desktop",
                                        osInfo = "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
                                        arch = System.getProperty("os.arch").orEmpty(),
                                        audioEngineStatus = "libmpv available=${engine.available} (${engine.statusMessage})",
                                        trackCount = db.tracks.size,
                                        offlineTrackCount = db.tracks.count { it.isPlayableOffline }
                                    )
                                    val sink = DiagnosticsLog.fileSink
                                    val recent = sink?.readRecentLines(40).orEmpty().ifEmpty { DiagnosticsLog.recentChronological(40) }
                                    val summary = DiagnosticsBundleBuilder.buildSummaryText(env, recent, sink?.readLastCrash())
                                    val ok = SystemMediaBridge.copyToClipboard(summary)
                                    scope.launch {
                                        snackbar.showSnackbar(if (ok) "Краткий отчёт скопирован в буфер обмена" else "Не удалось скопировать в буфер")
                                    }
                                },
                                onOpenGitHubBugReport = {
                                    val env = DiagnosticsEnvironment(
                                        appVersion = "v$currentAppVersion",
                                        platform = "Desktop",
                                        osInfo = "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
                                        arch = System.getProperty("os.arch").orEmpty(),
                                        audioEngineStatus = "libmpv available=${engine.available} (${engine.statusMessage})",
                                        trackCount = db.tracks.size,
                                        offlineTrackCount = db.tracks.count { it.isPlayableOffline }
                                    )
                                    val sink = DiagnosticsLog.fileSink
                                    val recent = sink?.readRecentLines(20).orEmpty().ifEmpty { DiagnosticsLog.recentChronological(20) }
                                    val url = DiagnosticsBundleBuilder.buildGitHubIssueUrl(env, recent, sink?.readLastCrash())
                                    val ok = SystemMediaBridge.openExternalUrl(url)
                                    scope.launch {
                                        if (ok) snackbar.showSnackbar("Открыта форма отчёта на GitHub")
                                        else snackbar.showSnackbar("Не удалось открыть браузер")
                                    }
                                },
                                onClearDiagnosticsLogs = {
                                    DiagnosticsLog.clear()
                                    scope.launch { snackbar.showSnackbar("Журнал диагностики очищен") }
                                },
                                onToggleReplayGain = { en -> store.updateDspSettings(replayGainEnabled = en) },
                                onChangeCrossfadeSec = { sec -> store.updateDspSettings(crossfadeSec = sec) },
                                onUpdateTheme = { tid, spd, inten, dyn ->
                                    store.updateThemeSettings(themeId = tid, fogSpeed = spd, fogIntensity = inten, dynamicCoverFog = dyn)
                                },
                                onExportBackup = { file, pass ->
                                    scope.launch {
                                        val res = withContext(Dispatchers.Default) {
                                            runCatching {
                                                val raw = store.exportBackupJson()
                                                val out = if (!pass.isNullOrEmpty()) {
                                                    val chars = pass.toCharArray()
                                                    try { BackupCrypto.encrypt(raw, chars) } finally { chars.fill('\u0000') }
                                                } else raw
                                                AtomicFiles.writeTextAtomic(file, out)
                                            }
                                        }
                                        res.onSuccess { snackbar.showSnackbar("Бэкап сохранён: ${file.name}") }
                                            .onFailure { snackbar.showSnackbar("Ошибка экспорта: ${it.message}") }
                                    }
                                },
                                onImportBackup = { file, pass ->
                                    scope.launch {
                                        val res = withContext(Dispatchers.Default) {
                                            runCatching {
                                                val raw = file.readText(Charsets.UTF_8)
                                                val plain = if (BackupCrypto.isEncryptedEnvelope(raw)) {
                                                    require(!pass.isNullOrEmpty()) { "Укажите пароль шифрования в поле выше" }
                                                    val chars = pass.toCharArray()
                                                    try { BackupCrypto.decrypt(raw, chars) } finally { chars.fill('\u0000') }
                                                } else raw
                                                store.importBackupJson(plain, mergeOnly = true).getOrThrow()
                                            }
                                        }
                                        res.onSuccess { s -> snackbar.showSnackbar("Импорт: новых ${s.added}, обновлено ${s.kept}") }
                                            .onFailure { snackbar.showSnackbar("Ошибка импорта: ${it.message}") }
                                    }
                                }
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = inspectorOpen && allowInspector,
                        enter = expandHorizontally() + fadeIn(),
                        exit = shrinkHorizontally() + fadeOut()
                    ) {
                        DesktopInspectorPane(
                            player = player,
                            artworkBitmap = currentArtwork?.bitmap,
                            lyrics = currentLyrics,
                            lyricsLoading = lyricsLoading,
                            volume01 = volume01,
                            eqBandsDb = eqBands,
                            mpvAvailable = engine.available,
                            inspectorTab = inspectorTab,
                            onSelectTab = { inspectorTab = it },
                            onSeek = { engine.seekTo(it) },
                            onVolumeChange = onVolumeChange,
                            onSpeedChange = { engine.setPlaybackParameters(it, player.playbackPitch) },
                            onEqBandChange = { idx, dbVal ->
                                val next = eqBands.toMutableList().apply { this[idx] = dbVal }
                                eqBands = next
                                engine.setEqBandsDb(next)
                            },
                            onResetEq = {
                                val zeros = listOf(0f, 0f, 0f, 0f, 0f)
                                eqBands = zeros
                                engine.setEqBandsDb(zeros)
                            }
                        )
                    }
                }
            }

            val curTrack = player.currentTrackId?.let { id -> db.tracks.firstOrNull { it.id == id } }
            val curLiked = curTrack != null && com.savewave.app.mix.DailyMixEngine.trackKey(curTrack.artist, curTrack.title) in db.likedTrackKeys
            DesktopBottomPlayerDock(
                player = player,
                artworkBitmap = currentArtwork?.bitmap,
                isLiked = curLiked,
                volume01 = volume01,
                inspectorOpen = inspectorOpen,
                inspectorTab = inspectorTab,
                onToggleLikeCurrent = { curTrack?.let { store.toggleLike(it) } },
                onTogglePlayPause = { engine.togglePlayPause() },
                onPrev = { engine.previous() },
                onNext = { engine.next() },
                onSeek = { engine.seekTo(it) },
                onToggleShuffle = { engine.setShuffle(!player.shuffleEnabled) },
                onToggleRepeat = { engine.setRepeatAll(!player.repeatAll) },
                onVolumeChange = onVolumeChange,
                onSelectInspectorTab = { t ->
                    inspectorTab = t
                    inspectorOpen = true
                },
                onToggleInspector = { inspectorOpen = !inspectorOpen },
                castDevices = castDevices,
                activeCastDevice = activeCastDevice,
                isDiscoveringCast = isDiscoveringCast,
                onDiscoverCast = discoverCastDevices,
                onPlayOnCast = playOnCastDevice,
                onStopCast = stopCastPlayback
            )
        }

        // Overlay Snackbar above bottom dock (never shifts layout or uses light gray surface)
        val snackPal = LocalDesktopPalette.current
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 114.dp, start = 24.dp, end = 24.dp)
                .widthIn(max = 560.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = RoundedCornerShape(14.dp),
                containerColor = snackPal.colorScheme.surface.copy(alpha = 0.96f),
                contentColor = snackPal.colorScheme.onSurface,
                actionColor = snackPal.colorScheme.primary
            )
        }

        if (isDraggingFiles) {
            val dragShape = RoundedCornerShape(22.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(snackPal.bgTop.copy(alpha = 0.72f))
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .clip(dragShape)
                        .background(snackPal.colorScheme.surface.copy(alpha = 0.94f))
                        .border(2.dp, MaterialTheme.colorScheme.primary, dragShape)
                        .padding(horizontal = 36.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(44.dp)
                    )
                    Text(
                        "Отпустите файлы или папки здесь",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Поддерживаются MP3, FLAC, M4A, Opus, OGG, WAV и плейлисты M3U / M3U8 / CUE",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (showCreatePlaylist) {
            var newName by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showCreatePlaylist = false },
                title = { Text("Новый плейлист") },
                text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Название") }, singleLine = true) },
                confirmButton = {
                    Button(enabled = newName.isNotBlank(), onClick = {
                        val created = store.createPlaylist(newName)
                        if (created != null) {
                            selectedPlaylistId = created.id
                            activeSection = DesktopNavSection.LIBRARY
                            scope.launch { snackbar.showSnackbar("Плейлист «${created.name}» создан") }
                        }
                        showCreatePlaylist = false
                    }) { Text("Создать") }
                },
                dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Отмена") } }
            )
        }

        playlistToRename?.let { targetPl ->
            var editName by remember(targetPl.id) { mutableStateOf(targetPl.name) }
            AlertDialog(
                onDismissRequest = { playlistToRename = null },
                title = { Text("Переименовать плейлист") },
                text = { OutlinedTextField(value = editName, onValueChange = { editName = it }, label = { Text("Название") }, singleLine = true) },
                confirmButton = {
                    Button(enabled = editName.isNotBlank(), onClick = {
                        store.renamePlaylist(targetPl.id, editName)
                        playlistToRename = null
                    }) { Text("Сохранить") }
                },
                dismissButton = { TextButton(onClick = { playlistToRename = null }) { Text("Отмена") } }
            )
        }

        if (showImportDialog) {
            var importTab by remember { mutableIntStateOf(0) }
            var linkText by remember { mutableStateOf("") }
            var ymToken by remember { mutableStateOf(store.loadSecrets().ymOAuthToken) }
            var textPlName by remember { mutableStateOf("Мои треки") }
            var rawTrackList by remember { mutableStateOf("") }
            var importError by remember { mutableStateOf<String?>(null) }
            var authGuideHint by remember(pendingImportAuthHint) { mutableStateOf(pendingImportAuthHint) }

            val applyLinkInput: (String) -> Unit = { incoming ->
                importError = null
                val extracted = if (incoming.contains("access_token=", ignoreCase = true)) {
                    DesktopPlaylistImporter.extractYandexOAuthToken(incoming)
                } else null
                if (extracted != null) {
                    ymToken = extracted
                    linkText = ""
                    authGuideHint = "Токен Яндекс Музыки распознан! Нажмите «Мои лайки ЯМ» или «Импортировать»."
                } else {
                    linkText = incoming
                }
            }
            val applyTokenInput: (String) -> Unit = { incoming ->
                importError = null
                val extracted = DesktopPlaylistImporter.extractYandexOAuthToken(incoming)
                ymToken = extracted ?: incoming
                if (extracted != null && incoming.contains("access_token=", ignoreCase = true)) {
                    authGuideHint = "Токен Яндекс Музыки извлечён из ссылки — можно загружать «Мои лайки ЯМ»!"
                }
            }

            AlertDialog(
                onDismissRequest = { showImportDialog = false; pendingImportAuthHint = null },
                title = { Text("Перенос музыки и импорт") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = importTab == 0, onClick = { importTab = 0; importError = null }, label = { Text("ЯМ / ВК / Ссылка") })
                            FilterChip(selected = importTab == 1, onClick = { importTab = 1; importError = null }, label = { Text("Файл M3U/CUE") })
                            FilterChip(selected = importTab == 2, onClick = { importTab = 2; importError = null }, label = { Text("Списком") })
                        }
                        when (importTab) {
                            0 -> {
                                val hasSavedCdpSession = remember(showImportDialog, authGuideHint) {
                                    DesktopCdpAuthBridge.hasSavedAuthSession(store.dataDir)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Button(
                                        onClick = {
                                            val opened = SystemMediaBridge.openMusicServiceUrl(DesktopPlaylistImporter.YANDEX_OAUTH_URL)
                                            authGuideHint = if (opened) {
                                                "Открыто в вашем обычном браузере (с вашими куками): 1) Нажмите «Разрешить» • 2) Скопируйте адресную строку (#access_token=…) • 3) Нажмите «Вставить и войти» ниже."
                                            } else {
                                                "Не удалось открыть системный браузер — попробуйте «Окно ЯМ (авто)»."
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("ЯМ (ваш браузер)", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    Button(
                                        enabled = !authBusy,
                                        onClick = runAutoLoginVk,
                                        modifier = Modifier.weight(1f)
                                    ) { Text(if (hasSavedCdpSession) "Войти в ВК ✓" else "Войти в ВК", maxLines = 1) }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = SystemMediaBridge.readClipboardText()
                                            val extracted = clip?.let { DesktopPlaylistImporter.extractYandexOAuthToken(it) }
                                            if (extracted != null) {
                                                ymToken = extracted
                                                showImportDialog = false
                                                runImportUrl("likes", extracted)
                                            } else {
                                                importError = "В буфере обмена не найдена ссылка ЯМ с #access_token=. Скопируйте адресную строку после нажатия «Разрешить»."
                                            }
                                        },
                                        modifier = Modifier.weight(1.2f)
                                    ) { Text("Вставить токен ЯМ и войти", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    OutlinedButton(
                                        enabled = !authBusy,
                                        onClick = runAutoLoginYandex,
                                        modifier = Modifier.weight(0.9f)
                                    ) { Text("Окно ЯМ (авто)", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    TextButton(
                                        enabled = !authBusy,
                                        onClick = {
                                            val cleared = DesktopCdpAuthBridge.clearSavedAuthProfile(store.dataDir)
                                            authGuideHint = if (cleared) "Сохранённая сессия окна TuneArk очищена." else "Сохранённой сессии нет."
                                        }
                                    ) { Text("Сброс", maxLines = 1) }
                                }
                                if (authGuideHint != null) {
                                    Text(
                                        authGuideHint!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Text(
                                        "Яндекс Музыка открывается в вашем основном браузере (с вашими куками). Для ВК открывается изолированное окно TuneArk (системный браузер защищает куки) — после первого входа сессия сохраняется.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedTextField(
                                    value = linkText,
                                    onValueChange = applyLinkInput,
                                    label = { Text("Ссылка на плейлист / трек (или URL после входа ЯМ)") },
                                    placeholder = { Text("https://music.yandex.ru/... или https://vk.com/music/...") },
                                    trailingIcon = {
                                        DesktopTooltip("Вставить из буфера обмена") {
                                            IconButton(onClick = {
                                                val clip = SystemMediaBridge.readClipboardText()
                                                if (!clip.isNullOrBlank()) applyLinkInput(clip)
                                                else importError = "Буфер обмена пуст"
                                            }) {
                                                Icon(Icons.Default.ContentPaste, contentDescription = "Вставить")
                                            }
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = ymToken,
                                    onValueChange = applyTokenInput,
                                    label = { Text("Токен ЯМ (опц.: «Мне нравится» и FLAC/320k)") },
                                    trailingIcon = {
                                        DesktopTooltip("Вставить токен или ссылку из браузера") {
                                            IconButton(onClick = {
                                                val clip = SystemMediaBridge.readClipboardText()
                                                if (!clip.isNullOrBlank()) applyTokenInput(clip)
                                                else importError = "Буфер обмена пуст"
                                            }) {
                                                Icon(Icons.Default.ContentPaste, contentDescription = "Вставить токен")
                                            }
                                        }
                                    },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = {
                                            val tok = DesktopPlaylistImporter.extractYandexOAuthToken(ymToken) ?: ymToken.trim()
                                            if (tok.isBlank()) {
                                                importError = "Сначала нажмите «Войти в ЯМ» выше и вставьте ссылку с токеном из браузера."
                                            } else {
                                                showImportDialog = false
                                                runImportUrl("likes", tok)
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Мои лайки ЯМ") }
                                    OutlinedButton(
                                        onClick = {
                                            showImportDialog = false
                                            activeSection = DesktopNavSection.SYNC
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Из Android (ВК/ЯМ)") }
                                }
                            }
                            1 -> {
                                Text(
                                    "Выберите файл плейлиста (.m3u, .m3u8, .cue) или просто перетащите его мышкой в окно TuneArk.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedButton(
                                    onClick = {
                                        val chooser = JFileChooser().apply { dialogTitle = "Выберите M3U / M3U8 / CUE файл" }
                                        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                            showImportDialog = false
                                            chooser.selectedFile?.let(runImportFile)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Выбрать файл (.m3u / .m3u8 / .cue)") }
                            }
                            else -> {
                                Text(
                                    "Вставьте список треков построчно («Исполнитель - Название»), а затем нажмите «Скачать» в библиотеке.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = textPlName,
                                    onValueChange = { textPlName = it; importError = null },
                                    label = { Text("Название плейлиста") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = rawTrackList,
                                    onValueChange = { rawTrackList = it; importError = null },
                                    label = { Text("Исполнитель - Название (по строке на трек)") },
                                    minLines = 4,
                                    maxLines = 7,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        if (!importError.isNullOrBlank()) {
                            Text(
                                importError!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    when (importTab) {
                        0 -> Button(
                            onClick = {
                                val u = linkText.trim()
                                val tok = DesktopPlaylistImporter.extractYandexOAuthToken(ymToken) ?: ymToken.trim()
                                val tokenInLink = if (u.contains("access_token=", ignoreCase = true)) {
                                    DesktopPlaylistImporter.extractYandexOAuthToken(u)
                                } else null
                                when {
                                    tokenInLink != null -> {
                                        showImportDialog = false
                                        runImportUrl("likes", tokenInLink)
                                    }
                                    u.isNotBlank() -> {
                                        showImportDialog = false
                                        runImportUrl(u, tok)
                                    }
                                    tok.isNotBlank() -> {
                                        showImportDialog = false
                                        runImportUrl("likes", tok)
                                    }
                                    else -> {
                                        importError = "Вставьте ссылку на плейлист или нажмите «Войти в ЯМ» выше — пустое поле нельзя импортировать."
                                    }
                                }
                            }
                        ) { Text("Импортировать") }
                        2 -> Button(
                            onClick = {
                                if (rawTrackList.isBlank()) {
                                    importError = "Введите хотя бы одну строку в формате «Исполнитель - Название»."
                                } else {
                                    val n = textPlName
                                    val body = rawTrackList
                                    showImportDialog = false
                                    runImportTextList(n, body)
                                }
                            }
                        ) { Text("Создать и добавить") }
                        else -> Unit
                    }
                },
                dismissButton = { TextButton(onClick = { showImportDialog = false; pendingImportAuthHint = null }) { Text("Закрыть") } }
            )
        }
    }
}
