package com.savewave.desktop.media

import com.savewave.app.player.PlaybackEngine
import com.savewave.app.player.PlaybackEngineState
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
internal data class SmtcPayload(
    val status: String,
    val title: String,
    val artist: String,
    val album: String,
    val artPath: String
)

/**
 * Isolated Windows 10/11 System Media Transport Controls (SMTC) bridge.
 * Runs a single persistent PowerShell WinRT helper over UTF-8 stdin/stdout JSON so a WinRT error
 * can never crash the JVM. Uses a compiled .NET delegate for thread-safe ButtonPressed callbacks
 * and exits cleanly on stdin EOF.
 */
class WindowsSmtcBridge(
    private val engine: PlaybackEngine,
    private val onReadyCallback: () -> Unit = {}
) {
    private val json = Json { encodeDefaults = true }
    private val active = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    private val writerExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TuneArk-SMTC-Out").apply { isDaemon = true }
    }

    @Volatile private var process: Process? = null
    @Volatile private var stdinWriter: BufferedWriter? = null
    @Volatile private var lastPayloadJson: String? = null
    @Volatile private var pendingPayloadJson: String? = null

    val isReady: Boolean get() = ready.get()

    fun start(): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        if (!os.contains("win")) return false
        if (System.getProperty("tuneark.smtc")?.equals("false", ignoreCase = true) == true) return false
        if (!active.compareAndSet(false, true)) return true

        val encoded = Base64.getEncoder().encodeToString(PS_SMTC_SCRIPT.toByteArray(StandardCharsets.UTF_16LE))
        val pb = ProcessBuilder(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-WindowStyle", "Hidden",
            "-ExecutionPolicy", "Bypass",
            "-EncodedCommand", encoded
        )
        return runCatching {
            val proc = pb.start()
            process = proc
            stdinWriter = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))

            // Drain stderr so pipe buffer can never deadlock the helper
            Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8)).use { br ->
                        while (br.readLine() != null) { /* discard */ }
                    }
                }
            }, "TuneArk-SMTC-Err").apply { isDaemon = true; start() }

            // Read READY & BTN:* events from stdout; mark inactive on unexpected EOF
            Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8)).use { br ->
                        while (active.get()) {
                            val line = br.readLine() ?: break
                            when {
                                line == "READY" -> {
                                    if (ready.compareAndSet(false, true)) {
                                        onReadyCallback()
                                        val queued = pendingPayloadJson
                                        pendingPayloadJson = null
                                        queued?.let { sendLineAsync(it) }
                                    }
                                }
                                line.startsWith("BTN:") -> handleButtonEvent(line.removePrefix("BTN:").trim())
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    ready.set(false)
                    active.set(false)
                    runCatching { stdinWriter?.close() }
                    stdinWriter = null
                    runCatching { if (proc.isAlive) proc.destroyForcibly() }
                }
            }, "TuneArk-SMTC-In").apply { isDaemon = true; start() }
            true
        }.getOrElse {
            active.set(false)
            ready.set(false)
            runCatching { process?.destroyForcibly() }
            process = null
            stdinWriter = null
            false
        }
    }

    internal fun handleButtonEvent(buttonName: String) {
        when (buttonName.lowercase(Locale.US)) {
            "play" -> if (!engine.state.value.isPlaying) engine.togglePlayPause()
            "pause" -> engine.pause()
            "stop" -> engine.pause()
            "next" -> engine.next()
            "previous" -> engine.previous()
        }
    }

    fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?) {
        if (!active.get()) return
        val statusStr = when {
            state.currentTrackId == null -> "stopped"
            state.isPlaying -> "playing"
            else -> "paused"
        }
        val safeArt = artworkFilePath?.takeIf { it.isNotBlank() && File(it).isFile }.orEmpty()
        val payload = SmtcPayload(
            status = statusStr,
            title = state.title.take(200),
            artist = state.artist.take(200),
            album = albumName.orEmpty().take(200),
            artPath = safeArt
        )
        val line = json.encodeToString(payload)
        if (line == lastPayloadJson) return
        lastPayloadJson = line
        pendingPayloadJson = line
        if (ready.get()) {
            sendLineAsync(line)
        }
    }

    private fun sendLineAsync(line: String) {
        if (!active.get()) return
        runCatching {
            writerExec.execute {
                val w = stdinWriter ?: return@execute
                runCatching {
                    w.write(line)
                    w.newLine()
                    w.flush()
                }
            }
        }
    }

    fun dispose() {
        if (!active.compareAndSet(true, false)) return
        ready.set(false)
        runCatching { stdinWriter?.close() }
        stdinWriter = null
        val proc = process
        process = null
        if (proc != null) {
            runCatching {
                if (!proc.waitFor(350L, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
        runCatching { writerExec.shutdownNow() }
    }

    companion object {
        internal val PS_SMTC_SCRIPT = """
            ${'$'}ErrorActionPreference = 'SilentlyContinue'
            [Console]::InputEncoding = [System.Text.UTF8Encoding]::new(${'$'}false)
            [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new(${'$'}false)
            ${'$'}null = [Windows.Media.Playback.MediaPlayer, Windows.Media.Playback, ContentType=WindowsRuntime]
            ${'$'}null = [Windows.Media.SystemMediaTransportControls, Windows.Media, ContentType=WindowsRuntime]
            ${'$'}null = [Windows.Media.SystemMediaTransportControlsButtonPressedEventArgs, Windows.Media, ContentType=WindowsRuntime]
            ${'$'}null = [Windows.Media.MediaPlaybackType, Windows.Media, ContentType=WindowsRuntime]
            ${'$'}null = [Windows.Media.MediaPlaybackStatus, Windows.Media, ContentType=WindowsRuntime]
            ${'$'}null = [Windows.Storage.Streams.RandomAccessStreamReference, Windows.Storage.Streams, ContentType=WindowsRuntime]

            Add-Type -TypeDefinition '
            using System;
            public static class TuneArkSmtcCb {
                public static void OnButton(object sender, object args) {
                    try {
                        var prop = args.GetType().GetProperty("Button");
                        var btn = prop != null ? prop.GetValue(args) : null;
                        if (btn != null) {
                            lock (typeof(TuneArkSmtcCb)) {
                                Console.Out.WriteLine("BTN:" + btn.ToString());
                                Console.Out.Flush();
                            }
                        }
                    } catch {}
                }
            }'

            ${'$'}mp = New-Object Windows.Media.Playback.MediaPlayer
            ${'$'}mp.CommandManager.IsEnabled = ${'$'}false
            ${'$'}smtc = ${'$'}mp.SystemMediaTransportControls
            ${'$'}smtc.IsEnabled = ${'$'}true
            ${'$'}smtc.IsPlayEnabled = ${'$'}true
            ${'$'}smtc.IsPauseEnabled = ${'$'}true
            ${'$'}smtc.IsNextEnabled = ${'$'}true
            ${'$'}smtc.IsPreviousEnabled = ${'$'}true
            ${'$'}smtc.IsStopEnabled = ${'$'}true

            ${'$'}evInfo = ${'$'}smtc.GetType().GetEvent('ButtonPressed')
            ${'$'}del = [System.Delegate]::CreateDelegate(${'$'}evInfo.EventHandlerType, [TuneArkSmtcCb].GetMethod('OnButton'))
            ${'$'}tok = ${'$'}smtc.add_ButtonPressed(${'$'}del)

            [Console]::Out.WriteLine('READY')
            [Console]::Out.Flush()

            ${'$'}lastArt = ''
            try {
                while (${'$'}null -ne (${'$'}line = [Console]::In.ReadLine())) {
                    if ([string]::IsNullOrWhiteSpace(${'$'}line)) { continue }
                    try {
                        ${'$'}obj = ConvertFrom-Json -InputObject ${'$'}line
                        switch (${'$'}obj.status) {
                            'playing' { ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Playing }
                            'paused'  { ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Paused }
                            default   { ${'$'}smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Stopped }
                        }
                        ${'$'}u = ${'$'}smtc.DisplayUpdater
                        ${'$'}u.Type = [Windows.Media.MediaPlaybackType]::Music
                        ${'$'}u.MusicProperties.Title = [string]${'$'}obj.title
                        ${'$'}u.MusicProperties.Artist = [string]${'$'}obj.artist
                        ${'$'}u.MusicProperties.AlbumTitle = [string]${'$'}obj.album
                        ${'$'}art = [string]${'$'}obj.artPath
                        if (${'$'}art -ne ${'$'}lastArt) {
                            ${'$'}lastArt = ${'$'}art
                            if (-not [string]::IsNullOrWhiteSpace(${'$'}art) -and (Test-Path -LiteralPath ${'$'}art)) {
                                ${'$'}uri = [System.Uri]::new(${'$'}art)
                                ${'$'}u.Thumbnail = [Windows.Storage.Streams.RandomAccessStreamReference]::CreateFromUri(${'$'}uri)
                            } else {
                                ${'$'}u.Thumbnail = ${'$'}null
                            }
                        }
                        ${'$'}u.Update()
                    } catch {}
                }
            } finally {
                try { ${'$'}smtc.remove_ButtonPressed(${'$'}tok) } catch {}
                try { ${'$'}mp.Dispose() } catch {}
            }
        """.trimIndent()
    }
}
