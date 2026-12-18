package com.savewave.app.mix

import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.SmartPlaylistKind
import com.savewave.app.model.TrackFeedbackEventType
import com.savewave.app.model.TrackItem

data class ArtistStatRow(
    val artist: String,
    val plays: Int,
    val listenedMs: Long,
    val trackCount: Int
)

data class ListeningStatsSummary(
    val totalTracks: Int,
    val offlineTracks: Int,
    val likedTracks: Int,
    val totalPlays: Int,
    val totalListenedMs: Long,
    val topArtists: List<ArtistStatRow>,
    val topTracks: List<TrackItem>,
    val losslessCount: Int
)

object LibraryInsightsEngine {

    private const val DAY_MS = 86_400_000L

    fun filterSmartPlaylist(
        tracks: List<TrackItem>,
        kind: SmartPlaylistKind,
        nowMs: Long = System.currentTimeMillis()
    ): List<TrackItem> {
        return when (kind) {
            SmartPlaylistKind.RECENT_30_DAYS -> {
                val cutoff = nowMs - 30L * DAY_MS
                tracks.filter { it.addedAtEpochMs >= cutoff }
                    .sortedByDescending { it.addedAtEpochMs }
            }
            SmartPlaylistKind.MOST_PLAYED -> {
                tracks.filter { it.playCount > 0 || it.totalListenedMs > 0L }
                    .sortedWith(compareByDescending<TrackItem> { it.playCount }.thenByDescending { it.totalListenedMs })
            }
            SmartPlaylistKind.HIGH_QUALITY -> {
                tracks.filter { t ->
                    val ext = t.localExt?.lowercase().orEmpty()
                    val src = t.healedSource?.lowercase().orEmpty()
                    ext in setOf("flac", "wav", "m4a", "alac") || src.contains("flac") || src.contains("320k") || src.contains("320 kbps")
                }
            }
            SmartPlaylistKind.FORGOTTEN -> {
                val cutoff = nowMs - 30L * DAY_MS
                tracks.filter { t ->
                    t.isPlayableOffline && (
                        (t.lastPlayedAtMs in 1L until cutoff) ||
                            (t.lastPlayedAtMs == 0L && t.addedAtEpochMs in 1L until cutoff)
                        )
                }.sortedBy { if (it.lastPlayedAtMs > 0L) it.lastPlayedAtMs else it.addedAtEpochMs }
            }
            SmartPlaylistKind.LONG_MIXES -> {
                tracks.filter { it.durationSec >= 600L || it.isVirtualClip }
                    .sortedByDescending { it.durationSec }
            }
        }
    }

    fun buildStats(state: AppDatabaseState): ListeningStatsSummary {
        val tracks = state.tracks
        val playEventsByTrackId = state.feedbackEvents
            .filter { it.type == TrackFeedbackEventType.PLAY }
            .groupingBy { it.trackId }
            .eachCount()
        val completeEventsByTrackId = state.feedbackEvents
            .filter { it.type == TrackFeedbackEventType.COMPLETE }
            .groupingBy { it.trackId }
            .eachCount()

        val effectivePlays: (TrackItem) -> Int = { t ->
            maxOf(t.playCount, playEventsByTrackId[t.id] ?: 0, completeEventsByTrackId[t.id] ?: 0)
        }
        val effectiveListenedMs: (TrackItem) -> Long = { t ->
            if (t.totalListenedMs > 0L) t.totalListenedMs
            else {
                val sec = if (t.durationSec > 0L) t.durationSec else 180L
                effectivePlays(t) * (sec * 1000L)
            }
        }

        val totalPlays = tracks.sumOf { effectivePlays(it) }
        val totalListenedMs = tracks.sumOf { effectiveListenedMs(it) }

        val byArtist = tracks.groupBy { DailyMixEngine.primaryArtist(it.artist).ifBlank { "Неизвестный" } }
            .map { (artist, list) ->
                ArtistStatRow(
                    artist = artist,
                    plays = list.sumOf { effectivePlays(it) },
                    listenedMs = list.sumOf { effectiveListenedMs(it) },
                    trackCount = list.size
                )
            }
            .sortedWith(compareByDescending<ArtistStatRow> { it.plays }.thenByDescending { it.trackCount })
            .take(5)

        val topTracks = tracks
            .filter { effectivePlays(it) > 0 }
            .sortedWith(compareByDescending<TrackItem> { effectivePlays(it) }.thenByDescending { effectiveListenedMs(it) })
            .take(5)

        val losslessCount = tracks.count { t ->
            t.localExt?.lowercase() in setOf("flac", "wav", "alac") ||
                t.healedSource?.contains("FLAC", ignoreCase = true) == true
        }

        return ListeningStatsSummary(
            totalTracks = tracks.size,
            offlineTracks = tracks.count { it.isPlayableOffline },
            likedTracks = state.likedTrackKeys.size,
            totalPlays = totalPlays,
            totalListenedMs = totalListenedMs,
            topArtists = byArtist,
            topTracks = topTracks,
            losslessCount = losslessCount
        )
    }
}
