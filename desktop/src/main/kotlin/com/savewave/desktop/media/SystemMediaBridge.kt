package com.savewave.desktop.media

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.savewave.app.network.DesktopUpdateChecker
import com.savewave.app.player.PlaybackEngine
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.win32.StdCallLibrary
import java.awt.Desktop
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object SystemMediaBridge {

    fun osIntegrationSummary(): String {
        val os = System.getProperty("os.name").lowercase(Locale.US)
        return when {
            os.contains("win") -> "Windows: глобальные медиа-клавиши (Play/Pause/Next/Prev) + клавиши окна"
            os.contains("mac") -> "macOS: горячие клавиши окна (Space, Ctrl+←/→/↑/↓)"
            else -> "Linux: горячие клавиши окна (Space, Ctrl+←/→/↑/↓)"
        }
    }

    fun handleKeyEvent(
        event: KeyEvent,
        engine: PlaybackEngine,
        currentVolume01: Float,
        onVolumeChange: (Float) -> Unit
    ): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when {
            event.key == Key.Spacebar && !event.isCtrlPressed -> {
                engine.togglePlayPause()
                true
            }
            event.key == Key.DirectionRight && event.isCtrlPressed -> {
                engine.next()
                true
            }
            event.key == Key.DirectionLeft && event.isCtrlPressed -> {
                engine.previous()
                true
            }
            event.key == Key.DirectionUp && event.isCtrlPressed -> {
                onVolumeChange((currentVolume01 + 0.05f).coerceIn(0f, 1f))
                true
            }
            event.key == Key.DirectionDown && event.isCtrlPressed -> {
                onVolumeChange((currentVolume01 - 0.05f).coerceIn(0f, 1f))
                true
            }
            else -> false
        }
    }

    fun openExternalUrl(url: String): Boolean {
        if (!DesktopUpdateChecker.isAllowedGitHubUrl(url)) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val os = System.getProperty("os.name").lowercase(Locale.US)
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(uri)
                true
            } else if (!os.contains("win") && !os.contains("mac")) {
                ProcessBuilder(listOf("xdg-open", url)).start()
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun startGlobalMediaKeys(engine: PlaybackEngine): GlobalMediaKeysHandle {
        if (System.getProperty("tuneark.mediaKeys")?.equals("false", ignoreCase = true) == true) {
            return GlobalMediaKeysHandle.NOOP
        }
        val os = System.getProperty("os.name").lowercase(Locale.US)
        if (!os.contains("win")) return GlobalMediaKeysHandle.NOOP
        return WindowsGlobalMediaKeys(engine).apply { start() }
    }
}

interface GlobalMediaKeysHandle {
    fun dispose()
    companion object {
        val NOOP = object : GlobalMediaKeysHandle { override fun dispose() {} }
    }
}

@Suppress("FunctionName")
private interface WinUser32Media : StdCallLibrary {
    fun RegisterHotKey(hWnd: Pointer?, id: Int, fsModifiers: Int, vk: Int): Boolean
    fun UnregisterHotKey(hWnd: Pointer?, id: Int): Boolean
    fun GetMessageW(lpMsg: WinMsg, hWnd: Pointer?, wMsgFilterMin: Int, wMsgFilterMax: Int): Int
    fun PostThreadMessageW(idThread: Int, msg: Int, wParam: Pointer?, lParam: Pointer?): Boolean
}

@Suppress("FunctionName")
private interface WinKernel32Media : StdCallLibrary {
    fun GetCurrentThreadId(): Int
}

@Structure.FieldOrder("hwnd", "message", "wParam", "lParam", "time", "ptX", "ptY")
open class WinMsg : Structure() {
    @JvmField var hwnd: Pointer? = null
    @JvmField var message: Int = 0
    @JvmField var wParam: Pointer? = null
    @JvmField var lParam: Pointer? = null
    @JvmField var time: Int = 0
    @JvmField var ptX: Int = 0
    @JvmField var ptY: Int = 0
}

private class WindowsGlobalMediaKeys(private val engine: PlaybackEngine) : GlobalMediaKeysHandle {
    private val active = AtomicBoolean(true)
    @Volatile private var nativeThreadId: Int = 0
    private var worker: Thread? = null

    fun start() {
        val t = Thread({
            val registeredIds = mutableListOf<Int>()
            var user32: WinUser32Media? = null
            try {
                val u32 = Native.load("user32", WinUser32Media::class.java)
                val k32 = Native.load("kernel32", WinKernel32Media::class.java)
                user32 = u32
                nativeThreadId = k32.GetCurrentThreadId()
                if (!active.get()) return@Thread
                listOf(1 to 0xB3, 2 to 0xB0, 3 to 0xB1, 4 to 0xB2).forEach { (id, vk) ->
                    if (u32.RegisterHotKey(null, id, 0x4000, vk)) registeredIds += id
                }
                if (registeredIds.isEmpty()) return@Thread
                val msg = WinMsg()
                while (active.get() && u32.GetMessageW(msg, null, 0, 0) > 0) {
                    if (msg.message == 0x0312) {
                        when (Pointer.nativeValue(msg.wParam).toInt()) {
                            1 -> engine.togglePlayPause()
                            2 -> engine.next()
                            3 -> engine.previous()
                            4 -> engine.pause()
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                user32?.let { u32 -> registeredIds.forEach { id -> runCatching { u32.UnregisterHotKey(null, id) } } }
            }
        }, "TuneArkWinMediaKeys").apply {
            isDaemon = true
            start()
        }
        worker = t
    }

    override fun dispose() {
        if (!active.compareAndSet(true, false)) return
        val tid = nativeThreadId
        if (tid != 0) {
            runCatching { Native.load("user32", WinUser32Media::class.java).PostThreadMessageW(tid, 0x0012, null, null) }
        }
        runCatching { worker?.join(300L) }
    }
}
