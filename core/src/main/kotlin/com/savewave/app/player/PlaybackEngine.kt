package com.savewave.app.player

import com.savewave.app.model.TrackItem
import kotlinx.coroutines.flow.StateFlow

/** Platform-agnostic playback snapshot shared by Android (:app) and Desktop (:desktop). */
data class PlaybackEngineState(
    val currentTrackId: String? = null,
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatAll: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f
)

/** Common playback controller interface implemented by ExoPlayer (:app) and libmpv (:desktop). */
interface PlaybackEngine {
    val state: StateFlow<PlaybackEngineState>
    fun playQueue(tracks: List<TrackItem>, startIndex: Int = 0, startPositionMs: Long = 0L)
    fun togglePlayPause()
    fun pause()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun setRepeatAll(enabled: Boolean)
    fun setShuffle(enabled: Boolean)
    fun setPlaybackParameters(speed: Float, pitch: Float)
    fun release()
}
