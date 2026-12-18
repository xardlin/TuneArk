package com.savewave.app.sync

import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.BackupTrackDto
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SyncResult
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.TuneArkBackupDto

data class LocalAudioFileMatch(
    val localPath: String,
    val localExt: String? = null
)

data class LibraryMergeResult(
    val nextState: AppDatabaseState,
    val syncResult: SyncResult
)

/**
 * Deterministic tombstone-aware CRDT/LWW merge engine for TuneArk library snapshots.
 * Shared across Android, Desktop, LAN Sync, and E2EE Cloud Account Sync.
 */
object LibraryMergeEngine {
    const val MAX_TOMBSTONES = 5_000
    const val TOMBSTONE_TTL_MS = 180L * 86_400_000L

    fun toBackupDto(
        cur: AppDatabaseState,
        playlists: List<PlaylistEntry> = cur.playlists,
        tracks: List<TrackItem> = cur.tracks,
        includeSettings: Boolean = true
    ): TuneArkBackupDto = TuneArkBackupDto(
        qualityMode = cur.qualityMode,
        exportTemplate = cur.exportTemplate,
        amoledTheme = cur.amoledTheme,
        themeId = cur.effectiveTheme,
        customTheme = cur.customTheme,
        skipSilence = cur.skipSilence,
        crossfadeSec = cur.crossfadeSec,
        replayGainEnabled = cur.replayGainEnabled,
        autoResumeBluetooth = cur.autoResumeBluetooth,
        wifiOnlyDownloads = cur.wifiOnlyDownloads,
        likedTrackKeys = if (includeSettings) cur.likedTrackKeys else emptySet(),
        fogSpeed = cur.effectiveFogSpeed,
        fogIntensity = cur.effectiveFogIntensity,
        subtleAnimations = cur.subtleAnimations,
        customBgDim = cur.effectiveCustomBgDim,
        customBgBlurDp = cur.effectiveCustomBgBlurDp,
        customBgFogOverlay = cur.customBgFogOverlay,
        defaultEq = if (includeSettings) cur.defaultEq else null,
        bluetoothEqProfiles = if (includeSettings) cur.bluetoothEqProfiles else emptyMap(),
        dynamicCoverFog = cur.dynamicCoverFog,
        playlists = playlists,
        tracks = tracks.map { it.toBackupDto() },
        deletedTrackIds = if (includeSettings) cur.deletedTrackIds else emptyMap(),
        deletedPlaylistIds = if (includeSettings) cur.deletedPlaylistIds else emptyMap(),
        unlikedTrackKeys = if (includeSettings) cur.unlikedTrackKeys else emptyMap(),
        likedTrackTimestamps = if (includeSettings) cur.likedTrackTimestamps else emptyMap()
    )

    fun TrackItem.toBackupDto(): BackupTrackDto = BackupTrackDto(
        id = id, playlistId = playlistId, artist = artist, title = title,
        albumName = albumName, ymTrackId = ymTrackId, durationSec = durationSec,
        sourcePlatform = sourcePlatform, originalAvailable = originalAvailable,
        coverUrl = coverUrl, healedSource = healedSource, healedUrl = healedUrl,
        matchConfidence = matchConfidence, lyricsOffsetMs = lyricsOffsetMs,
        replayGainDb = replayGainDb, replayGainPeak = replayGainPeak,
        userEdited = userEdited, folderName = folderName, addedAtEpochMs = addedAtEpochMs,
        clipStartMs = clipStartMs, clipEndMs = clipEndMs, playCount = playCount,
        totalListenedMs = totalListenedMs, lastPlayedAtMs = lastPlayedAtMs,
        updatedAtMs = updatedAtMs
    )

    fun pruneTombstones(raw: Map<String, Long>, nowMs: Long = System.currentTimeMillis()): Map<String, Long> {
        if (raw.isEmpty()) return emptyMap()
        val cutoff = nowMs - TOMBSTONE_TTL_MS
        val filtered = raw.entries.filter { it.value >= cutoff }
        return if (filtered.size <= MAX_TOMBSTONES) {
            filtered.associate { it.key to it.value }
        } else {
            filtered.sortedByDescending { it.value }.take(MAX_TOMBSTONES).associate { it.key to it.value }
        }
    }

