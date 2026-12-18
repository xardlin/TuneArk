package com.savewave.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.savewave.app.cast.LanMediaStreamServer
import com.savewave.app.network.CrashHandlerInstaller
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.remote.LanWebRemoteServer
import com.savewave.app.remote.LanWebRemoteStatus
import com.savewave.app.remote.RemoteTrackDto
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncServer
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import com.savewave.desktop.media.SystemMediaBridge
import com.savewave.desktop.ui.DesktopSystemTrayBridge
import com.savewave.desktop.ui.SyncNativeWindowChrome
import com.savewave.desktop.ui.TuneArkDesktopApp
import com.savewave.desktop.ui.rememberBrandWindowPainter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.Frame
import java.io.File
import java.net.InetAddress
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

private fun acquireInstanceLock(dataDir: File): Pair<FileChannel, FileLock>? = runCatching {
    dataDir.mkdirs()
    val ch = FileChannel.open(
        File(dataDir, "instance.lock").toPath(),
        StandardOpenOption.CREATE,
        StandardOpenOption.WRITE
    )
    val lock = ch.tryLock()
    if (lock == null) {
        ch.close()
        null
    } else ch to lock
}.getOrNull()

fun main() {
    if (System.getProperty("apple.awt.application.appearance").isNullOrBlank()) {
        System.setProperty("apple.awt.application.appearance", "system")
    }
    val dataDir = DesktopTrackStore.defaultDataDir()
    val logSink = DiagnosticsLog.attachFileSink(File(dataDir, "logs"))
    val appVer = System.getProperty("jpackage.app-version")?.takeIf { it.isNotBlank() } ?: "1.7.0"
    CrashHandlerInstaller.install(logSink) {
        "App: TuneArk Desktop v$appVer | OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}) | JVM: ${System.getProperty("java.version")}"
    }
    DiagnosticsLog.record(
        "APP",
        "Startup TuneArk Desktop v$appVer on ${System.getProperty("os.name")} (${System.getProperty("os.arch")})"
    )
    val instanceGuard = acquireInstanceLock(dataDir) ?: return
    val lockReleased = AtomicBoolean(false)
    val releaseLock: () -> Unit = {
        if (lockReleased.compareAndSet(false, true)) {
            runCatching { instanceGuard.second.release() }
            runCatching { instanceGuard.first.close() }
        }
    }
    Runtime.getRuntime().addShutdownHook(Thread { releaseLock() })

    application {
    val store = remember { DesktopTrackStore() }
    val engine = remember { LibMpvPlaybackEngine() }
    val discovery = remember {
        val hostName = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("Desktop")
        LanDiscovery(deviceNameProvider = { "TuneArk ($hostName)" }).apply { startListener() }
    }
    val serverStatusFlow = remember { MutableStateFlow(LanServerStatus()) }
    val lanServer = remember {
        LanSyncServer(
            manifestProvider = { store.buildLanManifest() },
            trackFileProvider = { tid -> store.resolveLocalFile(tid) },
            onStatusChanged = { st -> serverStatusFlow.value = st }
        )
    }
    val webRemoteStatusFlow = remember { MutableStateFlow(LanWebRemoteStatus()) }
    val castMediaServer = remember { LanMediaStreamServer() }
    val webRemoteServer = remember {
        LanWebRemoteServer(
            stateProvider = { engine.state.value },
            tracksProvider = {
                store.state.value.tracks
                    .filter { it.isPlayableOffline && !it.localPath.isNullOrBlank() }
                    .map { RemoteTrackDto(it.id, it.artist, it.title, it.durationSec) }
            },
            trackFileProvider = { tid -> store.resolveLocalFile(tid) },
            allowedRootsProvider = {
                (listOf(store.audioDir) + store.state.value.tracks.mapNotNull { it.localPath?.let { p -> File(p).parentFile } }).distinct()
            },
            onControlCommand = { action, trackId ->
                when (action) {
                    "toggle" -> engine.togglePlayPause()
                    "play" -> if (!engine.state.value.isPlaying) engine.togglePlayPause()
                    "pause" -> engine.pause()
                    "next" -> engine.next()
                    "prev" -> engine.previous()
                    "playTrack" -> {
                        val list = store.state.value.tracks.filter { it.isPlayableOffline }
                        val idx = list.indexOfFirst { it.id == trackId }
                        if (idx >= 0) engine.playQueue(list, idx)
                    }
                }
            },
            onStatusChanged = { st -> webRemoteStatusFlow.value = st }
        )
    }
    var volume01 by remember { mutableFloatStateOf(1.0f) }
    var searchFocusSignal by remember { mutableIntStateOf(0) }
    var textInputActive by remember { mutableStateOf(false) }
    var currentArtworkPath by remember { mutableStateOf<String?>(null) }
    val db by store.state.collectAsState()
    val playerState by engine.state.collectAsState()
    val appIconPainter = rememberBrandWindowPainter()
    val windowState = rememberWindowState(width = 1280.dp, height = 800.dp)
    val shutdownOnce = remember { AtomicBoolean(false) }
    val raiseWindowRef = remember { arrayOf<() -> Unit>({}) }
    val osMediaSessionRef = remember { arrayOfNulls<com.savewave.desktop.media.OsMediaSessionHandle>(1) }

    val onVolUpdate: (Float) -> Unit = { v ->
        volume01 = v
        engine.setVolume(v)
    }

    val disposeResources: () -> Unit = remember {
        {
            if (shutdownOnce.compareAndSet(false, true)) {
                osMediaSessionRef[0]?.dispose()
                castMediaServer.stop()
                webRemoteServer.stop()
                discovery.stopAll()
                lanServer.stop()
                engine.release()
                releaseLock()
            }
        }
    }
    val shutdownApp: () -> Unit = remember {
        {
            disposeResources()
            exitApplication()
        }
    }
    val osMediaSession = remember {
        SystemMediaBridge.startOsMediaSession(
            engine = engine,
            onRaiseWindow = { raiseWindowRef[0]() },
            onQuitApp = { EventQueue.invokeLater { shutdownApp() } },
            onVolumeChange = { v -> EventQueue.invokeLater { onVolUpdate(v) } }
        ).also { osMediaSessionRef[0] = it }
    }
    DisposableEffect(Unit) {
        onDispose { disposeResources() }
    }

    LaunchedEffect(playerState.currentTrackId, playerState.isPlaying, playerState.title, playerState.artist, playerState.durationMs, currentArtworkPath, volume01) {
        val album = playerState.currentTrackId?.let { id -> db.tracks.firstOrNull { it.id == id }?.albumName }
        osMediaSession.update(playerState, album, currentArtworkPath, volume01)
    }

    Window(
        onCloseRequest = shutdownApp,
        title = "TuneArk",
        icon = appIconPainter,
        state = windowState,
        onPreviewKeyEvent = { evt ->
            SystemMediaBridge.handleKeyEvent(
                event = evt,
                engine = engine,
                currentVolume01 = volume01,
                onVolumeChange = onVolUpdate,
                isTextInputFocused = textInputActive,
                onFocusSearch = { searchFocusSignal++ }
            )
        }
    ) {
        LaunchedEffect(window) {
            window.minimumSize = Dimension(980, 640)
            raiseWindowRef[0] = {
                EventQueue.invokeLater {
                    window.isVisible = true
                    window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                    window.toFront()
                    window.requestFocus()
                }
            }
        }
        SyncNativeWindowChrome(window = window, themeId = db.effectiveTheme)
        DesktopSystemTrayBridge(
            onToggleShow = {
                EventQueue.invokeLater {
                    if (window.isVisible) {
                        window.isVisible = false
                    } else {
                        window.isVisible = true
                        window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                        window.toFront()
                        window.requestFocus()
                    }
                }
            },
            onTogglePlayPause = { engine.togglePlayPause() },
            onNext = { engine.next() },
            onExitApp = { EventQueue.invokeLater { shutdownApp() } }
        )
        TuneArkDesktopApp(
            store = store,
            engine = engine,
            discovery = discovery,
            lanServer = lanServer,
            serverStatusFlow = serverStatusFlow,
            webRemoteServer = webRemoteServer,
            webRemoteStatusFlow = webRemoteStatusFlow,
            castMediaServer = castMediaServer,
            brandIcon = appIconPainter,
            volume01 = volume01,
            animateFog = !windowState.isMinimized,
            hostWindow = window,
            searchFocusRequestSignal = searchFocusSignal,
            onTextInputActiveChanged = { textInputActive = it },
            onArtworkPathChanged = { currentArtworkPath = it },
            onRequestExitApp = { EventQueue.invokeLater { shutdownApp() } },
            onVolumeChange = onVolUpdate
        )
    }
    }
}
