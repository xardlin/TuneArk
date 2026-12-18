package com.savewave.desktop.media

import com.savewave.app.player.PlaybackEngine
import com.savewave.app.player.PlaybackEngineState
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@DBusInterfaceName("org.mpris.MediaPlayer2")
internal interface MprisMediaPlayer2 : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
internal interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(offsetUs: Long)
    fun SetPosition(trackId: DBusPath, positionUs: Long)
    fun OpenUri(uri: String)
}

/**
 * Pure-JVM Linux MPRIS2 D-Bus bridge using dbus-java native unix-socket transport (JDK 16+ UnixDomainSocketAddress).
 * Exports org.mpris.MediaPlayer2.tuneark at /org/mpris/MediaPlayer2 and emits PropertiesChanged signals.
 * Gracefully degrades to no-op if not on Linux or if no session D-Bus is available.
 */
class LinuxMprisBridge(
    private val engine: PlaybackEngine,
    private val onRaiseWindow: () -> Unit = {},
    private val onQuitApp: () -> Unit = {},
    private val onVolumeChange: (Float) -> Unit = {}
) {
    private val active = AtomicBoolean(false)
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TuneArk-MPRIS2").apply { isDaemon = true }
    }

    @Volatile private var conn: DBusConnection? = null
    @Volatile private var currentState: PlaybackEngineState = PlaybackEngineState()
    @Volatile private var currentAlbum: String = ""
    @Volatile private var currentArtPath: String? = null
    @Volatile private var currentVolume01: Float = 1.0f
    @Volatile private var lastFingerprint: String = ""

    fun start(): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        if (!os.startsWith("linux")) return false
        if (System.getProperty("tuneark.mpris")?.equals("false", ignoreCase = true) == true) return false
        if (!active.compareAndSet(false, true)) return true

        exec.execute {
            runCatching {
                val c = DBusConnectionBuilder.forSessionBus().build()
                c.requestBusName(BUS_NAME)
                val obj = MprisObject()
                c.exportObject(OBJECT_PATH, obj)
                conn = c
            }.onFailure {
                active.set(false)
            }
        }
        return true
    }

    fun update(state: PlaybackEngineState, albumName: String?, artworkFilePath: String?, volume01: Float) {
        currentState = state
        currentAlbum = albumName.orEmpty()
        currentArtPath = artworkFilePath?.takeIf { it.isNotBlank() && File(it).isFile }
        currentVolume01 = volume01.coerceIn(0f, 1f)

        if (!active.get()) return
        val status = playbackStatusFor(state)
        val fp = "$status|${state.currentTrackId}|${state.title}|${state.artist}|$currentAlbum|${state.durationMs}|$currentArtPath|${(currentVolume01 * 100).toInt()}"
        if (fp == lastFingerprint) return
        lastFingerprint = fp

        runCatching {
            exec.execute {
                val c = conn ?: return@execute
                runCatching {
                    val changed = LinkedHashMap<String, Variant<*>>()
                    changed["PlaybackStatus"] = Variant(status)
                    changed["Metadata"] = Variant(buildMetadataMap(), "a{sv}")
                    changed["Volume"] = Variant(currentVolume01.toDouble())
                    changed["CanGoNext"] = Variant(true)
                    changed["CanGoPrevious"] = Variant(true)
                    changed["CanPlay"] = Variant(true)
                    changed["CanPause"] = Variant(true)
                    c.sendMessage(
                        Properties.PropertiesChanged(
                            OBJECT_PATH,
                            PLAYER_IFACE,
                            changed,
                            emptyList()
                        )
                    )
                }
            }
        }
    }

    fun dispose() {
        if (!active.compareAndSet(true, false)) return
        val c = conn
        conn = null
        runCatching {
            if (c != null) {
                runCatching { c.unExportObject(OBJECT_PATH) }
                runCatching { c.releaseBusName(BUS_NAME) }
                runCatching { c.close() }
            }
        }
        runCatching { exec.shutdownNow() }
    }

    internal fun buildMetadataMap(): Map<String, Variant<*>> {
        val st = currentState
        val safeId = (st.currentTrackId ?: "none").replace(Regex("[^A-Za-z0-9_]"), "_").ifBlank { "none" }
        val meta = LinkedHashMap<String, Variant<*>>()
        meta["mpris:trackid"] = Variant(DBusPath("/org/tuneark/track/$safeId"))
        if (st.durationMs > 0L) {
            meta["mpris:length"] = Variant(st.durationMs * 1000L) // MPRIS2 requires microseconds
        }
        if (st.title.isNotBlank()) {
            meta["xesam:title"] = Variant(st.title)
        }
        if (st.artist.isNotBlank()) {
            meta["xesam:artist"] = Variant(listOf(st.artist), "as")
        }
        if (currentAlbum.isNotBlank()) {
            meta["xesam:album"] = Variant(currentAlbum)
        }
        currentArtPath?.let { p ->
            val f = File(p)
            if (f.isFile) {
                meta["mpris:artUrl"] = Variant(f.toURI().toString())
            }
        }
        return meta
    }

    private fun playbackStatusFor(st: PlaybackEngineState): String = when {
        st.currentTrackId == null -> "Stopped"
        st.isPlaying -> "Playing"
        else -> "Paused"
    }

    private inner class MprisObject : MprisMediaPlayer2, MprisPlayer, Properties {
        override fun getObjectPath(): String = OBJECT_PATH
        override fun isRemote(): Boolean = false

        override fun Raise() = onRaiseWindow()
        override fun Quit() = onQuitApp()

        override fun Next() = engine.next()
        override fun Previous() = engine.previous()
        override fun Pause() = engine.pause()
        override fun PlayPause() = engine.togglePlayPause()
        override fun Stop() = engine.pause()
        override fun Play() {
            if (!engine.state.value.isPlaying) engine.togglePlayPause()
        }

        override fun Seek(offsetUs: Long) {
            val nextMs = (engine.state.value.positionMs + offsetUs / 1000L).coerceAtLeast(0L)
            engine.seekTo(nextMs)
        }

        override fun SetPosition(trackId: DBusPath, positionUs: Long) {
            engine.seekTo((positionUs / 1000L).coerceAtLeast(0L))
        }

        override fun OpenUri(uri: String) {}

        @Suppress("UNCHECKED_CAST")
        override fun <A : Any?> Get(interfaceName: String?, propertyName: String?): A {
            val all = GetAll(interfaceName)
            val v = all[propertyName]
            return (v?.value ?: "") as A
        }

        override fun <A : Any?> Set(interfaceName: String?, propertyName: String?, value: A) {
            if (interfaceName == PLAYER_IFACE && propertyName == "Volume") {
                val vol = (value as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: return
                currentVolume01 = vol
                onVolumeChange(vol)
            }
        }

        override fun GetAll(interfaceName: String?): MutableMap<String, Variant<*>> {
            val out = LinkedHashMap<String, Variant<*>>()
            when (interfaceName) {
                ROOT_IFACE -> {
                    out["CanQuit"] = Variant(true)
                    out["CanRaise"] = Variant(true)
                    out["HasTrackList"] = Variant(false)
                    out["Identity"] = Variant("TuneArk")
                    out["DesktopEntry"] = Variant("tuneark")
                    out["SupportedUriSchemes"] = Variant(listOf("file"), "as")
                    out["SupportedMimeTypes"] = Variant(
                        listOf("audio/mpeg", "audio/flac", "audio/mp4", "audio/ogg", "audio/opus", "audio/wav"),
                        "as"
                    )
                }
                PLAYER_IFACE -> {
                    val st = currentState
                    out["PlaybackStatus"] = Variant(playbackStatusFor(st))
                    out["LoopStatus"] = Variant(if (st.repeatAll) "Playlist" else "None")
                    out["Rate"] = Variant(st.playbackSpeed.toDouble())
                    out["Shuffle"] = Variant(st.shuffleEnabled)
                    out["Metadata"] = Variant(buildMetadataMap(), "a{sv}")
                    out["Volume"] = Variant(currentVolume01.toDouble())
                    out["Position"] = Variant(st.positionMs.coerceAtLeast(0L) * 1000L)
                    out["MinimumRate"] = Variant(0.5)
                    out["MaximumRate"] = Variant(2.0)
                    out["CanGoNext"] = Variant(true)
                    out["CanGoPrevious"] = Variant(true)
                    out["CanPlay"] = Variant(true)
                    out["CanPause"] = Variant(true)
                    out["CanSeek"] = Variant(true)
                    out["CanControl"] = Variant(true)
                }
            }
            return out
        }
    }

    companion object {
        const val BUS_NAME = "org.mpris.MediaPlayer2.tuneark"
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        const val ROOT_IFACE = "org.mpris.MediaPlayer2"
        const val PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"
    }
}