    fun mergeMapsMax(a: Map<String, Long>, b: Map<String, Long>, nowMs: Long = System.currentTimeMillis()): Map<String, Long> {
        if (a.isEmpty() && b.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Long>(a.size + b.size)
        a.forEach { (k, v) -> out[k] = v }
        b.forEach { (k, v) -> out[k] = maxOf(out[k] ?: 0L, v) }
        return pruneTombstones(out, nowMs)
    }

    fun merge(
        local: AppDatabaseState,
        remote: TuneArkBackupDto,
        mergeOnly: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        matchLocalFile: (BackupTrackDto) -> LocalAudioFileMatch? = { null }
    ): LibraryMergeResult {
        val delPlaylists = mergeMapsMax(local.deletedPlaylistIds, remote.deletedPlaylistIds, nowMs)
        val delTracks = mergeMapsMax(local.deletedTrackIds, remote.deletedTrackIds, nowMs)
        val unlikedKeys = mergeMapsMax(local.unlikedTrackKeys, remote.unlikedTrackKeys, nowMs)

        // Merge playlists (LWW on updatedAtMs + tombstone guard)
        val plMap = LinkedHashMap<String, PlaylistEntry>()
        val addPl: (PlaylistEntry, Boolean) -> Unit = { pl, preferNew ->
            val ts = maxOf(pl.updatedAtMs, pl.lastSyncedMs, pl.createdAtMs)
            val delTs = delPlaylists[pl.id]
            if (delTs == null || ts > delTs) {
                val prev = plMap[pl.id]
                if (prev == null) {
                    plMap[pl.id] = pl
                } else {
                    val prevTs = maxOf(prev.updatedAtMs, prev.lastSyncedMs, prev.createdAtMs)
                    val win = if (preferNew && ts > prevTs) pl else prev
                    plMap[pl.id] = win.copy(
                        createdAtMs = minOf(prev.createdAtMs, pl.createdAtMs),
                        lastSyncedMs = maxOf(prev.lastSyncedMs, pl.lastSyncedMs),
                        updatedAtMs = maxOf(prev.updatedAtMs, pl.updatedAtMs)
                    )
                }
            }
        }
        if (mergeOnly) {
            local.playlists.forEach { addPl(it, false) }
            remote.playlists.forEach { addPl(it, true) }
        } else {
            remote.playlists.forEach { addPl(it, true) }
            local.playlists.forEach { addPl(it, false) }
        }
        val survivingPlaylistIds = plMap.keys

        // Merge tracks
        val remoteUnique = remote.tracks.distinctBy { it.id }
        val remoteById = remoteUnique.associateBy { it.id }
        val localById = local.tracks.associateBy { it.id }
        var added = 0
        var kept = 0

        val mergedExisting = local.tracks.mapNotNull { prev ->
            val prevTs = maxOf(prev.updatedAtMs, prev.addedAtEpochMs)
            val delTs = delTracks[prev.id]
            if (prev.playlistId !in survivingPlaylistIds || (delTs != null && prevTs <= delTs)) return@mapNotNull null
            val b = remoteById[prev.id] ?: return@mapNotNull prev
            val remTs = maxOf(b.updatedAtMs, b.addedAtEpochMs)
            if (delTs != null && remTs <= delTs) return@mapNotNull prev
            kept++
            val useRemoteMeta = b.updatedAtMs > prev.updatedAtMs
            prev.copy(
                artist = if (useRemoteMeta && b.artist.isNotBlank()) b.artist else prev.artist,
                title = if (useRemoteMeta && b.title.isNotBlank()) b.title else prev.title,
                albumName = if (useRemoteMeta) (b.albumName ?: prev.albumName) else (prev.albumName ?: b.albumName),
                coverUrl = if (useRemoteMeta) (b.coverUrl ?: prev.coverUrl) else (prev.coverUrl ?: b.coverUrl),
                folderName = if (useRemoteMeta) (b.folderName ?: prev.folderName) else (prev.folderName ?: b.folderName),
                userEdited = prev.userEdited || b.userEdited,
                healedSource = prev.healedSource ?: b.healedSource,
                healedUrl = prev.healedUrl ?: b.healedUrl,
                matchConfidence = maxOf(prev.matchConfidence, b.matchConfidence),
                clipStartMs = prev.clipStartMs ?: b.clipStartMs,
                clipEndMs = prev.clipEndMs ?: b.clipEndMs,
                playCount = maxOf(prev.playCount, b.playCount),
                totalListenedMs = maxOf(prev.totalListenedMs, b.totalListenedMs),
                lastPlayedAtMs = maxOf(prev.lastPlayedAtMs, b.lastPlayedAtMs),
                lyricsOffsetMs = if (prev.lyricsOffsetMs == 0) b.lyricsOffsetMs else prev.lyricsOffsetMs,
                replayGainDb = prev.replayGainDb ?: b.replayGainDb,
                replayGainPeak = prev.replayGainPeak ?: b.replayGainPeak,
                updatedAtMs = maxOf(prev.updatedAtMs, b.updatedAtMs)
            )
        }

        val newTracks = remoteUnique.mapNotNull { b ->
            if (b.id in localById) return@mapNotNull null
            val remTs = maxOf(b.updatedAtMs, b.addedAtEpochMs)
            val delTs = delTracks[b.id]
            if (b.playlistId !in survivingPlaylistIds || (delTs != null && remTs <= delTs)) return@mapNotNull null
            added++
            val matched = matchLocalFile(b)
            TrackItem(
                id = b.id, playlistId = b.playlistId, artist = b.artist, title = b.title,
                albumName = b.albumName, ymTrackId = b.ymTrackId, durationSec = b.durationSec,
                sourcePlatform = b.sourcePlatform, originalAvailable = b.originalAvailable,
                coverUrl = b.coverUrl,
                status = if (matched != null) TrackStatus.READY_OFFLINE else if (b.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL,
                healedSource = b.healedSource, healedUrl = b.healedUrl, matchConfidence = b.matchConfidence,
                localPath = matched?.localPath, localExt = matched?.localExt,
                lyricsOffsetMs = b.lyricsOffsetMs, replayGainDb = b.replayGainDb, replayGainPeak = b.replayGainPeak,
                userEdited = b.userEdited, folderName = b.folderName, addedAtEpochMs = b.addedAtEpochMs,
                clipStartMs = if (matched != null) b.clipStartMs else null,
                clipEndMs = if (matched != null) b.clipEndMs else null,
                playCount = b.playCount, totalListenedMs = b.totalListenedMs,
                lastPlayedAtMs = b.lastPlayedAtMs, updatedAtMs = b.updatedAtMs
            )
        }

        // LWW-Element-Set for Likes
        val mergedLikeTs = mergeMapsMax(local.likedTrackTimestamps, remote.likedTrackTimestamps, nowMs).toMutableMap()
        (local.likedTrackKeys + remote.likedTrackKeys).forEach { k ->
            if (k !in mergedLikeTs && k !in unlikedKeys) mergedLikeTs[k] = 1L
        }
        val finalLikes = mergedLikeTs.entries
            .filter { (k, ts) -> ts > (unlikedKeys[k] ?: 0L) }
            .map { it.key }
            .toSet()
        val prunedLikeTs = mergedLikeTs.filterKeys { it in finalLikes }

        val mergedBtEq = (remote.bluetoothEqProfiles + local.bluetoothEqProfiles).entries.toList().takeLast(30).associate { it.key to it.value }
        val baseNext = if (mergeOnly) {
            local.copy(
                playlists = plMap.values.toList(),
                tracks = mergedExisting + newTracks,
                likedTrackKeys = finalLikes,
                likedTrackTimestamps = prunedLikeTs,
                deletedTrackIds = delTracks,
                deletedPlaylistIds = delPlaylists,
                unlikedTrackKeys = unlikedKeys,
                bluetoothEqProfiles = mergedBtEq
            )
        } else {
            local.copy(
                playlists = plMap.values.toList(),
                tracks = mergedExisting + newTracks,
                qualityMode = remote.qualityMode,
                exportTemplate = remote.exportTemplate,
                amoledTheme = remote.amoledTheme,
                themeId = remote.themeId ?: if (remote.amoledTheme) AppThemeId.AMOLED else AppThemeId.AURORA,
                customTheme = remote.customTheme.sanitized(),
                skipSilence = remote.skipSilence,
                crossfadeSec = remote.crossfadeSec,
                replayGainEnabled = remote.replayGainEnabled,
                autoResumeBluetooth = remote.autoResumeBluetooth,
                wifiOnlyDownloads = remote.wifiOnlyDownloads,
                likedTrackKeys = finalLikes,
                likedTrackTimestamps = prunedLikeTs,
                deletedTrackIds = delTracks,
                deletedPlaylistIds = delPlaylists,
                unlikedTrackKeys = unlikedKeys,
                fogSpeed = if (remote.fogSpeed.isFinite()) remote.fogSpeed.coerceIn(0f, 1.5f) else local.effectiveFogSpeed,
                fogIntensity = if (remote.fogIntensity.isFinite()) remote.fogIntensity.coerceIn(0f, 1.4f) else local.effectiveFogIntensity,
                subtleAnimations = remote.subtleAnimations,
                customBgDim = if (remote.customBgDim.isFinite()) remote.customBgDim.coerceIn(0f, 0.90f) else local.effectiveCustomBgDim,
                customBgBlurDp = if (remote.customBgBlurDp.isFinite()) remote.customBgBlurDp.coerceIn(0f, 28f) else local.effectiveCustomBgBlurDp,
                customBgFogOverlay = remote.customBgFogOverlay,
                defaultEq = remote.defaultEq ?: local.defaultEq,
                bluetoothEqProfiles = if (remote.bluetoothEqProfiles.isNotEmpty()) mergedBtEq else local.bluetoothEqProfiles,
                dynamicCoverFog = remote.dynamicCoverFog
            )
        }
        return LibraryMergeResult(baseNext, SyncResult(added = added, kept = kept))
    }
}
