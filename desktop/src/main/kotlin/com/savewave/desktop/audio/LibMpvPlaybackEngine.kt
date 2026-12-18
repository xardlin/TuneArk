package com.savewave.desktop.audio

import com.savewave.app.model.TrackItem
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.player.PlaybackEngine
import com.savewave.app.player.PlaybackEngineState
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object LibMpvCommands {
    private val EQ_FREQS_HZ = listOf(60, 230, 910, 3600, 14000)

    fun mapVolume01ToMpv(volume01: Float): String {
        val pct = (volume01.coerceIn(0f, 1f) * 100f)
        return String.format(Locale.US, "%.1f", pct)
    }

    fun buildReplayGainMode(enabled: Boolean): String = if (enabled) "track" else "no"

    fun buildEqFilterGraph(bandGainsDb: List<Float>): String {
        if (bandGainsDb.isEmpty()) return ""
        val parts = EQ_FREQS_HZ.mapIndexedNotNull { idx, freq ->
            val gain = bandGainsDb.getOrElse(idx) { 0f }.coerceIn(-12f, 12f)
            if (abs(gain) < 0.1f) null
            else String.format(Locale.US, "equalizer=f=%d:width_type=o:w=1.2:g=%.2f", freq, gain)
        }
        if (parts.isEmpty()) return ""
        return "lavfi=[${parts.joinToString(",")}]"
    }
}

/**
 * Single-threaded actor wrapper around libmpv (JNA).
 * Serializes all mpv_* calls and mpv_terminate_destroy on one dedicated daemon thread.
 */
