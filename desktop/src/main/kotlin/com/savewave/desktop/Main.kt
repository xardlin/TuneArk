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
import com.savewave.app.sync.LanDiscovery
import com.savewave.app.sync.LanServerStatus
import com.savewave.app.sync.LanSyncServer
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import com.savewave.desktop.media.SystemMediaBridge
import com.savewave.desktop.ui.TuneArkDesktopApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.InetAddress

fun main() = application {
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
    var volume01 by remember { mutableFloatStateOf(1.0f) }

    Window(
        onCloseRequest = {
            discovery.stopAll()
            lanServer.stop()
            engine.release()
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
            volume01 = volume01,
            onVolumeChange = { v ->
                volume01 = v
                engine.setVolume(v)
            }
        )
    }
}
