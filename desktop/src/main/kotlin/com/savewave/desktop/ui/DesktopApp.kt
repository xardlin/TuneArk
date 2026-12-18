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
import com.savewave.app.crypto.BackupCrypto
import com.savewave.app.data.AtomicFiles
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncClient
import com.savewave.app.sync.LanSyncServer
import com.savewave.desktop.DesktopTrackStore
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress

@Composable
fun TuneArkDesktopApp(
    store: DesktopTrackStore,
    engine: LibMpvPlaybackEngine,
    discovery: LanDiscovery,
    lanServer: LanSyncServer,
    serverStatusFlow: StateFlow<LanServerStatus>,
    volume01: Float,
    onVolumeChange: (Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val db by store.state.collectAsState()
    val player by engine.state.collectAsState()
    val peers by discovery.peers.collectAsState()
    val serverStatus by serverStatusFlow.collectAsState()

    var tabIndex by remember { mutableIntStateOf(0) }
    var isSyncing by remember { mutableStateOf(false) }
    var eqBands by remember { mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f)) }
    val localIp = remember { LanDiscovery.findLocalLanIpv4() }

    LaunchedEffect(db.replayGainEnabled) {
        engine.setReplayGainEnabled(db.replayGainEnabled)
    }

    MaterialTheme(colorScheme = TuneArkDesktopColors) {
        DesktopLiquidBackdrop {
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
                                onToggleLike = { tr -> store.toggleLike(tr) }
                            )
                            1 -> DesktopInsightsTab(db)
                            2 -> DesktopLanSyncTab(
                                serverStatus = serverStatus,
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
                                }
                            )
                            else -> DesktopBackupAndSettingsTab(
                                db = db,
                                mpvAvailable = engine.available,
                                mpvStatus = engine.statusMessage,
                                dataDir = store.dataDir,
                                onToggleReplayGain = { en -> store.updateDspSettings(replayGainEnabled = en) },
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
}
