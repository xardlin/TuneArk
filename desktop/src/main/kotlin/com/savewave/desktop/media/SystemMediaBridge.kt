package com.savewave.desktop.media

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.savewave.app.network.DesktopUpdateChecker
import com.savewave.app.player.PlaybackEngine
import com.savewave.app.player.PlaybackEngineState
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
            os.contains("win") -> "Windows: SMTC (системный виджет + экран блокировки + обложка), глобальные медиа-клавиши, Ctrl+F"
            os.contains("mac") -> "macOS: горячие клавиши окна (Space, Ctrl+F, Ctrl+←/→/↑/↓)"
            else -> "Linux: MPRIS2 D-Bus (виджет рабочего стола + обложка), горячие клавиши, Ctrl+F"
        }
    }

    fun handleKeyEvent(
        event: KeyEvent,
        engine: PlaybackEngine,
        currentVolume01: Float,
        onVolumeChange: (Float) -> Unit,
        isTextInputFocused: Boolean = false,
        onFocusSearch: () -> Unit = {}
    ): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when {
            event.key == Key.F && event.isCtrlPressed -> {
                onFocusSearch()
                true
            }
            event.key == Key.Spacebar && !event.isCtrlPressed && !isTextInputFocused -> {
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
        return browseUriInternal(url)
    }

    private val ALLOWED_MUSIC_AUTH_HOSTS = setOf(
        "oauth.yandex.ru",
        "music.yandex.ru",
        "vk.com",
        "m.vk.com",
        "id.vk.com"
    )

    fun openMusicServiceUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (host !in ALLOWED_MUSIC_AUTH_HOSTS) return false
        return browseUriInternal(uri.toString())
    }

    fun readClipboardText(): String? = runCatching {
        val cb = java.awt.Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(java.awt.datatransfer.DataFlavor.stringFlavor)) {
            (cb.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String)?.trim()
        } else null
    }.getOrNull()

    fun copyToClipboard(text: String): Boolean = runCatching {
        val cb = java.awt.Toolkit.getDefaultToolkit().systemClipboard
        cb.setContents(java.awt.datatransfer.StringSelection(text), null)
        true
    }.getOrDefault(false)

    fun openDirectory(dir: java.io.File): Boolean {
        val target = dir.apply { mkdirs() }
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        return runCatching {
            when {
                os.contains("win") -> {
                    ProcessBuilder(listOf("explorer.exe", target.absolutePath)).start()
                    true
                }
                os.contains("mac") -> {
                    ProcessBuilder(listOf("open", target.absolutePath)).start()
                    true
                }
                Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN) -> {
                    Desktop.getDesktop().open(target)
                    true
                }
                else -> {
                    ProcessBuilder(listOf("xdg-open", target.absolutePath)).start()
                    true
                }
            }
        }.getOrDefault(false)
    }

    fun revealFileInFileManager(file: java.io.File): Boolean {
        if (!file.exists()) return false
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        return runCatching {
            when {
                os.contains("win") -> {
                    ProcessBuilder(listOf("explorer.exe", "/select,${file.absolutePath}")).start()
                    true
                }
                os.contains("mac") -> {
                    ProcessBuilder(listOf("open", "-R", file.absolutePath)).start()
                    true
                }
                else -> {
                    openDirectory(file.parentFile ?: file)
                }
            }
        }.getOrDefault(false)
    }

    private fun browseUriInternal(url: String): Boolean {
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

    fun startOsMediaSession(
        engine: PlaybackEngine,
        onRaiseWindow: () -> Unit = {},
        onQuitApp: () -> Unit = {},
        onVolumeChange: (Float) -> Unit = {}
    ): OsMediaSessionHandle {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        return when {
            os.contains("win") -> {
                val fallbackKeys = startGlobalMediaKeys(engine)
                val smtc = WindowsSmtcBridge(
                    engine = engine,
                    onReadyCallback = {
                        // Once Windows SMTC is live, release RegisterHotKey so hardware media keys don't double-fire.
                        fallbackKeys.dispose()
                    }
                )
                val started = smtc.start()
                object : OsMediaSessionHandle {
                    override fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?, volume01: Float) {
                        if (started) smtc.update(state, albumName, artworkFilePath)
                    }
                    override fun dispose() {
                        smtc.dispose()
                        fallbackKeys.dispose()
                    }
                }
            }
            os.startsWith("linux") -> {
                val mpris = LinuxMprisBridge(
                    engine = engine,
                    onRaiseWindow = onRaiseWindow,
                    onQuitApp = onQuitApp,
                    onVolumeChange = onVolumeChange
                )
                val started = mpris.start()
                object : OsMediaSessionHandle {
                    override fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?, volume01: Float) {
                        if (started) mpris.update(state, albumName, artworkFilePath, volume01)
                    }
                    override fun dispose() {
                        mpris.dispose()
                    }
                }
            }
            else -> OsMediaSessionHandle.NOOP
        }
    }
}

interface OsMediaSessionHandle {
    fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?, volume01: Float)
    fun dispose()
    companion object {
        val NOOP = object : OsMediaSessionHandle {
            override fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?, volume01: Float) {}
            override fun dispose() {}
        }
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
