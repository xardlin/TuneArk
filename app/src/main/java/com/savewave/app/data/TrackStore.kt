package com.savewave.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.PlaybackSnapshot
import com.savewave.app.model.PlaylistAuditSummary
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ProxyMode
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.WebDavConfig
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
import java.io.FileOutputStream

class TrackStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    private val stateFile = File(context.filesDir, "savewave_state.json")
    private val backupFile = File(context.filesDir, "savewave_state.json.bak")
    val audioDir: File = File(context.filesDir, "audio").apply { mkdirs() }

    private val lock = Any()
    @Volatile
    private var dirty = false
    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<AppDatabaseState> = _state.asStateFlow()

    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushTrigger = Channel<Unit>(Channel.CONFLATED)

    init {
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
    }

    private val secretPrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "savewave_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun loadInitial(): AppDatabaseState {
        for (candidate in listOf(stateFile, backupFile)) {
            if (!candidate.isFile) continue
            try {
                val decoded = json.decodeFromString<AppDatabaseState>(candidate.readText(Charsets.UTF_8))
                val sanitized = sanitizeMissingFiles(decoded)
                return sanitized
            } catch (_: Exception) {
            }
        }
        return AppDatabaseState()
    }

    private fun sanitizeMissingFiles(raw: AppDatabaseState): AppDatabaseState {
        val fixedTracks = raw.tracks.map { t ->
            val path = t.localPath
            if (t.status == TrackStatus.READY_OFFLINE && (path.isNullOrBlank() || !File(path).isFile)) {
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
        return raw.copy(tracks = fixedTracks).let { state ->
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
        val tmp = File(context.filesDir, "savewave_state.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(encoded.toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
        if (!tmp.renameTo(stateFile)) {
            stateFile.writeText(encoded, Charsets.UTF_8)
            tmp.delete()
        }
        if (withBackup && stateFile.isFile) {
            runCatching { stateFile.copyTo(backupFile, overwrite = true) }
        }
        dirty = false
        _state.value = next
    }

    fun flushNow(withBackup: Boolean = true) {
        synchronized(lock) {
            if (!dirty && !withBackup) return
            if (dirty) {
                persistLocked(_state.value, withBackup = withBackup)
            } else if (withBackup && stateFile.isFile) {
                runCatching { stateFile.copyTo(backupFile, overwrite = true) }
            }
        }
    }

    fun upsertPlaylistAndTracks(playlist: PlaylistEntry, incomingTracks: List<TrackItem>) {
        synchronized(lock) {
            val cur = _state.value
            val updatedPlaylists = cur.playlists.filterNot { it.id == playlist.id } + playlist
            val existingById = cur.tracks.associateBy { it.id }
            val mergedIncoming = incomingTracks.map { inc ->
                val prev = existingById[inc.id]
                if (prev != null && prev.isPlayableOffline && prev.localPath?.let { File(it).isFile } == true) {
                    prev.copy(
                        artist = inc.artist,
                        title = inc.title,
                        albumName = inc.albumName ?: prev.albumName,
                        ymTrackId = inc.ymTrackId ?: prev.ymTrackId,
                        coverUrl = inc.coverUrl ?: prev.coverUrl,
                        durationSec = if (inc.durationSec > 0) inc.durationSec else prev.durationSec,
                        originalAvailable = inc.originalAvailable
                    )
                } else {
                    inc
                }
            }
            val otherTracks = cur.tracks.filterNot { it.playlistId == playlist.id }
            persistLocked(cur.copy(playlists = updatedPlaylists, tracks = otherTracks + mergedIncoming), withBackup = true)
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

    fun consumeHealQueue(limit: Int): List<String> {
        return synchronized(lock) {
            val cur = _state.value
            if (cur.healQueueIds.isEmpty()) return@synchronized emptyList()
            val batch = cur.healQueueIds.take(limit)
            val rest = cur.healQueueIds.drop(limit)
            persistLocked(cur.copy(healQueueIds = rest), withBackup = false)
            batch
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
            persistLocked(cur.copy(playlists = nextPlaylists, tracks = nextTracks, healQueueIds = nextQueue), withBackup = true)
            doomedTracks.mapNotNull { it.localPath } to doomedIds
        }
        pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
        if (playlistId == null) {
            runCatching {
                audioDir.listFiles()?.forEach { f -> if (f.isFile) f.delete() }
            }
        }
        return removedIds
    }

    fun removeTracksByIds(trackIds: Collection<String>): Set<String> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptySet()
        val (pathsToDelete, removedIds) = synchronized(lock) {
            val cur = _state.value
            val doomedTracks = cur.tracks.filter { it.id in targetSet }
            if (doomedTracks.isEmpty()) return@synchronized emptyList<String>() to emptySet()
            val doomedIds = doomedTracks.map { it.id }.toSet()
            val nextTracks = cur.tracks.filterNot { it.id in doomedIds }
            val nextQueue = cur.healQueueIds.filterNot { it in doomedIds }
            persistLocked(cur.copy(tracks = nextTracks, healQueueIds = nextQueue), withBackup = true)
            doomedTracks.mapNotNull { it.localPath } to doomedIds
        }
        pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
        return removedIds
    }

    /**
     * Deletes ONLY the downloaded local audio files for [trackIds], keeping the tracks
     * in their playlists and restoring their pre-download status so "Not downloaded" increments.
     */
    fun resetDownloadedFiles(trackIds: Collection<String>): Set<String> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptySet()
        val (pathsToDelete, resetIds) = synchronized(lock) {
            val cur = _state.value
            val targets = cur.tracks.filter { it.id in targetSet && (!it.localPath.isNullOrBlank() || it.status == TrackStatus.READY_OFFLINE) }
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
            targets.mapNotNull { it.localPath } to resetSet
        }
        pathsToDelete.forEach { path -> runCatching { File(path).delete() } }
        return resetIds
    }

    fun reconcileMissingLocalFiles(): Int {
        return synchronized(lock) {
            val cur = _state.value
            var changed = 0
            val fixed = cur.tracks.map { t ->
                val path = t.localPath
                if (t.status == TrackStatus.READY_OFFLINE && (path.isNullOrBlank() || !File(path).isFile)) {
                    changed++
                    t.copy(
                        localPath = null,
                        localExt = null,
                        status = if (t.originalAvailable) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
                    )
                } else {
                    t
                }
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
            val merged = if (prev != null && prev.isPlayableOffline && prev.localPath?.let { File(it).isFile } == true) {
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
        amoledTheme: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(
                cur.copy(
                    qualityMode = qualityMode ?: cur.qualityMode,
                    exportTemplate = exportTemplate ?: cur.exportTemplate,
                    amoledTheme = amoledTheme ?: cur.amoledTheme
                )
            )
        }
    }

    fun updatePlayback(transform: (PlaybackSnapshot) -> PlaybackSnapshot) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(cur.copy(playback = transform(cur.playback)))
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
}
