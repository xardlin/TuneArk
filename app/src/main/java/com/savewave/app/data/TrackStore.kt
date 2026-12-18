package com.savewave.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.importer.LocalAudioImporter
import com.savewave.app.importer.LocalScanResult
import com.savewave.app.media.CustomBackgroundStorage
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.BackupTrackDto
import com.savewave.app.model.CustomThemeBase
import com.savewave.app.model.CustomThemeConfig
import com.savewave.app.model.DailyMixItem
import com.savewave.app.model.DailyMixState
import com.savewave.app.model.DedupeResult
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.LibrarySort
import com.savewave.app.model.PlaybackSnapshot
import com.savewave.app.model.PlaylistAuditSummary
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.SyncResult
import com.savewave.app.model.TrackFeedbackEvent
import com.savewave.app.model.TrackFeedbackEventType
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.TuneArkBackupDto
import com.savewave.app.model.WebDavConfig
import com.savewave.app.network.ScrobbleStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

class TrackStore private constructor(
    private val filesDir: File,
    private val cacheDir: File,
    private val appContext: Context?
) : ScrobbleStore {

    constructor(context: Context) : this(context.filesDir, context.cacheDir, context)

    @VisibleForTesting
    internal constructor(filesDir: File, cacheDir: File) : this(filesDir, cacheDir, null)

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        prettyPrint = false
        encodeDefaults = true
    }

    private val stateFile = File(filesDir, "savewave_state.json")
    private val backupFile = File(filesDir, "savewave_state.json.bak")
    private val playbackFile = File(filesDir, "playback_state.json")
    val audioDir: File = File(filesDir, "audio").apply { mkdirs() }
    val mixCacheDir: File = File(cacheDir, "mix_cache").apply { mkdirs() }

    private val lock = Any()
    private val likeFileLock = Any()
    private val playbackWriteLock = Any()
    @Volatile
    private var dirty = false
    @Volatile
    private var playbackDirty = false
    @Volatile
    private var primaryVerifiedOnDisk = false
    private val _state = MutableStateFlow(loadInitial())
    override val state: StateFlow<AppDatabaseState> = _state.asStateFlow()

    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushTrigger = Channel<Unit>(Channel.CONFLATED)
    private val playbackFlushTrigger = Channel<Unit>(Channel.CONFLATED)

    init {
        if (dirty) flushTrigger.trySend(Unit)
        flushScope.launch {
            for (signal in flushTrigger) {
                delay(1200L)
                try {
                    flushNow(withBackup = false)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    if (dirty) {
                        delay(2000L)
                        flushTrigger.trySend(Unit)
                    }
                }
            }
        }
        flushScope.launch {
            for (signal in playbackFlushTrigger) {
                delay(350L)
                try {
                    flushPlaybackNow()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    if (playbackDirty) {
                        delay(1500L)
                        playbackFlushTrigger.trySend(Unit)
                    }
                }
            }
        }
    }

    private val secretPrefs: SharedPreferences by lazy {
        val ctx = requireNotNull(appContext) { "EncryptedSharedPreferences requires Android Context" }
        val masterKey = MasterKey.Builder(ctx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            ctx,
            "savewave_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun loadInitial(): AppDatabaseState {
        val loadedPlayback = if (playbackFile.isFile) {
            runCatching { json.decodeFromString<PlaybackSnapshot>(playbackFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null
        for (candidate in listOf(stateFile, backupFile)) {
            if (!candidate.isFile) continue
            try {
                val decoded = json.decodeFromString<AppDatabaseState>(candidate.readText(Charsets.UTF_8))
                val sanitized = sanitizeMissingFiles(decoded)
                if (candidate == stateFile) {
                    primaryVerifiedOnDisk = true
                } else if (candidate == backupFile) {
                    val promoted = runCatching { AtomicFiles.copyAtomic(backupFile, stateFile, sync = true) }.getOrDefault(false)
                    primaryVerifiedOnDisk = promoted
                    if (!promoted) dirty = true
                }
                return if (loadedPlayback != null) sanitized.copy(playback = loadedPlayback) else sanitized
            } catch (_: Exception) {
            }
        }
        return if (loadedPlayback != null) AppDatabaseState(playback = loadedPlayback) else AppDatabaseState()
    }

    private fun sanitizeMissingFiles(raw: AppDatabaseState): AppDatabaseState {
        val fixedTracks = raw.tracks.map { t ->
            val path = t.localPath
            if (t.status == TrackStatus.READY_OFFLINE && !isLocalMediaPresentFast(path)) {
                t.copy(
                    localPath = null,
                    status = if (t.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
                )
            } else if (t.status == TrackStatus.HEALING) {
                t.copy(status = if (t.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL)
            } else {
                t
            }
        }
        val validCustomBg = CustomBackgroundStorage.resolveExistingPath(raw.customBgPath)
        return raw.copy(tracks = fixedTracks, customBgPath = validCustomBg).let { state ->
            if (!state.vpnAutoDefaultMigrated && state.proxy.mode == ProxyMode.OFF) {
                state.copy(
                    proxy = state.proxy.copy(mode = ProxyMode.BUILTIN_AUTO),
                    vpnAutoDefaultMigrated = true
                )
            } else if (!state.vpnAutoDefaultMigrated) {
                state.copy(vpnAutoDefaultMigrated = true)
            } else {
                state
            }
        }
    }

    private fun persistLocked(next: AppDatabaseState, withBackup: Boolean = true) {
        val encoded = json.encodeToString(next)
        if (withBackup && primaryVerifiedOnDisk && stateFile.isFile) {
            runCatching { AtomicFiles.copyAtomic(stateFile, backupFile, sync = false) }
        }
        AtomicFiles.writeTextAtomic(stateFile, encoded, sync = true)
        primaryVerifiedOnDisk = true
        dirty = false
        _state.value = next
    }

    fun flushPlaybackNow() {
        synchronized(playbackWriteLock) {
            val snap = synchronized(lock) {
                if (!playbackDirty) return
                playbackDirty = false
                _state.value.playback
            }
            try {
                AtomicFiles.writeTextAtomic(playbackFile, json.encodeToString(snap), sync = false)
            } catch (t: Throwable) {
                synchronized(lock) { playbackDirty = true }
                throw t
            }
        }
    }

    fun flushNow(withBackup: Boolean = true) {
        synchronized(lock) {
            if (dirty) {
                persistLocked(_state.value, withBackup = withBackup)
            } else if (withBackup && primaryVerifiedOnDisk && stateFile.isFile) {
                runCatching { AtomicFiles.copyAtomic(stateFile, backupFile, sync = false) }
            }
        }
        runCatching { flushPlaybackNow() }
    }

    fun upsertPlaylistAndTracks(playlist: PlaylistEntry, incomingTracks: List<TrackItem>) {
        synchronized(lock) {
            val cur = _state.value
            val updatedPlaylists = cur.playlists.filterNot { it.id == playlist.id } + playlist
            val existingById = cur.tracks.associateBy { it.id }
            val mergedIncoming = incomingTracks.map { inc ->
                val prev = existingById[inc.id]
                if (prev != null && prev.userEdited) {
                    prev.copy(
                        originalAvailable = inc.originalAvailable,
                        directStreamUrl = inc.directStreamUrl ?: prev.directStreamUrl
                    )
                } else if (prev != null && prev.isPlayableOffline && isLocalMediaPresentFast(prev.localPath)) {
                    prev.copy(
                        artist = inc.artist,
                        title = inc.title,
                        albumName = inc.albumName ?: prev.albumName,
                        ymTrackId = inc.ymTrackId ?: prev.ymTrackId,
                        coverUrl = inc.coverUrl ?: prev.coverUrl,
                        durationSec = if (inc.durationSec > 0) inc.durationSec else prev.durationSec,
                        originalAvailable = inc.originalAvailable
                    )
                } else if (prev != null) {
                    inc.copy(
                        healedSource = prev.healedSource,
                        healedUrl = prev.healedUrl,
                        matchConfidence = prev.matchConfidence,
                        lyricsOffsetMs = prev.lyricsOffsetMs,
                        replayGainDb = prev.replayGainDb,
                        replayGainPeak = prev.replayGainPeak
                    )
                } else {
                    inc
                }
            }
            val otherTracks = cur.tracks.filterNot { it.playlistId == playlist.id }
            persistLocked(cur.copy(playlists = updatedPlaylists, tracks = otherTracks + mergedIncoming), withBackup = true)
        }
    }

    /** Incremental sync: appends newly added remote tracks, keeps existing tracks + local files + user edits untouched. */
    fun syncPlaylistIncremental(playlist: PlaylistEntry, incomingTracks: List<TrackItem>): SyncResult {
        return synchronized(lock) {
            val cur = _state.value
            val updatedPlaylists = cur.playlists.filterNot { it.id == playlist.id } + playlist.copy(
                lastSyncedMs = System.currentTimeMillis()
            )
            val existingInPlaylist = cur.tracks.filter { it.playlistId == playlist.id }
            val byId = existingInPlaylist.associateBy { it.id }
            val byKey = existingInPlaylist.associateBy { trackMatchKey(it) }

            var added = 0
            var kept = 0
            val updatedById = existingInPlaylist.associateBy { it.id }.toMutableMap()
            val newOnes = mutableListOf<TrackItem>()

            for (inc in incomingTracks) {
                val prev = byId[inc.id] ?: byKey[trackMatchKey(inc)]
                if (prev == null) {
                    newOnes += inc
                    added++
                } else {
                    kept++
                    updatedById[prev.id] = mergePreservingLocal(prev, inc)
                }
            }
            val orderedExisting = existingInPlaylist.map { updatedById[it.id] ?: it }
            val otherTracks = cur.tracks.filterNot { it.playlistId == playlist.id }
            persistLocked(
                cur.copy(playlists = updatedPlaylists, tracks = otherTracks + orderedExisting + newOnes),
                withBackup = true
            )
            SyncResult(added = added, kept = kept)
        }
    }

    private fun mergePreservingLocal(prev: TrackItem, inc: TrackItem): TrackItem {
        if (prev.userEdited) {
            return prev.copy(
                originalAvailable = inc.originalAvailable,
                directStreamUrl = inc.directStreamUrl ?: prev.directStreamUrl,
                ymTrackId = prev.ymTrackId ?: inc.ymTrackId
            )
        }
        val hasLocal = prev.isPlayableOffline && isLocalMediaPresentFast(prev.localPath)
        return if (hasLocal) {
            prev.copy(
                albumName = prev.albumName ?: inc.albumName,
                coverUrl = prev.coverUrl ?: inc.coverUrl,
                ymTrackId = prev.ymTrackId ?: inc.ymTrackId,
                durationSec = if (prev.durationSec > 0) prev.durationSec else inc.durationSec,
                originalAvailable = inc.originalAvailable
            )
        } else {
            prev.copy(
                coverUrl = prev.coverUrl ?: inc.coverUrl,
                albumName = prev.albumName ?: inc.albumName,
                ymTrackId = prev.ymTrackId ?: inc.ymTrackId,
                directStreamUrl = inc.directStreamUrl ?: prev.directStreamUrl,
                originalAvailable = inc.originalAvailable
            )
        }
    }

    fun updateTrack(trackId: String, transform: (TrackItem) -> TrackItem) {
        updateTrackIfPresent(trackId, transform)
    }

    fun updateTrackIfPresent(trackId: String, transform: (TrackItem) -> TrackItem): Boolean {
        return synchronized(lock) {
            val cur = _state.value
            if (cur.tracks.none { it.id == trackId }) return@synchronized false
            val nextTracks = cur.tracks.map { if (it.id == trackId) transform(it) else it }
            _state.value = cur.copy(tracks = nextTracks)
            dirty = true
            flushTrigger.trySend(Unit)
            true
        }
    }

    fun setHealQueue(ids: List<String>) {
        synchronized(lock) {
            val cur = _state.value
            val distinctIds = ids.distinct()
            persistLocked(cur.copy(healQueueIds = distinctIds), withBackup = false)
        }
    }

    fun appendToHealQueue(ids: Collection<String>): Int {
        if (ids.isEmpty()) return 0
        return synchronized(lock) {
            val cur = _state.value
            val merged = (cur.healQueueIds + ids).distinct()
            val added = merged.size - cur.healQueueIds.size
            if (added > 0) {
                persistLocked(cur.copy(healQueueIds = merged), withBackup = false)
            }
            added
        }
    }

    fun peekHealQueue(limit: Int): List<String> = synchronized(lock) {
        _state.value.healQueueIds.take(limit)
    }

    fun removeFromHealQueue(ids: Collection<String>) {
        val dropSet = ids.toSet()
        if (dropSet.isEmpty()) return
        synchronized(lock) {
            val cur = _state.value
            if (cur.healQueueIds.none { it in dropSet }) return
            val rest = cur.healQueueIds.filterNot { it in dropSet }
            _state.value = cur.copy(healQueueIds = rest)
            dirty = true
            flushTrigger.trySend(Unit)
        }
    }

    fun remainingHealQueueCount(): Int = synchronized(lock) { _state.value.healQueueIds.size }

    /**
     * Atomically removes either [playlistId] or all playlists/tracks when [playlistId] is null.
     * Deletes referenced audio files outside [lock]; caller should invoke on Dispatchers.IO.
     */
    fun clearPlaylistsAndTracks(playlistId: String?): Set<String> {
        val (pathsToDelete, removedIds) = synchronized(lock) {
            val cur = _state.value
            val doomedTracks = if (playlistId == null) {
                cur.tracks
            } else {
                cur.tracks.filter { it.playlistId == playlistId }
            }
            val nextPlaylists = if (playlistId == null) {
                emptyList()
            } else {
                cur.playlists.filterNot { it.id == playlistId }
            }
            val nextTracks = if (playlistId == null) {
                emptyList()
            } else {
                cur.tracks.filterNot { it.playlistId == playlistId }
            }
            val doomedIds = doomedTracks.map { it.id }.toSet()
            val nextQueue = if (playlistId == null) emptyList() else cur.healQueueIds.filterNot { it in doomedIds }
            val now = System.currentTimeMillis()
            val nextDelTracks = com.savewave.app.sync.LibraryMergeEngine.mergeMapsMax(
                cur.deletedTrackIds,
                doomedIds.associateWith { now },
                now
            )
            val plIds = if (playlistId != null) setOf(playlistId) else cur.playlists.map { it.id }.toSet()
            val nextDelPlaylists = com.savewave.app.sync.LibraryMergeEngine.mergeMapsMax(
                cur.deletedPlaylistIds,
                plIds.associateWith { now },
                now
            )
            persistLocked(
                cur.copy(
                    playlists = nextPlaylists,
                    tracks = nextTracks,
                    healQueueIds = nextQueue,
                    deletedTrackIds = nextDelTracks,
                    deletedPlaylistIds = nextDelPlaylists
                ),
                withBackup = true
            )
            val remainingPaths = nextTracks.mapNotNull { it.localPath }.toSet()
            doomedTracks.mapNotNull { it.localPath }.filter { it !in remainingPaths } to doomedIds
        }
        pathsToDelete.forEach { path -> deleteAppOwnedAudioFile(path) }
        if (playlistId == null) {
            runCatching {
                audioDir.listFiles()?.forEach { f -> if (f.isFile) f.delete() }
            }
        }
        return removedIds
    }

    fun removeTracksByIds(
        trackIds: Collection<String>,
        deleteLocalFiles: Boolean = true,
        pruneEmptyPlaylists: Boolean = false
    ): Set<String> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptySet()
        val (pathsToDelete, removedIds) = synchronized(lock) {
            val cur = _state.value
            val doomedTracks = cur.tracks.filter { it.id in targetSet }
            if (doomedTracks.isEmpty()) return@synchronized emptyList<String>() to emptySet()
            val doomedIds = doomedTracks.map { it.id }.toSet()
            val nextTracks = cur.tracks.filterNot { it.id in doomedIds }
            val nextQueue = cur.healQueueIds.filterNot { it in doomedIds }
            val now = System.currentTimeMillis()
            val nextDelTracks = com.savewave.app.sync.LibraryMergeEngine.mergeMapsMax(
                cur.deletedTrackIds,
                doomedIds.associateWith { now },
                now
            )
            val (nextPlaylists, nextDelPlaylists) = if (pruneEmptyPlaylists) {
                val affectedPlaylistIds = doomedTracks.map { it.playlistId }.toSet()
                val survivingPlaylistIds = nextTracks.mapTo(HashSet()) { it.playlistId }
                val emptyAffectedIds = affectedPlaylistIds.filterNot { it in survivingPlaylistIds }.toSet()
                if (emptyAffectedIds.isNotEmpty()) {
                    cur.playlists.filterNot { it.id in emptyAffectedIds } to
                        com.savewave.app.sync.LibraryMergeEngine.mergeMapsMax(
                            cur.deletedPlaylistIds,
                            emptyAffectedIds.associateWith { now },
                            now
                        )
                } else {
                    cur.playlists to cur.deletedPlaylistIds
                }
            } else {
                cur.playlists to cur.deletedPlaylistIds
            }
            persistLocked(
                cur.copy(
                    playlists = nextPlaylists,
                    tracks = nextTracks,
                    healQueueIds = nextQueue,
                    deletedTrackIds = nextDelTracks,
                    deletedPlaylistIds = nextDelPlaylists
                ),
                withBackup = true
            )
            val remainingPaths = nextTracks.mapNotNull { it.localPath }.toSet()
            doomedTracks.mapNotNull { it.localPath }.filter { it !in remainingPaths } to doomedIds
        }
        if (deleteLocalFiles) {
            pathsToDelete.forEach { path -> deleteAppOwnedAudioFile(path) }
        }
        return removedIds
    }

    fun restoreTracks(items: Collection<TrackItem>): Int {
        if (items.isEmpty()) return 0
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            val existingIds = cur.tracks.map { it.id }.toHashSet()
            val validPlaylistIds = cur.playlists.map { it.id }.toHashSet()
            val toRestore = items
                .filter { it.id !in existingIds && it.playlistId in validPlaylistIds }
                .map { it.copy(updatedAtMs = now) }
            if (toRestore.isEmpty()) return@synchronized 0
            val restoredIds = toRestore.map { it.id }.toSet()
            persistLocked(
                cur.copy(
                    tracks = cur.tracks + toRestore,
                    deletedTrackIds = cur.deletedTrackIds - restoredIds
                ),
                withBackup = true
            )
            toRestore.size
        }
    }

    fun cleanupOrphanAudioPaths(candidatePaths: Collection<String>) {
        if (candidatePaths.isEmpty()) return
        val unused = synchronized(lock) {
            val activePaths = _state.value.tracks.mapNotNull { it.localPath }.toHashSet()
            candidatePaths.filter { it.isNotBlank() && it !in activePaths }.distinct()
        }
        unused.forEach { path -> deleteAppOwnedAudioFile(path) }
    }

    fun cleanupOrphanAudioPathsAsync(candidatePaths: Collection<String>) {
        if (candidatePaths.isEmpty()) return
        flushScope.launch {
            cleanupOrphanAudioPaths(candidatePaths)
        }
    }

    /**
     * Deletes ONLY the downloaded local audio files for [trackIds], keeping the tracks
     * in their playlists and restoring their pre-download status so "Not downloaded" increments.
     */
    fun resetDownloadedFiles(trackIds: Collection<String>, onlyAppOwned: Boolean = false): Set<String> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptySet()
        val (pathsToDelete, resetIds) = synchronized(lock) {
            val cur = _state.value
            val targets = cur.tracks.filter { t ->
                t.id in targetSet &&
                    (!t.localPath.isNullOrBlank() || t.status == TrackStatus.READY_OFFLINE) &&
                    (!onlyAppOwned || isAppOwnedAudioPath(t.localPath))
            }
            if (targets.isEmpty()) return@synchronized emptyList<String>() to emptySet()
            val resetSet = targets.map { it.id }.toSet()
            val nextTracks = cur.tracks.map { t ->
                if (t.id in resetSet) {
                    t.copy(
                        localPath = null,
                        localExt = null,
                        lastError = null,
                        status = if (t.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
                    )
                } else {
                    t
                }
            }
            persistLocked(cur.copy(tracks = nextTracks), withBackup = true)
            val keptPaths = nextTracks.mapNotNull { it.localPath }.toSet()
            targets.mapNotNull { it.localPath }.filter { it !in keptPaths } to resetSet
        }
        pathsToDelete.forEach { path -> deleteAppOwnedAudioFile(path) }
        return resetIds
    }

    fun reconcileMissingLocalFiles(): Int {
        val snapshotTracks = _state.value.tracks
        val snapshotPathsById = snapshotTracks.associate { it.id to it.localPath }
        val hasContentUris = snapshotTracks.any { it.status == TrackStatus.READY_OFFLINE && it.localPath?.startsWith("content://") == true }
        val existingMediaIds: Set<Long>? = if (hasContentUris) queryExistingMediaStoreIds() else null
        return synchronized(lock) {
            val cur = _state.value
            var changed = 0
            val fixed = cur.tracks.map { t ->
                val path = t.localPath
                var next = t
                val isPresent = when {
                    path.isNullOrBlank() -> false
                    path.startsWith("content://") -> {
                        val id = path.substringAfterLast('/').toLongOrNull()
                        val unchangedSinceSnapshot = snapshotPathsById[t.id] == path
                        if (id != null && existingMediaIds != null && unchangedSinceSnapshot) id in existingMediaIds else true
                    }
                    else -> File(path).isFile
                }
                if (next.status == TrackStatus.READY_OFFLINE && !isPresent) {
                    changed++
                    next = next.copy(
                        localPath = null,
                        localExt = null,
                        status = if (next.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
                    )
                }
                if (next.sourcePlatform == SourcePlatform.LOCAL_FILE && !next.userEdited && next.artist == "Неизвестный") {
                    val (parsedArtist, parsedTitle) = LocalAudioImporter.parseArtistAndTitle(next.artist, next.title, null)
                    if (parsedArtist != next.artist || parsedTitle != next.title) {
                        changed++
                        next = next.copy(artist = parsedArtist, title = parsedTitle)
                    }
                }
                next
            }
            if (changed > 0) {
                persistLocked(cur.copy(tracks = fixed), withBackup = false)
            }
            changed
        }
    }

    fun updateWebDavConfig(config: WebDavConfig, password: String?) {
        if (password != null) {
            secretPrefs.edit().putString("webdav_password", password).apply()
        }
        synchronized(lock) {
            persistLocked(_state.value.copy(webDav = config))
        }
    }

    fun getWebDavPassword(): String = secretPrefs.getString("webdav_password", "") ?: ""

    fun updateOpenSubsonicConfig(config: com.savewave.app.model.OpenSubsonicConfig, password: String?) {
        if (password != null) {
            secretPrefs.edit().putString("opensubsonic_password", password).apply()
        }
        synchronized(lock) {
            persistLocked(_state.value.copy(openSubsonic = config))
        }
    }

    fun getOpenSubsonicPassword(): String = secretPrefs.getString("opensubsonic_password", "") ?: ""

    fun updateCloudAccountConfig(config: com.savewave.app.model.CloudAccountConfig) {
        synchronized(lock) {
            persistLocked(_state.value.copy(cloudAccount = config))
        }
    }

    fun applyCloudSyncedState(merged: AppDatabaseState, cloudAccount: com.savewave.app.model.CloudAccountConfig) {
        synchronized(lock) {
            val sanitized = sanitizeMissingFiles(merged.copy(cloudAccount = cloudAccount))
            persistLocked(sanitized, withBackup = true)
        }
    }

    fun saveCloudSecrets(
        authToken: String? = null,
        vaultKeyB64: String? = null,
        recoveryKey: String? = null,
        clearAll: Boolean = false
    ) {
        val ed = secretPrefs.edit()
        if (clearAll) {
            ed.remove("cloud_auth_token").remove("cloud_vault_key_b64").remove("cloud_recovery_key")
        } else {
            if (authToken != null) ed.putString("cloud_auth_token", authToken)
            if (vaultKeyB64 != null) ed.putString("cloud_vault_key_b64", vaultKeyB64)
            if (recoveryKey != null) ed.putString("cloud_recovery_key", recoveryKey)
        }
        ed.apply()
    }

    fun getCloudAuthToken(): String = secretPrefs.getString("cloud_auth_token", "") ?: ""
    fun getCloudVaultKeyB64(): String = secretPrefs.getString("cloud_vault_key_b64", "") ?: ""
    fun getCloudRecoveryKey(): String = secretPrefs.getString("cloud_recovery_key", "") ?: ""

    fun saveScrobbleSecrets(lbToken: String? = null, lfmKey: String? = null, lfmSecret: String? = null, lfmSession: String? = null) {
        val ed = secretPrefs.edit()
        if (lbToken != null) ed.putString("scrobble_lb_token", lbToken.trim())
        if (lfmKey != null) ed.putString("scrobble_lfm_key", lfmKey.trim())
        if (lfmSecret != null) ed.putString("scrobble_lfm_secret", lfmSecret.trim())
        if (lfmSession != null) ed.putString("scrobble_lfm_session", lfmSession.trim())
        ed.apply()
    }

    override fun getListenBrainzToken(): String = secretPrefs.getString("scrobble_lb_token", "") ?: ""
    override fun getLastFmApiKey(): String = secretPrefs.getString("scrobble_lfm_key", "") ?: ""
    override fun getLastFmApiSecret(): String = secretPrefs.getString("scrobble_lfm_secret", "") ?: ""
    override fun getLastFmSessionKey(): String = secretPrefs.getString("scrobble_lfm_session", "") ?: ""

    fun updateScrobbleConfig(config: com.savewave.app.model.ScrobbleConfig) {
        synchronized(lock) {
            persistLocked(_state.value.copy(scrobble = config))
        }
    }

    override fun enqueuePendingScrobble(event: com.savewave.app.model.PendingScrobbleEvent) {
        synchronized(lock) {
            val cur = _state.value
            val next = (cur.pendingScrobbles + event).takeLast(500)
            _state.value = cur.copy(pendingScrobbles = next)
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    override fun applyScrobbleFlushResults(
        lbSentIds: Set<String>,
        lfmSentIds: Set<String>,
        lbTtlCutoffSec: Long,
        listenBrainzEnabled: Boolean,
        lastFmEnabled: Boolean
    ): Int {
        synchronized(lock) {
            val cur = _state.value
            val remaining = cur.pendingScrobbles.mapNotNull { ev ->
                val lbDone = ev.sentListenBrainz || ev.id in lbSentIds ||
                    !listenBrainzEnabled || ev.listenedAtSec < lbTtlCutoffSec
                val lfmDone = ev.sentLastFm || ev.id in lfmSentIds || !lastFmEnabled
                if (lbDone && lfmDone) null
                else ev.copy(sentListenBrainz = lbDone, sentLastFm = lfmDone)
            }.takeLast(500)
            if (remaining != cur.pendingScrobbles) {
                persistLocked(cur.copy(pendingScrobbles = remaining))
            }
            return remaining.size
        }
    }

    fun updateAutoBackupConfig(enabled: Boolean, intervalDays: Int, uploadToWebDav: Boolean) {
        synchronized(lock) {
            val cur = _state.value
            val next = cur.autoBackup.copy(
                enabled = enabled,
                intervalDays = intervalDays.coerceIn(1, 30),
                uploadToWebDav = uploadToWebDav
            )
            persistLocked(cur.copy(autoBackup = next))
        }
    }

    fun markAutoBackupDone(timestampMs: Long) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(cur.copy(autoBackup = cur.autoBackup.copy(lastAutoBackupMs = timestampMs)))
        }
    }

    fun updatePlaylistAutoSync(enabled: Boolean, autoDownloadWifiOnly: Boolean, intervalHours: Int = 24) {
        synchronized(lock) {
            val cur = _state.value
            val next = cur.playlistAutoSync.copy(
                enabled = enabled,
                autoDownloadWifiOnly = autoDownloadWifiOnly,
                intervalHours = intervalHours.coerceIn(6, 168)
            )
            persistLocked(cur.copy(playlistAutoSync = next))
        }
    }

    fun markPlaylistAutoSyncDone(timestampMs: Long) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(cur.copy(playlistAutoSync = cur.playlistAutoSync.copy(lastAutoSyncMs = timestampMs)))
        }
    }

    fun saveYmToken(token: String) {
        secretPrefs.edit().putString("ym_token", token.trim()).apply()
    }

    fun getYmToken(): String = secretPrefs.getString("ym_token", "") ?: ""

    fun saveYmCookieHeader(cookieHeader: String) {
        secretPrefs.edit().putString("ym_cookie_header", cookieHeader.trim()).apply()
    }

    fun getYmCookieHeader(): String = secretPrefs.getString("ym_cookie_header", "") ?: ""

    fun saveVkWebAuth(accessToken: String, clientId: String, cookieHeader: String) {
        val ed = secretPrefs.edit()
        if (accessToken.isNotBlank()) ed.putString("vk_web_token", accessToken.trim())
        if (clientId.isNotBlank()) ed.putString("vk_client_id", clientId.trim())
        if (cookieHeader.isNotBlank()) ed.putString("vk_cookie_header", cookieHeader.trim())
        ed.apply()
    }

    fun getVkWebToken(): String = secretPrefs.getString("vk_web_token", "") ?: ""

    fun getVkClientId(): String = secretPrefs.getString("vk_client_id", "") ?: ""

    fun getVkCookieHeader(): String = secretPrefs.getString("vk_cookie_header", "") ?: ""

    fun saveStationSpkiPin(deviceId: String, spkiSha256Hex: String) {
        if (deviceId.isBlank() || spkiSha256Hex.isBlank()) return
        secretPrefs.edit().putString("station_pin_$deviceId", spkiSha256Hex.lowercase()).commit()
    }

    fun getStationSpkiPin(deviceId: String): String? =
        secretPrefs.getString("station_pin_$deviceId", null)?.takeIf { it.isNotBlank() }

    fun clearStationSpkiPin(deviceId: String) {
        secretPrefs.edit().remove("station_pin_$deviceId").commit()
    }

    fun updateProxyConfig(proxy: ProxyConfig) {
        synchronized(lock) {
            persistLocked(_state.value.copy(proxy = proxy, vpnAutoDefaultMigrated = true))
        }
    }

    fun updateProxyConfig(transform: (ProxyConfig) -> ProxyConfig) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(cur.copy(proxy = transform(cur.proxy), vpnAutoDefaultMigrated = true))
        }
    }

    fun upsertSingleTrack(playlist: PlaylistEntry, incoming: TrackItem): TrackItem {
        return synchronized(lock) {
            val cur = _state.value
            val hasPlaylist = cur.playlists.any { it.id == playlist.id }
            val nextPlaylists = if (hasPlaylist) {
                cur.playlists.map { if (it.id == playlist.id) it.copy(lastSyncedMs = System.currentTimeMillis()) else it }
            } else {
                cur.playlists + playlist
            }
            val prev = cur.tracks.firstOrNull { it.id == incoming.id }
            val merged = if (prev != null && prev.isPlayableOffline && isLocalMediaPresentFast(prev.localPath)) {
                prev.copy(
                    coverUrl = incoming.coverUrl ?: prev.coverUrl,
                    albumName = incoming.albumName ?: prev.albumName,
                    ymTrackId = incoming.ymTrackId ?: prev.ymTrackId
                )
            } else {
                incoming
            }
            val nextTracks = cur.tracks.filterNot { it.id == merged.id } + merged
            persistLocked(cur.copy(playlists = nextPlaylists, tracks = nextTracks), withBackup = true)
            merged
        }
    }

    fun updateSettings(
        qualityMode: AudioQualityMode? = null,
        exportTemplate: ExportFolderTemplate? = null,
        autoExportToPhoneMusic: Boolean? = null,
        amoledTheme: Boolean? = null,
        themeId: AppThemeId? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            val (resolvedTheme, resolvedAmoled) = resolveThemeSettings(cur, amoledTheme, themeId)
            persistLocked(
                cur.copy(
                    qualityMode = qualityMode ?: cur.qualityMode,
                    exportTemplate = exportTemplate ?: cur.exportTemplate,
                    autoExportToPhoneMusic = autoExportToPhoneMusic ?: cur.autoExportToPhoneMusic,
                    amoledTheme = resolvedAmoled,
                    themeId = resolvedTheme
                )
            )
        }
    }

    fun updateAtmosphere(
        fogSpeed: Float? = null,
        fogIntensity: Float? = null,
        subtleAnimations: Boolean? = null,
        dynamicCoverFog: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            val cleanSpeed = fogSpeed?.let { if (it.isFinite()) it.coerceIn(0f, 1.5f) else 0.35f }
                ?: cur.effectiveFogSpeed
            val cleanIntensity = fogIntensity?.let { if (it.isFinite()) it.coerceIn(0f, 1.4f) else 0.70f }
                ?: cur.effectiveFogIntensity
            val next = cur.copy(
                fogSpeed = cleanSpeed,
                fogIntensity = cleanIntensity,
                subtleAnimations = subtleAnimations ?: cur.subtleAnimations,
                dynamicCoverFog = dynamicCoverFog ?: cur.dynamicCoverFog
            )
            if (next == cur) return
            _state.value = next
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun updateCustomBackground(
        path: String? = null,
        clearPath: Boolean = false,
        dim: Float? = null,
        blurDp: Float? = null,
        fogOverlay: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            val nextPath = when {
                clearPath -> null
                path != null -> CustomBackgroundStorage.resolveExistingPath(path)
                else -> cur.customBgPath
            }
            val nextDim = dim?.let { if (it.isFinite()) it.coerceIn(0f, 0.90f) else 0.45f }
                ?: cur.effectiveCustomBgDim
            val nextBlur = blurDp?.let { if (it.isFinite()) it.coerceIn(0f, 28f) else 0f }
                ?: cur.effectiveCustomBgBlurDp
            val next = cur.copy(
                customBgPath = nextPath,
                customBgDim = nextDim,
                customBgBlurDp = nextBlur,
                customBgFogOverlay = fogOverlay ?: cur.customBgFogOverlay
            )
            if (next == cur) return
            _state.value = next
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun getEqProfile(deviceKey: String?): com.savewave.app.model.EqProfileConfig {
        if (deviceKey.isNullOrBlank()) return _state.value.defaultEq
        var shouldFlush = false
        val result = synchronized(lock) {
            val cur = _state.value
            val hit = cur.bluetoothEqProfiles[deviceKey]
            if (hit != null && cur.bluetoothEqProfiles.keys.lastOrNull() != deviceKey) {
                val map = cur.bluetoothEqProfiles.toMutableMap()
                map.remove(deviceKey)
                map[deviceKey] = hit
                _state.value = cur.copy(bluetoothEqProfiles = map, eqOrderSeq = cur.eqOrderSeq + 1L)
                dirty = true
                shouldFlush = true
            }
            hit ?: cur.defaultEq
        }
        if (shouldFlush) flushTrigger.trySend(Unit)
        return result
    }

    fun saveEqProfile(
        deviceKey: String?,
        config: com.savewave.app.model.EqProfileConfig,
        activeDeviceKey: String? = deviceKey
    ) {
        val clean = config.copy(bassStrength = config.bassStrength.coerceIn(0, 1000))
        synchronized(lock) {
            val cur = _state.value
            val next = if (deviceKey.isNullOrBlank()) {
                if (cur.defaultEq == clean) return
                cur.copy(defaultEq = clean)
            } else {
                val map = cur.bluetoothEqProfiles.toMutableMap()
                map.remove(deviceKey)
                map[deviceKey] = clean
                while (map.size > 30) {
                    val evictKey = map.keys.firstOrNull { it != deviceKey && it != activeDeviceKey } ?: break
                    map.remove(evictKey)
                }
                if (cur.bluetoothEqProfiles.keys.toList() == map.keys.toList() && cur.bluetoothEqProfiles == map) return
                cur.copy(bluetoothEqProfiles = map, eqOrderSeq = cur.eqOrderSeq + 1L)
            }
            _state.value = next
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun updateCustomTheme(config: CustomThemeConfig, activate: Boolean = true) {
        val clean = config.sanitized()
        synchronized(lock) {
            val cur = _state.value
            val nextTheme = if (activate) AppThemeId.CUSTOM else cur.effectiveTheme
            val nextAmoled = if (nextTheme == AppThemeId.CUSTOM) {
                clean.base == CustomThemeBase.AMOLED
            } else {
                nextTheme == AppThemeId.AMOLED
            }
            persistLocked(
                cur.copy(
                    customTheme = clean,
                    themeId = nextTheme,
                    amoledTheme = nextAmoled
                )
            )
        }
    }

    fun recordFeedbackEvent(
        trackId: String,
        artist: String,
        title: String,
        type: TrackFeedbackEventType
    ) {
        val cleanArtist = artist.trim()
        if (cleanArtist.isBlank()) return
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 86_400_000L
        synchronized(lock) {
            val cur = _state.value
            val nextEvents = (cur.feedbackEvents.filter { it.atEpochMs >= cutoff } +
                TrackFeedbackEvent(trackId, cleanArtist, title.trim(), type, now)).takeLast(2000)
            _state.value = cur.copy(feedbackEvents = nextEvents)
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun saveDailyMix(mix: DailyMixState) {
        synchronized(lock) {
            val cur = _state.value
            val mergedDisliked = (cur.dailyMix.dislikedArtists + mix.dislikedArtists)
                .map { DailyMixEngine.primaryArtist(it) }
                .filter { it.isNotBlank() }
                .distinctBy { TrackMatcher.normalize(it) }
                .takeLast(80)
            val dislikedNorm = mergedDisliked.map { TrackMatcher.normalize(it) }.toSet()
            val safeItems = mix.items.filter { item ->
                TrackMatcher.normalize(DailyMixEngine.primaryArtist(item.artist)) !in dislikedNorm
            }
            persistLocked(
                cur.copy(dailyMix = mix.copy(items = safeItems, dislikedArtists = mergedDisliked)),
                withBackup = false
            )
        }
    }

    fun dislikeDailyMixItem(item: DailyMixItem) {
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 86_400_000L
        val normArtist = DailyMixEngine.primaryArtist(item.artist)
        synchronized(lock) {
            val cur = _state.value
            val nextItems = cur.dailyMix.items.filterNot { it.id == item.id }
            val nextDisliked = (cur.dailyMix.dislikedArtists + normArtist).distinct().takeLast(80)
            val nextEvents = (cur.feedbackEvents.filter { it.atEpochMs >= cutoff } +
                TrackFeedbackEvent(item.id, item.artist, item.title, TrackFeedbackEventType.DISLIKE, now)).takeLast(2000)
            persistLocked(
                cur.copy(
                    dailyMix = cur.dailyMix.copy(items = nextItems, dislikedArtists = nextDisliked),
                    feedbackEvents = nextEvents
                ),
                withBackup = false
            )
        }
    }

    data class LikeLibraryOutcome(
        val alreadyLiked: Boolean,
        val savedTrack: TrackItem,
        val needsDownload: Boolean,
        val addedNewEntry: Boolean
    )

    fun likeTrackToLibrary(
        artist: String,
        title: String,
        albumName: String? = null,
        durationSec: Long = 0L,
        coverUrl: String? = null,
        sourcePlatform: SourcePlatform = SourcePlatform.DEEZER,
        ymTrackId: String? = null,
        sourceUrl: String? = null,
        cachedAudioFile: File? = null
    ): LikeLibraryOutcome {
        val cleanArtist = artist.trim().ifBlank { "Неизвестный" }
        val cleanTitle = title.trim().ifBlank { "Без названия" }
        val key = DailyMixEngine.trackKey(cleanArtist, cleanTitle)
            .ifBlank { "${cleanArtist.lowercase()}|${cleanTitle.lowercase()}" }
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 86_400_000L

        val keyHash = sha16(key)
        val outcome = synchronized(likeFileLock) {
            val alreadyOffline = synchronized(lock) {
                val cur = _state.value
                val existing = cur.tracks.firstOrNull { trackMatchKey(it) == key && key.isNotBlank() }
                existing != null && existing.isPlayableOffline && isLocalMediaPresentFast(existing.localPath)
            }

            val destFilePreCopied: Pair<String, File>? = if (!alreadyOffline && cachedAudioFile != null && cachedAudioFile.isFile && cachedAudioFile.length() >= 4096L) {
                val ext = cachedAudioFile.extension.lowercase().ifBlank { "m4a" }
                val safeId = "fav_$keyHash"
                val targetFile = File(audioDir, "$safeId.$ext")
                if (targetFile.isFile && targetFile.length() >= 4096L) {
                    ext to targetFile
                } else {
                    val partFile = File.createTempFile("${safeId}_", ".$ext.part", audioDir)
                    val ok = runCatching {
                        cachedAudioFile.copyTo(partFile, overwrite = true)
                        if (partFile.isFile && partFile.length() >= 4096L) {
                            AtomicFiles.moveReplacing(partFile, targetFile)
                            true
                        } else false
                    }.getOrDefault(false)
                    runCatching { partFile.delete() }
                    if (ok && targetFile.isFile && targetFile.length() >= 4096L) ext to targetFile else null
                }
            } else null

            var orphanToDelete: File? = null
            val res = synchronized(lock) {
                val cur = _state.value
                val targetPid = cur.likedPlaylistId ?: DailyMixEngine.LIKED_PLAYLIST_ID
                val playlists = if (cur.playlists.any { it.id == targetPid }) {
                    cur.playlists
                } else {
                    listOf(PlaylistEntry(id = targetPid, name = DailyMixEngine.LIKED_PLAYLIST_NAME, sourcePlatform = SourcePlatform.MANUAL)) + cur.playlists
                }

                val existing = cur.tracks.firstOrNull { trackMatchKey(it) == key && key.isNotBlank() }
                val alreadyLiked = key.isNotBlank() && key in cur.likedTrackKeys
                val nextEvents = (cur.feedbackEvents.filter { it.atEpochMs >= cutoff } +
                    TrackFeedbackEvent(existing?.id ?: key, cleanArtist, cleanTitle, TrackFeedbackEventType.LIKE, now)).takeLast(2000)
                val nextLikedKeys = if (key.isNotBlank()) cur.likedTrackKeys + key else cur.likedTrackKeys

                val (nextTracks, resultTrack, addedNew) = if (existing != null) {
                    val existingReady = existing.isPlayableOffline && isLocalMediaPresentFast(existing.localPath)
                    val upgraded = if (!existingReady && destFilePreCopied != null) {
                        existing.copy(
                            status = TrackStatus.READY_OFFLINE,
                            localPath = destFilePreCopied.second.absolutePath,
                            localExt = destFilePreCopied.first,
                            healedSource = "Плейлист дня",
                            lastError = null
                        )
                    } else {
                        if (destFilePreCopied != null && cur.tracks.none { it.localPath == destFilePreCopied.second.absolutePath }) {
                            orphanToDelete = destFilePreCopied.second
                        }
                        existing
                    }
                    val mapped = if (upgraded != existing) cur.tracks.map { if (it.id == existing.id) upgraded else it } else cur.tracks
                    Triple(mapped, upgraded, false)
                } else {
                    val baseTid = "fav_$keyHash"
                    val tid = if (cur.tracks.none { it.id == baseTid }) baseTid else "${baseTid}_${now.toString(36)}"
                    val created = TrackItem(
                        id = tid,
                        playlistId = targetPid,
                        artist = cleanArtist,
                        title = cleanTitle,
                        albumName = albumName,
                        ymTrackId = ymTrackId,
                        durationSec = durationSec,
                        sourcePlatform = sourcePlatform,
                        originalAvailable = true,
                        coverUrl = coverUrl,
                        status = if (destFilePreCopied != null) TrackStatus.READY_OFFLINE else TrackStatus.AVAILABLE_ORIGINAL,
                        healedSource = if (destFilePreCopied != null) "Плейлист дня" else null,
                        healedUrl = sourceUrl.takeIf { sourcePlatform == SourcePlatform.YOUTUBE || sourcePlatform == SourcePlatform.SOUNDCLOUD },
                        localPath = destFilePreCopied?.second?.absolutePath,
                        localExt = destFilePreCopied?.first,
                        addedAtEpochMs = now
                    )
                    Triple(cur.tracks + created, created, true)
                }

                persistLocked(
                    cur.copy(
                        playlists = playlists,
                        tracks = nextTracks,
                        likedPlaylistId = targetPid,
                        likedTrackKeys = nextLikedKeys,
                        likedTrackTimestamps = if (key.isNotBlank()) cur.likedTrackTimestamps + (key to now) else cur.likedTrackTimestamps,
                        unlikedTrackKeys = if (key.isNotBlank()) cur.unlikedTrackKeys - key else cur.unlikedTrackKeys,
                        feedbackEvents = nextEvents
                    ),
                    withBackup = true
                )
                LikeLibraryOutcome(
                    alreadyLiked = alreadyLiked,
                    savedTrack = resultTrack,
                    needsDownload = !resultTrack.isPlayableOffline,
                    addedNewEntry = addedNew
                )
            }
            if (orphanToDelete != null) {
                val safeToDelete = synchronized(lock) {
                    _state.value.tracks.none { it.localPath == orphanToDelete!!.absolutePath }
                }
                if (safeToDelete) deleteAppOwnedAudioFile(orphanToDelete!!.absolutePath)
            }
            res
        }
        return outcome
    }

    fun unlikeTrack(artist: String, title: String) {
        val key = DailyMixEngine.trackKey(artist, title)
        if (key.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cur = _state.value
            if (key !in cur.likedTrackKeys) return@synchronized
            persistLocked(
                cur.copy(
                    likedTrackKeys = cur.likedTrackKeys - key,
                    unlikedTrackKeys = com.savewave.app.sync.LibraryMergeEngine.mergeMapsMax(
                        cur.unlikedTrackKeys,
                        mapOf(key to now),
                        now
                    )
                ),
                withBackup = true
            )
        }
    }

    fun updateAudioDspSettings(
        skipSilence: Boolean? = null,
        crossfadeSec: Int? = null,
        replayGainEnabled: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(
                cur.copy(
                    skipSilence = skipSilence ?: cur.skipSilence,
                    crossfadeSec = (crossfadeSec ?: cur.crossfadeSec).coerceIn(0, 8),
                    replayGainEnabled = replayGainEnabled ?: cur.replayGainEnabled
                )
            )
        }
    }

    fun updateBehaviorSettings(
        autoResumeBluetooth: Boolean? = null,
        wifiOnlyDownloads: Boolean? = null,
        offlineOnly: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(
                cur.copy(
                    autoResumeBluetooth = autoResumeBluetooth ?: cur.autoResumeBluetooth,
                    wifiOnlyDownloads = wifiOnlyDownloads ?: cur.wifiOnlyDownloads,
                    offlineOnly = offlineOnly ?: cur.offlineOnly
                )
            )
        }
    }

    fun updateLibrarySort(sort: LibrarySort, ascending: Boolean) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(cur.copy(librarySort = sort, librarySortAscending = ascending), withBackup = false)
        }
    }

    fun createUserPlaylist(name: String): PlaylistEntry? {
        val cleanName = name.trim().take(80)
        if (cleanName.isBlank()) return null
        return synchronized(lock) {
            val cur = _state.value
            val existing = cur.playlists.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
            if (existing != null) return@synchronized existing
            val id = "usr_${System.currentTimeMillis()}_${cleanName.hashCode().toUInt().toString(16)}"
            val entry = PlaylistEntry(
                id = id,
                name = cleanName,
                sourcePlatform = SourcePlatform.LOCAL_FILE
            )
            persistLocked(cur.copy(playlists = cur.playlists + entry), withBackup = true)
            entry
        }
    }

    fun renamePlaylist(playlistId: String, newName: String): Boolean {
        val cleanName = newName.trim().take(80)
        if (cleanName.isBlank()) return false
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            if (cur.playlists.none { it.id == playlistId }) return@synchronized false
            val next = cur.playlists.map { if (it.id == playlistId) it.copy(name = cleanName, updatedAtMs = now) else it }
            persistLocked(cur.copy(playlists = next), withBackup = true)
            true
        }
    }

    fun assignTracksToPlaylist(
        trackIds: Collection<String>,
        targetPlaylistId: String,
        copy: Boolean
    ): SyncResult {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return SyncResult(0, 0)
        return synchronized(lock) {
            val cur = _state.value
            if (cur.playlists.none { it.id == targetPlaylistId }) return@synchronized SyncResult(0, 0)
            val existingKeysInTarget = cur.tracks
                .filter { it.playlistId == targetPlaylistId }
                .map { trackMatchKey(it) }
                .filter { it.isNotBlank() }
                .toMutableSet()
            var addedOrMoved = 0
            var skipped = 0
            val nextTracks = if (!copy) {
                cur.tracks.map { t ->
                    if (t.id !in targetSet) t
                    else if (t.playlistId == targetPlaylistId) { skipped++; t }
                    else {
                        val k = trackMatchKey(t)
                        if (k.isNotBlank() && !existingKeysInTarget.add(k)) { skipped++; t }
                        else { addedOrMoved++; t.copy(playlistId = targetPlaylistId) }
                    }
                }
            } else {
                val clones = mutableListOf<TrackItem>()
                cur.tracks.forEach { t ->
                    if (t.id in targetSet) {
                        val k = trackMatchKey(t)
                        if (t.playlistId == targetPlaylistId || (k.isNotBlank() && !existingKeysInTarget.add(k))) {
                            skipped++
                        } else {
                            addedOrMoved++
                            clones += t.copy(
                                id = "${t.id}_cp_${java.util.UUID.randomUUID().toString().take(8)}",
                                playlistId = targetPlaylistId,
                                addedAtEpochMs = System.currentTimeMillis()
                            )
                        }
                    }
                }
                cur.tracks + clones
            }
            if (addedOrMoved > 0) persistLocked(cur.copy(tracks = nextTracks), withBackup = true)
            SyncResult(added = addedOrMoved, kept = skipped)
        }
    }

    fun updateTrackMetadata(
        trackId: String,
        artist: String,
        title: String,
        albumName: String?,
        coverUrl: String?,
        customSourceUrl: String? = null
    ): TrackItem? {
        return synchronized(lock) {
            val cur = _state.value
            var updated: TrackItem? = null
            val nextTracks = cur.tracks.map { t ->
                if (t.id == trackId) {
                    val u = t.copy(
                        artist = artist.trim().ifBlank { t.artist },
                        title = title.trim().ifBlank { t.title },
                        albumName = albumName?.trim()?.ifBlank { null },
                        coverUrl = coverUrl?.trim()?.ifBlank { null } ?: t.coverUrl,
                        healedUrl = customSourceUrl?.trim()?.ifBlank { null } ?: t.healedUrl,
                        healedSource = if (!customSourceUrl.isNullOrBlank()) "Вручную" else t.healedSource,
                        userEdited = true,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    updated = u
                    u
                } else t
            }
            if (updated != null) persistLocked(cur.copy(tracks = nextTracks), withBackup = true)
            updated
        }
    }

    /** Deduplicates tracks inside [playlistId] (or across entire library if null), keeping best offline/available item. */
    fun mergeDuplicates(playlistId: String? = null): DedupeResult {
        val (pathsToDelete, result) = synchronized(lock) {
            val cur = _state.value
            val scopeTracks = if (playlistId == null) cur.tracks else cur.tracks.filter { it.playlistId == playlistId }
            val otherTracks = if (playlistId == null) emptyList() else cur.tracks.filterNot { it.playlistId == playlistId }

            val groups = mutableMapOf<String, MutableList<TrackItem>>()
            for (t in scopeTracks) {
                val baseKey = trackMatchKey(t)
                if (baseKey.isBlank()) continue
                val durBucket = if (t.durationSec > 0L) (t.durationSec / 3L).toString() else "u"
                val key = if (playlistId == null) "$baseKey|$durBucket" else "${t.playlistId}|$baseKey|$durBucket"
                groups.getOrPut(key) { mutableListOf() }.add(t)
            }

            val winnerById = mutableMapOf<String, TrackItem>()
            val remap = mutableMapOf<String, String>()
            var groupsMerged = 0
            for ((_, items) in groups) {
                if (items.size <= 1) {
                    val only = items.first()
                    winnerById[only.id] = only
                    continue
                }
                groupsMerged++
                val best = items.maxByOrNull { scoreTrackPriority(it) }!!
                // Carry over non-null metadata & cumulative play stats from losing duplicates
                var merged = best
                for (other in items) {
                    if (other.id == best.id) continue
                    remap[other.id] = best.id
                    merged = merged.copy(
                        albumName = merged.albumName ?: other.albumName,
                        coverUrl = merged.coverUrl ?: other.coverUrl,
                        ymTrackId = merged.ymTrackId ?: other.ymTrackId,
                        directStreamUrl = merged.directStreamUrl ?: other.directStreamUrl,
                        replayGainDb = merged.replayGainDb ?: other.replayGainDb,
                        replayGainPeak = merged.replayGainPeak ?: other.replayGainPeak,
                        playCount = maxOf(merged.playCount, other.playCount),
                        totalListenedMs = maxOf(merged.totalListenedMs, other.totalListenedMs),
                        lastPlayedAtMs = maxOf(merged.lastPlayedAtMs, other.lastPlayedAtMs)
                    )
                }
                winnerById[best.id] = merged
            }
            if (remap.isEmpty()) return@synchronized emptyList<String>() to DedupeResult(0, 0)

            val doomed = scopeTracks.filter { it.id in remap.keys }
            val kept = scopeTracks.mapNotNull { winnerById[it.id] }
            val nextQueue = cur.healQueueIds.map { remap[it] ?: it }.distinct().filter { id ->
                kept.any { it.id == id } || otherTracks.any { it.id == id }
            }
            val nextPlayback = cur.playback.let { pb ->
                val remapped = pb.currentTrackId?.let { remap[it] ?: it }
                pb.copy(currentTrackId = remapped)
            }
            val nextEvents = cur.feedbackEvents.map { ev ->
                remap[ev.trackId]?.let { ev.copy(trackId = it) } ?: ev
            }
            persistLocked(
                cur.copy(
                    tracks = otherTracks + kept,
                    healQueueIds = nextQueue,
                    playback = nextPlayback,
                    feedbackEvents = nextEvents
                ),
                withBackup = true
            )
            val keptPaths = (kept + otherTracks).mapNotNull { it.localPath }.toSet()
            doomed.mapNotNull { it.localPath }.distinct().filter { it !in keptPaths } to DedupeResult(doomed.size, groupsMerged)
        }
        pathsToDelete.forEach { p -> deleteAppOwnedAudioFile(p) }
        return result
    }

    /** Adopts scanned local audio files (flat or folder playlists), repairs un-edited tags & cleans stale scan noise. */
    fun adoptLocalScan(scan: LocalScanResult, replaceStaleLocal: Boolean = true): SyncResult {
        val (pathsToDelete, result) = synchronized(lock) {
            val cur = _state.value
            val byKeyScanned = scan.tracks.associateBy { trackMatchKey(it) }
            val byIdScanned = scan.tracks.associateBy { it.id }
            var relinked = 0
            val doomedLocalPaths = mutableListOf<String>()

            val updatedExisting = cur.tracks.mapNotNull { t ->
                val isLocalBucket = t.playlistId == "local_library" || t.playlistId.startsWith("local_dir_")
                val scannedMatch = byIdScanned[t.id]
                if (isLocalBucket && replaceStaleLocal && scannedMatch == null && !t.userEdited) {
                    t.localPath?.let { doomedLocalPaths += it }
                    return@mapNotNull null
                }
                if (scannedMatch != null) {
                    val oldPath = t.localPath
                    if (!oldPath.isNullOrBlank() && oldPath != scannedMatch.localPath && isAppOwnedAudioFile(oldPath)) {
                        doomedLocalPaths += oldPath
                    }
                    return@mapNotNull if (t.userEdited) {
                        t.copy(folderName = scannedMatch.folderName ?: t.folderName)
                    } else {
                        t.copy(
                            playlistId = if (isLocalBucket) scannedMatch.playlistId else t.playlistId,
                            artist = scannedMatch.artist,
                            title = scannedMatch.title,
                            albumName = scannedMatch.albumName ?: t.albumName,
                            folderName = scannedMatch.folderName ?: t.folderName,
                            addedAtEpochMs = if (t.addedAtEpochMs > 0L) t.addedAtEpochMs else scannedMatch.addedAtEpochMs,
                            localPath = scannedMatch.localPath ?: t.localPath,
                            localExt = scannedMatch.localExt ?: t.localExt,
                            replayGainDb = scannedMatch.replayGainDb ?: t.replayGainDb,
                            replayGainPeak = scannedMatch.replayGainPeak ?: t.replayGainPeak
                        )
                    }
                }
                if (!t.isPlayableOffline) {
                    val matched = byKeyScanned[trackMatchKey(t)]
                    if (matched != null && !matched.localPath.isNullOrBlank()) {
                        relinked++
                        return@mapNotNull t.copy(
                            localPath = matched.localPath,
                            localExt = matched.localExt,
                            status = TrackStatus.READY_OFFLINE,
                            healedSource = "Локальный файл",
                            durationSec = if (t.durationSec > 0) t.durationSec else matched.durationSec,
                            replayGainDb = matched.replayGainDb ?: t.replayGainDb,
                            replayGainPeak = matched.replayGainPeak ?: t.replayGainPeak,
                            folderName = matched.folderName ?: t.folderName,
                            lastError = null
                        )
                    }
                }
                t
            }

            val existingIds = updatedExisting.map { it.id }.toSet()
            val existingKeys = updatedExisting.map { trackMatchKey(it) }.toSet()
            val newLocalOnly = scan.tracks.filter { it.id !in existingIds && trackMatchKey(it) !in existingKeys }
            val finalTracks = updatedExisting + newLocalOnly
            val activePlaylistIds = finalTracks.map { it.playlistId }.toSet()
            val scannedPlMap = scan.playlists.associateBy { it.id }
            val basePlaylists = cur.playlists
                .filterNot { it.id in scannedPlMap || ((it.id == "local_library" || it.id.startsWith("local_dir_")) && it.id !in activePlaylistIds) }
            val syncedScanPlaylists = scan.playlists.filter { it.id in activePlaylistIds || scan.playlists.size == 1 }
                .map { it.copy(lastSyncedMs = System.currentTimeMillis()) }

            persistLocked(
                cur.copy(playlists = basePlaylists + syncedScanPlaylists, tracks = finalTracks),
                withBackup = true
            )
            val keptPaths = finalTracks.mapNotNull { it.localPath }.toSet()
            doomedLocalPaths.filter { it !in keptPaths } to SyncResult(added = newLocalOnly.size, kept = relinked)
        }
        pathsToDelete.forEach { p -> deleteAppOwnedAudioFile(p) }
        return result
    }

    fun exportBackupJson(): String {
        val cur = _state.value
        val dto = buildBackupDto(cur, cur.playlists, cur.tracks, includeSettings = true)
        return json.encodeToString(dto)
    }

    fun exportPlaylistBackupJson(playlistId: String): String {
        val cur = _state.value
        val targetPlaylists = cur.playlists.filter { it.id == playlistId }
        val targetTracks = cur.tracks.filter { it.playlistId == playlistId }
        val dto = buildBackupDto(cur, targetPlaylists, targetTracks, includeSettings = false)
        return json.encodeToString(dto)
    }

    private fun buildBackupDto(
        cur: AppDatabaseState,
        playlists: List<PlaylistEntry>,
        tracks: List<TrackItem>,
        includeSettings: Boolean
    ): TuneArkBackupDto = com.savewave.app.sync.LibraryMergeEngine.toBackupDto(cur, playlists, tracks, includeSettings)

    fun importBackupJson(rawJson: String, mergeOnly: Boolean = false): Result<SyncResult> = runCatching {
        val dto = json.decodeFromString<TuneArkBackupDto>(rawJson)
        val existingAudioFiles = audioDir.listFiles()?.filter { it.isFile }.orEmpty()
        synchronized(lock) {
            val cur = _state.value
            val merged = com.savewave.app.sync.LibraryMergeEngine.merge(
                local = cur,
                remote = dto,
                mergeOnly = mergeOnly,
                matchLocalFile = { b ->
                    findMatchingAudioFile(existingAudioFiles, b.id, b.artist, b.title)?.let { f ->
                        com.savewave.app.sync.LocalAudioFileMatch(f.absolutePath, f.extension.lowercase())
                    }
                }
            )
            val nextState = sanitizeMissingFiles(merged.nextState)
            persistLocked(nextState, withBackup = true)
            merged.syncResult
        }
    }

    private fun findMatchingAudioFile(files: List<File>, trackId: String, artist: String = "", title: String = ""): File? {
        val cleanPrefix = trackId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_").trim('_').take(48)
        val healerStem = com.savewave.app.healer.AudioHealer.safeTrackFileId(trackId)
        val key = DailyMixEngine.trackKey(artist, title)
        val favStem = if (key.isNotBlank()) "fav_${sha16(key)}" else ""
        return files.firstOrNull { f ->
            val stem = f.nameWithoutExtension
            stem == healerStem ||
                (cleanPrefix.isNotBlank() && stem == cleanPrefix) ||
                (favStem.isNotBlank() && stem == favStem)
        }
    }

    private fun sha16(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun trackMatchKey(t: TrackItem): String {
        val title = TrackMatcher.normalize(t.title)
        if (title.isBlank()) return ""
        return "${TrackMatcher.normalize(t.artist)}|$title"
    }

    private fun isLocalMediaPresentFast(path: String?): Boolean =
        !path.isNullOrBlank() && (path.startsWith("content://") || File(path).isFile)

    fun isAppOwnedAudioPath(path: String?): Boolean = !path.isNullOrBlank() && isAppOwnedAudioFile(path)

    private fun isAppOwnedAudioFile(path: String): Boolean {
        if (path.startsWith("content://")) return false
        return runCatching {
            val cp = File(path).canonicalPath
            cp.startsWith(audioDir.canonicalPath + File.separator) ||
                cp.startsWith(mixCacheDir.canonicalPath + File.separator)
        }.getOrDefault(false)
    }

    internal fun deleteAppOwnedAudioFile(path: String?) {
        if (path.isNullOrBlank() || !isAppOwnedAudioFile(path)) return
        runCatching { File(path).delete() }
    }

    private fun queryExistingMediaStoreIds(): Set<Long>? = runCatching {
        val resolver = appContext?.contentResolver ?: return null
        val cursor = resolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            null,
            null,
            null
        ) ?: return@runCatching null
        cursor.use { c ->
            val col = c.getColumnIndex(MediaStore.Audio.Media._ID)
            if (col < 0) return@runCatching null
            val ids = HashSet<Long>()
            while (c.moveToNext()) ids += c.getLong(col)
            ids
        }
    }.getOrNull()

    private fun scoreTrackPriority(t: TrackItem): Int {
        var score = 0
        if (t.isPlayableOffline && isLocalMediaPresentFast(t.localPath)) {
            score += 2000
            val ext = (t.localExt ?: t.localPath?.substringAfterLast('.', "")).orEmpty().lowercase()
            score += when (ext) {
                "flac", "alac", "wav" -> 600
                "m4a", "aac" -> 320
                "ogg", "opus", "webm" -> 280
                "mp3" -> 200
                else -> 100
            }
            val lp = t.localPath
            if (!lp.isNullOrBlank() && !lp.startsWith("content://")) {
                val mb = runCatching { File(lp).length() / (1024L * 1024L) }.getOrDefault(0L)
                score += mb.coerceIn(0L, 40L).toInt() * 4
            }
        }
        if (t.originalAvailable) score += 200
        if (!t.healedUrl.isNullOrBlank()) score += 100
        if (t.userEdited) score += 50
        if (!t.coverUrl.isNullOrBlank()) score += 10
        return score
    }

    fun updateTrackResumePosition(trackId: String, positionMs: Long, durationMs: Long) {
        if (durationMs < 600_000L) return
        var changed = false
        synchronized(lock) {
            val cur = _state.value
            val nextMap = cur.perTrackPositionsMs.toMutableMap()
            if (positionMs < 5_000L || positionMs >= (durationMs * 0.95).toLong()) {
                changed = nextMap.remove(trackId) != null
            } else {
                val prevVal = nextMap.remove(trackId)
                nextMap[trackId] = positionMs
                while (nextMap.size > 200) {
                    val firstKey = nextMap.keys.firstOrNull() ?: break
                    nextMap.remove(firstKey)
                }
                changed = prevVal != positionMs || cur.perTrackPositionsMs.size != nextMap.size
            }
            if (!changed) return
            _state.value = cur.copy(perTrackPositionsMs = nextMap)
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun recordTrackPlayStats(trackId: String, incrementPlayCount: Boolean = false, listenedDeltaMs: Long = 0L) {
        if (!incrementPlayCount && listenedDeltaMs <= 0L) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cur = _state.value
            var changed = false
            val nextTracks = cur.tracks.map { t ->
                if (t.id == trackId) {
                    changed = true
                    t.copy(
                        playCount = if (incrementPlayCount) t.playCount + 1 else t.playCount,
                        totalListenedMs = (t.totalListenedMs + listenedDeltaMs.coerceAtLeast(0L)).coerceAtLeast(0L),
                        lastPlayedAtMs = if (incrementPlayCount || t.lastPlayedAtMs == 0L) now else t.lastPlayedAtMs
                    )
                } else t
            }
            if (!changed) return
            _state.value = cur.copy(tracks = nextTracks)
            dirty = true
        }
        flushTrigger.trySend(Unit)
    }

    fun batchUpdateTrackMetadata(
        trackIds: Collection<String>,
        artist: String?,
        album: String?,
        coverUrl: String?
    ): List<TrackItem> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptyList()
        val cleanArtist = artist?.trim()?.takeIf { it.isNotBlank() }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotBlank() }
        val cleanCover = coverUrl?.trim()?.takeIf { it.startsWith("https://") }
        if (cleanArtist == null && cleanAlbum == null && cleanCover == null) return emptyList()
        return synchronized(lock) {
            val cur = _state.value
            val updated = mutableListOf<TrackItem>()
            val nextTracks = cur.tracks.map { t ->
                if (t.id in targetSet) {
                    val nt = t.copy(
                        artist = cleanArtist ?: t.artist,
                        albumName = cleanAlbum ?: t.albumName,
                        coverUrl = cleanCover ?: t.coverUrl,
                        userEdited = true
                    )
                    updated += nt
                    nt
                } else t
            }
            if (updated.isNotEmpty()) {
                persistLocked(cur.copy(tracks = nextTracks), withBackup = true)
            }
            updated
        }
    }

    fun updatePlayback(transform: (PlaybackSnapshot) -> PlaybackSnapshot) {
        synchronized(lock) {
            val cur = _state.value
            val nextPlayback = transform(cur.playback)
            if (nextPlayback == cur.playback) return
            _state.value = cur.copy(playback = nextPlayback)
            playbackDirty = true
            playbackFlushTrigger.trySend(Unit)
        }
    }

    fun auditSummary(playlistId: String? = null): PlaylistAuditSummary {
        val list = if (playlistId == null) _state.value.tracks else _state.value.tracks.filter { it.playlistId == playlistId }
        return PlaylistAuditSummary(
            total = list.size,
            availableOriginal = list.count { it.originalAvailable },
            blockedCount = list.count { !it.originalAvailable },
            readyOffline = list.count { it.isPlayableOffline },
            needsConfirmation = list.count { it.status == TrackStatus.NEEDS_CONFIRMATION },
            unresolved = list.count { it.status == TrackStatus.UNRESOLVED || it.status == TrackStatus.METADATA_UNKNOWN }
        )
    }

    companion object {
        fun sortTracks(tracks: List<TrackItem>, sort: LibrarySort, ascending: Boolean): List<TrackItem> {
            val asc = when (sort) {
                LibrarySort.RECENT -> tracks.sortedWith(
                    compareBy<TrackItem> { it.addedAtEpochMs }.thenBy { it.title.lowercase() }
                )
                LibrarySort.TITLE -> tracks.sortedWith(
                    compareBy<TrackItem> { it.title.lowercase() }.thenBy { it.artist.lowercase() }
                )
                LibrarySort.ARTIST -> tracks.sortedWith(
                    compareBy<TrackItem> { it.artist.lowercase() }.thenBy { it.title.lowercase() }
                )
                LibrarySort.ALBUM -> tracks.sortedWith(
                    compareBy<TrackItem> { it.albumName.isNullOrBlank() }
                        .thenBy { it.albumName?.lowercase().orEmpty() }
                        .thenBy { it.title.lowercase() }
                )
                LibrarySort.DURATION -> tracks.sortedWith(
                    compareBy<TrackItem> { it.durationSec }.thenBy { it.title.lowercase() }
                )
                LibrarySort.OFFLINE_FIRST -> tracks.sortedWith(
                    compareBy<TrackItem> { it.isPlayableOffline }.thenBy { it.artist.lowercase() }.thenBy { it.title.lowercase() }
                )
            }
            return if (ascending) asc else asc.reversed()
        }

        fun resolveThemeSettings(
            cur: AppDatabaseState,
            amoledTheme: Boolean?,
            themeId: AppThemeId?
        ): Pair<AppThemeId, Boolean> {
            val resolvedTheme = themeId ?: when (amoledTheme) {
                true -> AppThemeId.AMOLED
                false -> if (cur.effectiveTheme == AppThemeId.AMOLED) AppThemeId.AURORA else cur.effectiveTheme
                null -> cur.effectiveTheme
            }
            return resolvedTheme to (resolvedTheme == AppThemeId.AMOLED)
        }
    }
}
