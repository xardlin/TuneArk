package com.savewave.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.savewave.app.cast.LanMediaStreamServer
import com.savewave.app.remote.LanWebRemoteServer
import com.savewave.app.remote.LanWebRemoteStatus
import com.savewave.app.remote.RemoteTrackDto
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncServer
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import com.savewave.desktop.media.SystemMediaBridge
import com.savewave.desktop.ui.TuneArkDesktopApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.InetAddress
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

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
    val instanceGuard = acquireInstanceLock(DesktopTrackStore.defaultDataDir()) ?: return
    val releaseLock: () -> Unit = {
        runCatching { instanceGuard.second.release() }
        runCatching { instanceGuard.first.close() }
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
    val globalMediaKeys = remember {
        val h = SystemMediaBridge.startGlobalMediaKeys(engine)
        Runtime.getRuntime().addShutdownHook(Thread { h.dispose() })
        h
    }

    Window(
        onCloseRequest = {
            globalMediaKeys.dispose()
            castMediaServer.stop()
            webRemoteServer.stop()
            discovery.stopAll()
            lanServer.stop()
            engine.release()
            releaseLock()
            exitApplication()
        },
        title = "TuneArk Desktop",
        state = rememberWindowState(width = 1180.dp, height = 760.dp),
        onPreviewKeyEvent = { evt ->
            SystemMediaBridge.handleKeyEvent(
                event = evt,
                engine = engine,
                currentVolume01 = volume01,
                onVolumeChange = { v ->
                    volume01 = v
                    engine.setVolume(v)
                }
            )
        }
    ) {
        TuneArkDesktopApp(
            store = store,
            engine = engine,
            discovery = discovery,
            lanServer = lanServer,
            serverStatusFlow = serverStatusFlow,
            webRemoteServer = webRemoteServer,
            webRemoteStatusFlow = webRemoteStatusFlow,
            castMediaServer = castMediaServer,
            volume01 = volume01,
            onVolumeChange = { v ->
                volume01 = v
                engine.setVolume(v)
            }
        )
    }
    }
}
