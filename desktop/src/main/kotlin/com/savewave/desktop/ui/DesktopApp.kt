package com.savewave.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import com.savewave.desktop.importer.DesktopPlaylistImporter
import com.savewave.desktop.media.DesktopArtworkAndLyrics
import com.savewave.desktop.media.DesktopArtworkData
import com.savewave.desktop.media.DesktopLyricsResult
import com.savewave.desktop.media.SystemMediaBridge
import kotlinx.coroutines.Dispatchers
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
    volume01: Float,
    onVolumeChange: (Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val db by store.state.collectAsState()
    val player by engine.state.collectAsState()
    val peers by discovery.peers.collectAsState()
    val serverStatus by serverStatusFlow.collectAsState()
    val webRemoteStatus by webRemoteStatusFlow.collectAsState()

    var tabIndex by remember { mutableIntStateOf(0) }
    var isSyncing by remember { mutableStateOf(false) }
    var cloudBusy by remember { mutableStateOf(false) }
    var castDevices by remember { mutableStateOf<List<LanCastDevice>>(emptyList()) }
    var activeCastDevice by remember { mutableStateOf<LanCastDevice?>(null) }
    val cloudClient = remember { CloudSyncClient() }
    val dlnaClient = remember { DlnaCastClient() }
    val googleCastClient = remember { GoogleCastV2Client() }
    val artworkLyricsRepo = remember { DesktopArtworkAndLyrics(store.dataDir) }
    val playlistImporter = remember { DesktopPlaylistImporter() }
    val updateHttp = remember { OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build() }
    var updateInfo by remember { mutableStateOf<DesktopReleaseCheckResult?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var currentArtwork by remember { mutableStateOf<DesktopArtworkData?>(null) }
    var currentLyrics by remember { mutableStateOf(DesktopLyricsResult()) }
    var lyricsLoading by remember { mutableStateOf(false) }
    val currentAppVersion = "1.2.0"
    var eqBands by remember { mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f)) }
    val localIp = remember { LanDiscovery.findLocalLanIpv4() }

    LaunchedEffect(Unit) {
        val sec = withContext(Dispatchers.IO) { store.loadSecrets() }
        val now = System.currentTimeMillis()
        if (now - sec.lastUpdateCheckMs < 86_400_000L && sec.cachedUpdateVersion.isNotBlank()) {
            if (DesktopUpdateChecker.isNewerVersion(sec.cachedUpdateVersion, currentAppVersion)) {
                updateInfo = DesktopReleaseCheckResult(
                    latestVersion = sec.cachedUpdateVersion,
                    isNewer = true,
                    releasePageUrl = sec.cachedUpdateUrl.ifBlank { "https://github.com/xardlin/TuneArk/releases" },
                    matchingAsset = sec.cachedUpdateAssetUrl.takeIf { it.isNotBlank() }?.let { DesktopReleaseAsset("TuneArk", it) },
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
            googleCastClient.disconnect()
            artworkLyricsRepo.close()
        }
    }

    LaunchedEffect(player.currentTrackId, db.tracks.size) {
        val tr = player.currentTrackId?.let { id -> db.tracks.firstOrNull { it.id == id } }
        if (tr == null) {
            currentArtwork = null
            currentLyrics = DesktopLyricsResult()
            lyricsLoading = false
            return@LaunchedEffect
        }
        lyricsLoading = true
        try {
            coroutineScope {
                val artJob = async { artworkLyricsRepo.loadArtwork(tr) }
                val lyrJob = async { artworkLyricsRepo.loadLyrics(tr) }
                currentArtwork = artJob.await()
                currentLyrics = lyrJob.await()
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

    DesktopLiquidBackdrop(
        themeId = db.effectiveTheme,
        fogSpeed = db.effectiveFogSpeed,
        fogIntensity = db.effectiveFogIntensity,
        dynamicGlowTint = dynamicTint
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DesktopGlassCard(modifier = Modifier.width(92.dp).fillMaxHeight()) {
                        NavigationRail(containerColor = Color.Transparent) {
                            Text(
                                "TuneArk",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 12.dp)
                            )
                            listOf(
                                Triple(0, "Треки", Icons.Default.LibraryMusic),
                                Triple(1, "Инсайты", Icons.Default.BarChart),
                                Triple(2, "LAN Sync", Icons.Default.CloudSync),
                                Triple(3, "Настройки", Icons.Default.Settings)
                            ).forEach { (idx, label, icon) ->
                                NavigationRailItem(
                                    selected = tabIndex == idx,
                                    onClick = { tabIndex = idx },
                                    icon = { Icon(icon, contentDescription = label) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1.25f).fillMaxHeight()) {
                        when (tabIndex) {
                            0 -> DesktopLibraryTab(
                                db = db,
                                currentTrackId = player.currentTrackId,
                                onScanFolder = { folder ->
                                    scope.launch {
                                        val added = store.scanLocalFolder(folder)
                                        snackbar.showSnackbar("Сканирование завершено: добавлено треков $added")
                                    }
                                },
                                onPlayQueue = { list, idx -> engine.playQueue(list, idx) },
                                onToggleLike = { tr -> store.toggleLike(tr) },
                                onCreatePlaylist = { name ->
                                    val created = store.createPlaylist(name)
                                    scope.launch { snackbar.showSnackbar(if (created != null) "Плейлист «${created.name}» создан" else "Укажите название") }
                                },
                                onRenamePlaylist = { pid, newName -> store.renamePlaylist(pid, newName) },
                                onDeletePlaylist = { pid ->
                                    val removed = store.deletePlaylist(pid)
                                    scope.launch { snackbar.showSnackbar("Плейлист удалён (треков: $removed)") }
                                },
                                onRemoveTrack = { tid -> store.removeTrack(tid) },
                                onAddTrackToPlaylist = { tid, pid ->
                                    if (store.addTrackToPlaylist(tid, pid, copy = true)) {
                                        scope.launch { snackbar.showSnackbar("Трек скопирован в плейлист") }
                                    }
                                },
                                isImporting = isImporting,
                                onImportUrl = { rawUrl ->
                                    if (isImporting) return@DesktopLibraryTab
                                    isImporting = true
                                    scope.launch {
                                        try {
                                            playlistImporter.importUrl(rawUrl).onSuccess { (pl, tracks) ->
                                                val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                                                snackbar.showSnackbar("Импортирован «${pl.name}»: +${s.added} треков")
                                            }.onFailure { snackbar.showSnackbar("Импорт: ${it.message}") }
                                        } finally { isImporting = false }
                                    }
                                },
                                onImportPlaylistFile = { file ->
                                    if (isImporting) return@DesktopLibraryTab
                                    isImporting = true
                                    scope.launch {
                                        try {
                                            playlistImporter.importPlaylistFile(file).onSuccess { (pl, tracks) ->
                                                val s = withContext(Dispatchers.IO) { store.upsertImportedPlaylist(pl, tracks) }
                                                snackbar.showSnackbar("Импортирован «${pl.name}»: +${s.added} треков")
                                            }.onFailure { snackbar.showSnackbar("Файл: ${it.message}") }
                                        } finally { isImporting = false }
                                    }
                                }
                            )
                            1 -> DesktopInsightsTab(db)
                            2 -> DesktopLanSyncTab(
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
                                onDiscoverCast = {
                                    scope.launch {
                                        val list = coroutineScope {
                                            val a = async { dlnaClient.discoverDevices(2200) }
                                            val b = async { MdnsCastDiscovery.discover(2200) }
                                            (a.await() + b.await()).distinctBy { it.id }
                                        }
                                        castDevices = list
                                        snackbar.showSnackbar("Найдено устройств трансляции: ${list.size}")
                                    }
                                },
                                onPlayOnCast = { dev ->
                                    scope.launch {
                                        val track = player.currentTrackId?.let { id -> store.state.value.tracks.firstOrNull { it.id == id } }
                                            ?: store.state.value.tracks.firstOrNull { it.isPlayableOffline }
                                        val f = track?.localPath?.let { File(it) }?.takeIf { it.isFile }
                                        val ip = localIp ?: LanDiscovery.findLocalLanIpv4()
                                        if (track == null || f == null || ip == null) {
                                            snackbar.showSnackbar("Нет локального трека или Wi-Fi сети для трансляции")
                                            return@launch
                                        }
                                        val url = castMediaServer.registerSingleTrack(ip, track.id, FileCastMediaSource(f)) ?: return@launch
                                        val ref = LanCastTrackRef(track.id, track.title, track.artist, track.albumName, track.durationSec)
                                        engine.pause()
                                        val res = if (dev.protocol == LanCastProtocol.DLNA) {
                                            dlnaClient.playMedia(dev, url, ref)
                                        } else {
                                            googleCastClient.connect(dev).fold(onSuccess = { googleCastClient.loadAndPlay(url, ref) }, onFailure = { Result.failure(it) })
                                        }
                                        res.onSuccess { activeCastDevice = dev; snackbar.showSnackbar("Трансляция на ${dev.name}") }
                                            .onFailure { snackbar.showSnackbar("Cast: ${it.message}") }
                                    }
                                },
                                onStopCast = {
                                    val dev = activeCastDevice ?: return@DesktopLanSyncTab
                                    castMediaServer.clearSession()
                                    scope.launch {
                                        if (dev.protocol == LanCastProtocol.DLNA) dlnaClient.stop(dev) else googleCastClient.disconnect()
                                        activeCastDevice = null
                                    }
                                }
                            )
                            else -> DesktopBackupAndSettingsTab(
                                db = db,
                                mpvAvailable = engine.available,
                                mpvStatus = engine.statusMessage,
                                dataDir = store.dataDir,
                                currentAppVersion = currentAppVersion,
                                updateInfo = updateInfo,
                                isCheckingUpdate = checkingUpdate,
                                onCheckUpdates = {
                                    if (checkingUpdate) return@DesktopBackupAndSettingsTab
                                    checkingUpdate = true
                                    scope.launch {
                                        try {
                                            DesktopUpdateChecker.checkLatestRelease(updateHttp, currentAppVersion)
                                                .onSuccess { res ->
                                                    updateInfo = res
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
                                onOpenUpdateUrl = { url -> SystemMediaBridge.openExternalUrl(url) },
                                onToggleReplayGain = { en -> store.updateDspSettings(replayGainEnabled = en) },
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

                    DesktopNowPlayingPane(
                        player = player,
                        artworkBitmap = currentArtwork?.bitmap,
                        lyrics = currentLyrics,
                        lyricsLoading = lyricsLoading,
                        volume01 = volume01,
                        eqBandsDb = eqBands,
                        mpvAvailable = engine.available,
                        onTogglePlayPause = { engine.togglePlayPause() },
                        onPrev = { engine.previous() },
                        onNext = { engine.next() },
                        onSeek = { engine.seekTo(it) },
                        onToggleShuffle = { engine.setShuffle(!player.shuffleEnabled) },
                        onToggleRepeat = { engine.setRepeatAll(!player.repeatAll) },
                        onVolumeChange = onVolumeChange,
                        onSpeedChange = { engine.setPlaybackParameters(it, player.playbackPitch) },
                        onEqBandChange = { idx, dbVal ->
                            val next = eqBands.toMutableList().apply { this[idx] = dbVal }
                            eqBands = next
                            engine.setEqBandsDb(next)
                        },
                        modifier = Modifier.weight(0.85f)
                    )
                }
                SnackbarHost(snackbar)
            }
        }
    }