class LibMpvPlaybackEngine(
    loader: () -> Pair<LoadedMpv?, String> = { LibMpvLocator.tryLoad() }
) : PlaybackEngine {

    private val _state = MutableStateFlow(PlaybackEngineState())
    override val state: StateFlow<PlaybackEngineState> = _state.asStateFlow()

    private val actor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "TuneArk-mpv").apply { isDaemon = true }
    }

    private var lib: MpvLibrary? = null
    private var handle: Pointer? = null
    private var pollFuture: ScheduledFuture<*>? = null
    private var queue: List<TrackItem> = emptyList()
    private var currentIndex: Int = -1
    private var released = false
    @Volatile private var userVolume01: Float = 1.0f
    @Volatile private var crossfadeSec: Int = 0
    private var lastAppliedVolume: Float = 1.0f

    val available: Boolean
    val statusMessage: String
    @Volatile var onUnavailableAction: ((String) -> Unit)? = null

    init {
        val (loaded, msg) = loader()
        if (loaded != null) {
            val initResult = runCatching {
                val future = actor.submit<Pair<Boolean, String>> {
                    val h = loaded.lib.mpv_create() ?: return@submit false to "mpv_create вернул null"
                    val opts = listOf(
                        "vid" to "no",
                        "audio-display" to "no",
                        "gapless-audio" to "yes",
                        "audio-pitch-correction" to "yes",
                        "replaygain" to "track",
                        "volume" to "100",
                        "idle" to "yes"
                    )
                    for ((k, v) in opts) {
                        val rc = loaded.lib.mpv_set_option_string(h, k, v)
                        if (rc < 0) {
                            loaded.lib.mpv_terminate_destroy(h)
                            return@submit false to "mpv option '$k' error $rc"
                        }
                    }
                    val initRc = loaded.lib.mpv_initialize(h)
                    if (initRc < 0) {
                        loaded.lib.mpv_terminate_destroy(h)
                        return@submit false to "mpv_initialize error $initRc"
                    }
                    lib = loaded.lib
                    handle = h
                    true to msg
                }
                future.get(5, TimeUnit.SECONDS)
            }.getOrElse { false to (it.message ?: "mpv init error") }
            available = initResult.first
            statusMessage = initResult.second
            if (available) {
                pollFuture = actor.scheduleWithFixedDelay({ pollMpvState() }, 250L, 250L, TimeUnit.MILLISECONDS)
            }
        } else {
            available = false
            statusMessage = msg
        }
    }

    override fun playQueue(tracks: List<TrackItem>, startIndex: Int, startPositionMs: Long) {
        if (released || tracks.isEmpty()) return
        if (!available) {
            onUnavailableAction?.invoke("Воспроизведение недоступно: $statusMessage")
            return
        }
        actor.execute {
            queue = tracks
            val idx = startIndex.coerceIn(0, tracks.lastIndex)
            playAtIndexLocked(idx, startPositionMs)
        }
    }

    override fun togglePlayPause() {
        if (released) return
        if (!available) {
            onUnavailableAction?.invoke("Воспроизведение недоступно: $statusMessage")
            return
        }
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            val nextPause = _state.value.isPlaying
            val rc = l.mpv_set_property_string(h, "pause", if (nextPause) "yes" else "no")
            if (rc >= 0) {
                _state.value = _state.value.copy(isPlaying = !nextPause)
            }
        }
    }

    override fun pause() {
        if (released) return
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            if (l.mpv_set_property_string(h, "pause", "yes") >= 0) {
                _state.value = _state.value.copy(isPlaying = false)
            }
        }
    }

    override fun next() {
        if (released) return
        actor.execute {
            if (queue.isEmpty()) return@execute
            val nextIdx = if (_state.value.shuffleEnabled && queue.size > 1) {
                queue.indices.filter { it != currentIndex }.random()
            } else if (currentIndex + 1 < queue.size) {
                currentIndex + 1
            } else if (_state.value.repeatAll) {
                0
            } else return@execute
            playAtIndexLocked(nextIdx, 0L)
        }
    }

    override fun previous() {
        if (released) return
        actor.execute {
            if (queue.isEmpty()) return@execute
            if (_state.value.positionMs > 3_500L) {
                seekInternalLocked(0L)
                return@execute
            }
            val prevIdx = if (currentIndex > 0) currentIndex - 1 else if (_state.value.repeatAll) queue.lastIndex else 0
            playAtIndexLocked(prevIdx, 0L)
        }
    }

    override fun seekTo(positionMs: Long) {
        if (released) return
        actor.execute { seekInternalLocked(positionMs.coerceAtLeast(0L)) }
    }

    override fun setRepeatAll(enabled: Boolean) {
        _state.value = _state.value.copy(repeatAll = enabled)
    }

    override fun setShuffle(enabled: Boolean) {
        _state.value = _state.value.copy(shuffleEnabled = enabled)
    }

    override fun setPlaybackParameters(speed: Float, pitch: Float) {
        val spd = speed.coerceIn(0.5f, 2.0f)
        val pit = pitch.coerceIn(0.5f, 2.0f)
        _state.value = _state.value.copy(playbackSpeed = spd, playbackPitch = pit)
        if (released) return
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            l.mpv_set_property_string(h, "speed", String.format(Locale.US, "%.2f", spd))
        }
    }

    fun setVolume(volume01: Float) {
        val clamped = volume01.coerceIn(0f, 1f)
        userVolume01 = clamped
        if (released) return
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            lastAppliedVolume = clamped
            l.mpv_set_property_string(h, "volume", LibMpvCommands.mapVolume01ToMpv(clamped))
        }
    }

    fun setCrossfadeSec(sec: Int) {
        crossfadeSec = sec.coerceIn(0, 8)
        if (crossfadeSec == 0 && !released) {
            actor.execute {
                val l = lib ?: return@execute
                val h = handle ?: return@execute
                val v = userVolume01
                lastAppliedVolume = v
                l.mpv_set_property_string(h, "volume", LibMpvCommands.mapVolume01ToMpv(v))
            }
        }
    }

    fun setReplayGainEnabled(enabled: Boolean) {
        if (released) return
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            l.mpv_set_property_string(h, "replaygain", LibMpvCommands.buildReplayGainMode(enabled))
        }
    }

    fun setEqBandsDb(bandsDb: List<Float>) {
        if (released) return
        val afVal = LibMpvCommands.buildEqFilterGraph(bandsDb)
        actor.execute {
            val l = lib ?: return@execute
            val h = handle ?: return@execute
            l.mpv_set_property_string(h, "af", afVal)
        }
    }

    override fun release() {
        if (released) return
        released = true
        runCatching {
            pollFuture?.cancel(false)
            val f = actor.submit {
                val l = lib
                val h = handle
                lib = null
                handle = null
                if (l != null && h != null) {
                    l.mpv_terminate_destroy(h)
                }
            }
            f.get(2, TimeUnit.SECONDS)
        }
        actor.shutdown()
        runCatching { actor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private fun playAtIndexLocked(index: Int, startPositionMs: Long) {
        val tr = queue.getOrNull(index) ?: return
        val path = tr.localPath?.takeIf { it.isNotBlank() } ?: tr.healedUrl ?: tr.directStreamUrl ?: return
        val l = lib ?: return
        val h = handle ?: return
        currentIndex = index
        val rc = l.mpv_command(h, StringArray(arrayOf("loadfile", path, "replace")))
        if (rc >= 0) {
            l.mpv_set_property_string(h, "pause", "no")
            if (startPositionMs > 0L) {
                seekInternalLocked(startPositionMs)
            }
            _state.value = _state.value.copy(
                currentTrackId = tr.id,
                title = tr.title,
                artist = tr.artist,
                isPlaying = true,
                positionMs = startPositionMs,
                durationMs = tr.durationSec * 1000L
            )
        } else {
            DiagnosticsLog.record("MPV", "loadfile failed rc=$rc ext=${tr.localExt.orEmpty()}")
            onUnavailableAction?.invoke("Не удалось воспроизвести файл (код mpv $rc)")
        }
    }

    private fun seekInternalLocked(positionMs: Long) {
        val l = lib ?: return
        val h = handle ?: return
        val secStr = String.format(Locale.US, "%.3f", positionMs / 1000.0)
        l.mpv_command(h, StringArray(arrayOf("seek", secStr, "absolute")))
        _state.value = _state.value.copy(positionMs = positionMs)
    }

    private fun pollMpvState() {
        if (released) return
        val l = lib ?: return
        val h = handle ?: return
        val idle = getPropString(l, h, "idle-active") == "yes"
        val paused = getPropString(l, h, "pause") == "yes"
        val posSec = getPropString(l, h, "time-pos")?.toDoubleOrNull()
        val durSec = getPropString(l, h, "duration")?.toDoubleOrNull()

        val cur = _state.value
        if (idle && cur.isPlaying && queue.isNotEmpty()) {
            // Auto-advance when current file finishes
            val nextIdx = if (cur.shuffleEnabled && queue.size > 1) {
                queue.indices.filter { it != currentIndex }.random()
            } else if (currentIndex + 1 < queue.size) {
                currentIndex + 1
            } else if (cur.repeatAll) {
                0
            } else {
                _state.value = cur.copy(isPlaying = false, positionMs = 0L)
                return
            }
            playAtIndexLocked(nextIdx, 0L)
            return
        }
        if (posSec != null || durSec != null) {
            val posMs = posSec?.let { (it * 1000.0).toLong().coerceAtLeast(0L) } ?: cur.positionMs
            val durMs = durSec?.let { (it * 1000.0).toLong().coerceAtLeast(0L) } ?: cur.durationMs
            val cf = crossfadeSec
            if (cf > 0 && !paused && !idle && durMs > cf * 2500L) {
                val cfMs = cf * 1000.0
                val remMs = (durMs - posMs).coerceAtLeast(0L).toDouble()
                val fadeIn = (posMs / cfMs).coerceIn(0.05, 1.0)
                val fadeOut = (remMs / cfMs).coerceIn(0.05, 1.0)
                val effVol = (userVolume01 * minOf(fadeIn, fadeOut).toFloat()).coerceIn(0f, 1f)
                if (abs(effVol - lastAppliedVolume) >= 0.02f) {
                    lastAppliedVolume = effVol
                    l.mpv_set_property_string(h, "volume", LibMpvCommands.mapVolume01ToMpv(effVol))
                }
            }
            _state.value = cur.copy(
                isPlaying = !paused && !idle,
                positionMs = posMs,
                durationMs = durMs
            )
        }
    }

    private fun getPropString(l: MpvLibrary, h: Pointer, name: String): String? {
        val ptr = l.mpv_get_property_string(h, name) ?: return null
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            l.mpv_free(ptr)
        }
    }
}
