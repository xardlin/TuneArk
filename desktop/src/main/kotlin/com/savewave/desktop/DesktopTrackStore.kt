package com.savewave.desktop

import com.savewave.app.data.AtomicFiles
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CloudAccountConfig
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.SyncResult
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.TuneArkBackupDto
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.sync.LanSyncManifestMeta
import com.savewave.app.sync.LibraryMergeEngine
import com.savewave.app.sync.LocalAudioFileMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagTextField
import org.jaudiotagger.tag.id3.AbstractID3v2Frame
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Pure-JVM desktop store sharing [AppDatabaseState] and [TuneArkBackupDto] schema with Android.
 */
class DesktopTrackStore(
    val dataDir: File = defaultDataDir()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    val stateFile = File(dataDir, "savewave_state.json")
    val secretsFile = File(dataDir, "savewave_secrets.json")
    val localSettingsFile = File(dataDir, "desktop_settings.json")
    val defaultAudioDir = File(dataDir, "audio").apply { mkdirs() }
    private val lock = Any()

    @kotlinx.serialization.Serializable
    data class DesktopLocalSettings(
        val customAudioDir: String? = null,
        val managedAudioDirs: List<String> = emptyList()
    )

    data class AudioDirChangeResult(
        val newDir: File,
        val movedCount: Int,
        val failedCount: Int
    )

    @kotlinx.serialization.Serializable
    data class DesktopSecrets(
        val cloudAuthToken: String = "",
        val cloudVaultKeyB64: String = "",
        val cloudRecoveryKey: String = "",
        val webDavPassword: String = "",
        val ymOAuthToken: String = "",
        val vkCookieHeader: String = "",
        val lastUpdateCheckMs: Long = 0L,
        val cachedUpdateVersion: String = "",
        val cachedUpdateUrl: String = "",
        val cachedUpdateAssetUrl: String = "",
        val stationSpkiPins: Map<String, String> = emptyMap()
    )

    private var localSettings: DesktopLocalSettings = loadLocalSettings()
    private val _audioDirFlow = MutableStateFlow(resolveInitialAudioDir(localSettings))
    val audioDirState: StateFlow<File> = _audioDirFlow.asStateFlow()
    val audioDir: File
        get() = _audioDirFlow.value
    val isCustomAudioDir: Boolean
        get() = !localSettings.customAudioDir.isNullOrBlank()

    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<AppDatabaseState> = _state.asStateFlow()

    init {
        // Silence noisy jaudiotagger JUL info logs on desktop
        runCatching { Logger.getLogger("org.jaudiotagger").level = Level.OFF }
        dataDir.mkdirs()
        if (!isCustomAudioDir) {
            defaultAudioDir.mkdirs()
        }
    }

    private fun loadLocalSettings(): DesktopLocalSettings {
        if (!localSettingsFile.isFile) return DesktopLocalSettings()
        return runCatching {
            json.decodeFromString<DesktopLocalSettings>(localSettingsFile.readText(Charsets.UTF_8))
        }.getOrDefault(DesktopLocalSettings())
    }

    private fun persistLocalSettingsLocked(next: DesktopLocalSettings) {
        dataDir.mkdirs()
        localSettings = next
        AtomicFiles.writeTextAtomic(localSettingsFile, json.encodeToString(next))
        _audioDirFlow.value = resolveInitialAudioDir(next)
    }

    private fun resolveInitialAudioDir(cfg: DesktopLocalSettings): File {
        val custom = cfg.customAudioDir?.trim()?.takeIf { it.isNotBlank() }
        return if (custom != null) File(custom) else defaultAudioDir
    }

    fun isAudioDirAccessible(): Boolean {
        val dir = audioDir
        return dir.isDirectory && dir.canRead() && dir.canWrite()
    }

    fun validateWritableAudioDir(targetDir: File): Result<File> = runCatching {
        if (targetDir.exists() && !targetDir.isDirectory) {
            error("Выбранный путь является файлом, а не папкой")
        }
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            error("Не удалось создать папку: ${targetDir.absolutePath}")
        }
        val canonical = targetDir.canonicalFile
        val probe = File(canonical, ".tuneark_write_probe_${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            probe.writeText("ok", Charsets.UTF_8)
            require(probe.isFile && probe.length() >= 2L) { "Нет прав на запись в выбранную папку" }
        } finally {
            runCatching { if (probe.exists()) probe.delete() }
        }
        canonical
    }

    fun countMigrableTracks(targetDir: File): Int {
        val targetCanon = runCatching { targetDir.canonicalPath }.getOrNull() ?: return 0
        val prefix = targetCanon + File.separator
        return _state.value.tracks.count { t ->
            val lp = t.localPath ?: return@count false
            if (!isAppOwnedAudioPath(lp)) return@count false
            val f = File(lp)
            if (!f.isFile) return@count false
            val canon = runCatching { f.canonicalPath }.getOrNull() ?: return@count false
            !canon.startsWith(prefix)
        }
    }

    suspend fun resetAudioDirToDefault(migrateExisting: Boolean): Result<AudioDirChangeResult> =
        changeAudioDirInternal(defaultAudioDir, migrateExisting = migrateExisting, storeAsCustom = false)

    suspend fun changeAudioDir(targetDir: File, migrateExisting: Boolean): Result<AudioDirChangeResult> =
        changeAudioDirInternal(targetDir, migrateExisting = migrateExisting, storeAsCustom = true)

    private suspend fun changeAudioDirInternal(
        targetDir: File,
        migrateExisting: Boolean,
        storeAsCustom: Boolean
    ): Result<AudioDirChangeResult> = withContext(Dispatchers.IO) {
        runCatching {
            val destCanon = validateWritableAudioDir(targetDir).getOrThrow()
            val curCanon = runCatching { audioDir.canonicalFile }.getOrElse { audioDir.absoluteFile }
            val sameDir = runCatching { Files.isSameFile(destCanon.toPath(), curCanon.toPath()) }
                .getOrElse { destCanon.path.equals(curCanon.path, ignoreCase = isCaseInsensitiveOs()) }
            if (sameDir && storeAsCustom == isCustomAudioDir) {
                return@runCatching AudioDirChangeResult(destCanon, movedCount = 0, failedCount = 0)
            }
            if (migrateExisting && (isSubdirectoryOf(destCanon, curCanon) || isSubdirectoryOf(curCanon, destCanon))) {
                error("Нельзя переносить файлы во вложенную или родительскую папку текущей директории")
            }

            if (!migrateExisting) {
                synchronized(lock) {
                    val mergedManaged = (localSettings.managedAudioDirs + listOf(defaultAudioDir.canonicalPath, curCanon.canonicalPath, destCanon.canonicalPath))
                        .distinct()
                    persistLocalSettingsLocked(
                        localSettings.copy(
                            customAudioDir = if (storeAsCustom) destCanon.canonicalPath else null,
                            managedAudioDirs = mergedManaged
                        )
                    )
                }
                DiagnosticsLog.record("STORAGE", "Audio dir changed (new tracks only)")
                return@runCatching AudioDirChangeResult(destCanon, movedCount = 0, failedCount = 0)
            }

            // Migrate existing app-owned files safely: copy to .part -> verify size & SHA-256 -> rename -> commit DB -> delete source
            val snapshotTracks = synchronized(lock) { _state.value.tracks }
            val candidates = snapshotTracks.filter { t ->
                val lp = t.localPath ?: return@filter false
                isAppOwnedAudioPath(lp) && File(lp).isFile
            }

            val pathMapping = LinkedHashMap<String, String>() // oldCanonical -> newCanonical
            val sourcesToDelete = ArrayList<File>()
            var moved = 0
            var failed = 0
            val uniqueSources = candidates.mapNotNull { t ->
                val lp = t.localPath ?: return@mapNotNull null
                runCatching { File(lp).canonicalFile }.getOrNull()
            }.distinctBy { it.path }

            for (src in uniqueSources) {
                val alreadyInDest = isSubdirectoryOf(src, destCanon)
                if (alreadyInDest) continue
                val copyRes = copyAndVerifyFileAtomic(src, destCanon)
                val finalDest = copyRes.getOrNull()
                if (finalDest != null) {
                    pathMapping[src.path] = finalDest.canonicalPath
                    if (!runCatching { Files.isSameFile(src.toPath(), finalDest.toPath()) }.getOrDefault(false)) {
                        sourcesToDelete += src
                    }
                    moved++
                } else {
                    failed++
                    DiagnosticsLog.record("STORAGE", "Failed migrating ${src.name}: ${copyRes.exceptionOrNull()?.message}")
                }
            }

            synchronized(lock) {
                val cur = _state.value
                val nextTracks = cur.tracks.map { t ->
                    val lp = t.localPath ?: return@map t
                    val oldCanon = runCatching { File(lp).canonicalPath }.getOrNull() ?: return@map t
                    val mapped = pathMapping[oldCanon] ?: return@map t
                    t.copy(localPath = mapped, updatedAtMs = System.currentTimeMillis())
                }
                val mergedManaged = (localSettings.managedAudioDirs + listOf(defaultAudioDir.canonicalPath, curCanon.canonicalPath, destCanon.canonicalPath))
                    .distinct()
                persistLocked(cur.copy(tracks = nextTracks))
                persistLocalSettingsLocked(
                    localSettings.copy(
                        customAudioDir = if (storeAsCustom) destCanon.canonicalPath else null,
                        managedAudioDirs = mergedManaged
                    )
                )
            }

            // Delete originals ONLY AFTER durable state commit
            for (src in sourcesToDelete) {
                runCatching { src.delete() }
            }
            DiagnosticsLog.record("STORAGE", "Audio dir migrated: moved=$moved failed=$failed")
            AudioDirChangeResult(destCanon, movedCount = moved, failedCount = failed)
        }
    }

    private fun copyAndVerifyFileAtomic(src: File, destDir: File): Result<File> = runCatching {
        val expectedLen = src.length()
        val expectedHash = sha256File(src)
        val initialTarget = File(destDir, src.name)
        if (initialTarget.isFile && initialTarget.length() == expectedLen && sha256File(initialTarget) == expectedHash) {
            return@runCatching initialTarget
        }
        val part = File(destDir, ".mig_${UUID.randomUUID().toString().take(8)}_${src.name}.part")
        try {
            FileInputStream(src).use { inp ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        if (r > 0) out.write(buf, 0, r)
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            require(part.length() == expectedLen) { "Размер копии не совпал (${part.length()} != $expectedLen)" }
            require(sha256File(part) == expectedHash) { "Контрольная сумма SHA-256 не совпала" }
            val stem = src.nameWithoutExtension
            val ext = src.extension
            var attempt = 0
            while (attempt < 50) {
                val dest = if (attempt == 0) File(destDir, src.name)
                else File(destDir, if (ext.isNotBlank()) "${stem}_${attempt + 1}.$ext" else "${stem}_${attempt + 1}")
                if (dest.exists()) {
                    attempt++
                    continue
                }
                try {
                    // Kernel-atomic hard link fails with FileAlreadyExistsException on POSIX & NTFS without ever clobbering dest
                    Files.createLink(dest.toPath(), part.toPath())
                    runCatching { Files.deleteIfExists(part.toPath()) }
                    return@runCatching dest
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    attempt++
                } catch (_: UnsupportedOperationException) {
                    try {
                        Files.move(part.toPath(), dest.toPath())
                        return@runCatching dest
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                        attempt++
                    }
                } catch (_: java.io.IOException) {
                    // Fallback for filesystems without hard links (e.g. exFAT/FAT32): move WITHOUT ATOMIC_MOVE / REPLACE_EXISTING
                    try {
                        Files.move(part.toPath(), dest.toPath())
                        return@runCatching dest
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                        attempt++
                    }
                }
            }
            error("Не удалось подобрать свободное имя файла для ${src.name}")
        } finally {
            if (part.exists()) runCatching { part.delete() }
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { inp ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = inp.read(buf)
                if (r < 0) break
                if (r > 0) md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isSubdirectoryOf(child: File, parent: File): Boolean {
        val c = child.canonicalPath
        val p = parent.canonicalPath.trimEnd(File.separatorChar) + File.separator
        return if (isCaseInsensitiveOs()) c.startsWith(p, ignoreCase = true) else c.startsWith(p)
    }

    private fun isCaseInsensitiveOs(): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        return os.contains("win") || os.contains("mac")
    }

    private fun loadInitial(): AppDatabaseState {
        if (!stateFile.isFile) return AppDatabaseState()
        return runCatching {
            json.decodeFromString<AppDatabaseState>(stateFile.readText(Charsets.UTF_8))
        }.getOrDefault(AppDatabaseState())
    }

    private fun persistLocked(next: AppDatabaseState) {
        dataDir.mkdirs()
        _state.value = next
        AtomicFiles.writeTextAtomic(stateFile, json.encodeToString(next))
    }

    suspend fun scanLocalFolder(folder: File): Int = withContext(Dispatchers.IO) {
        if (!folder.isDirectory) return@withContext 0
        val found = ArrayList<TrackItem>()
        folder.walkTopDown()
            .onFail { _, _ -> }
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_EXTS }
            .forEach { file ->
                val tr = readAudioTrack(file)
                if (tr != null) found += tr
            }
        if (found.isEmpty()) return@withContext 0

        synchronized(lock) {
            val cur = _state.value
            val playlists = if (cur.playlists.any { it.id == DESKTOP_LOCAL_PLAYLIST_ID }) {
                cur.playlists
            } else {
                cur.playlists + PlaylistEntry(
                    id = DESKTOP_LOCAL_PLAYLIST_ID,
                    name = "Локальная папка",
                    sourcePlatform = SourcePlatform.LOCAL_FILE
                )
            }
            val existingById = cur.tracks.associateBy { it.id }
            val mergedMap = LinkedHashMap<String, TrackItem>(cur.tracks.size + found.size)
            cur.tracks.forEach { mergedMap[it.id] = it }
            var added = 0
            for (tr in found) {
                val prev = existingById[tr.id]
                if (prev == null) {
                    mergedMap[tr.id] = tr
                    added++
                } else {
                    mergedMap[tr.id] = prev.copy(
                        localPath = tr.localPath,
                        localExt = tr.localExt,
                        status = TrackStatus.READY_OFFLINE,
                        replayGainDb = tr.replayGainDb ?: prev.replayGainDb,
                        replayGainPeak = tr.replayGainPeak ?: prev.replayGainPeak
                    )
                }
            }
            persistLocked(cur.copy(playlists = playlists, tracks = mergedMap.values.toList()))
            added
        }
    }

    suspend fun importLocalAudioFiles(files: List<File>, targetPlaylistId: String? = null): Int = withContext(Dispatchers.IO) {
        val valid = files.filter { it.isFile && it.extension.lowercase() in SUPPORTED_EXTS }
        if (valid.isEmpty()) return@withContext 0
        val destPlId = targetPlaylistId?.takeIf { it.isNotBlank() } ?: DESKTOP_LOCAL_PLAYLIST_ID
        val found = valid.mapNotNull { file ->
            readAudioTrack(file)?.copy(playlistId = destPlId)
        }
        if (found.isEmpty()) return@withContext 0

        synchronized(lock) {
            val cur = _state.value
            val playlists = if (cur.playlists.any { it.id == destPlId }) {
                cur.playlists
            } else {
                cur.playlists + PlaylistEntry(
                    id = destPlId,
                    name = "Локальная папка",
                    sourcePlatform = SourcePlatform.LOCAL_FILE
                )
            }
            val existingById = cur.tracks.associateBy { it.id }
            val mergedMap = LinkedHashMap<String, TrackItem>(cur.tracks.size + found.size)
            cur.tracks.forEach { mergedMap[it.id] = it }
            var added = 0
            for (tr in found) {
                val prev = existingById[tr.id]
                if (prev == null) {
                    mergedMap[tr.id] = tr
                    added++
                } else {
                    mergedMap[tr.id] = prev.copy(
                        localPath = tr.localPath,
                        localExt = tr.localExt,
                        status = TrackStatus.READY_OFFLINE,
                        replayGainDb = tr.replayGainDb ?: prev.replayGainDb,
                        replayGainPeak = tr.replayGainPeak ?: prev.replayGainPeak
                    )
                }
            }
            persistLocked(cur.copy(playlists = playlists, tracks = mergedMap.values.toList()))
            added
        }
    }

    fun markTrackHealing(trackId: String) {
        updateTrack(trackId) { it.copy(status = TrackStatus.HEALING, lastError = null) }
    }

    fun markTrackHealed(trackId: String, file: File, ext: String, sourceLabel: String) {
        val (rgDb, rgPeak) = readReplayGain(file)
        val now = System.currentTimeMillis()
        updateTrack(trackId) { t ->
            t.copy(
                status = TrackStatus.READY_OFFLINE,
                localPath = file.absolutePath,
                localExt = ext.lowercase(),
                healedSource = sourceLabel,
                replayGainDb = rgDb ?: t.replayGainDb,
                replayGainPeak = rgPeak ?: t.replayGainPeak,
                lastError = null,
                updatedAtMs = now
            )
        }
    }

    fun markTrackHealError(trackId: String, errorMsg: String) {
        updateTrack(trackId) { t ->
            t.copy(
                status = TrackStatus.UNRESOLVED,
                lastError = errorMsg.take(180),
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun updateTrack(trackId: String, transform: (TrackItem) -> TrackItem) {
        synchronized(lock) {
            val cur = _state.value
            val next = cur.tracks.map { if (it.id == trackId) transform(it) else it }
            persistLocked(cur.copy(tracks = next))
        }
    }

    fun createPlaylist(name: String): PlaylistEntry? {
        val clean = name.trim().take(80)
        if (clean.isBlank()) return null
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            val entry = PlaylistEntry(
                id = "usr_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}",
                name = clean,
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                createdAtMs = now,
                lastSyncedMs = now,
                updatedAtMs = now
            )
            persistLocked(cur.copy(playlists = cur.playlists + entry))
            entry
        }
    }

    fun renamePlaylist(playlistId: String, newName: String): Boolean {
        val clean = newName.trim().take(80)
        if (clean.isBlank()) return false
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            if (cur.playlists.none { it.id == playlistId }) return@synchronized false
            val next = cur.playlists.map {
                if (it.id == playlistId) it.copy(name = clean, updatedAtMs = now, lastSyncedMs = now) else it
            }
            persistLocked(cur.copy(playlists = next))
            true
        }
    }

    fun deletePlaylist(playlistId: String): Int {
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            if (cur.playlists.none { it.id == playlistId }) return@synchronized 0
            val doomedTrackIds = cur.tracks.filter { it.playlistId == playlistId }.map { it.id }
            val nextPlaylists = cur.playlists.filterNot { it.id == playlistId }
            val nextTracks = cur.tracks.filterNot { it.playlistId == playlistId }
            val nextDelPl = LibraryMergeEngine.mergeMapsMax(cur.deletedPlaylistIds, mapOf(playlistId to now), now)
            val nextDelTr = LibraryMergeEngine.mergeMapsMax(cur.deletedTrackIds, doomedTrackIds.associateWith { now }, now)
            persistLocked(
                cur.copy(
                    playlists = nextPlaylists,
                    tracks = nextTracks,
                    deletedPlaylistIds = nextDelPl,
                    deletedTrackIds = nextDelTr
                )
            )
            doomedTrackIds.size
        }
    }

    fun isAppOwnedAudioPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val target = File(path).canonicalPath
            val roots = LinkedHashSet<String>()
            runCatching { roots += defaultAudioDir.canonicalPath }
            runCatching { roots += audioDir.canonicalPath }
            localSettings.managedAudioDirs.forEach { raw ->
                runCatching { roots += File(raw).canonicalPath }
            }
            val ci = isCaseInsensitiveOs()
            roots.any { root ->
                val prefix = root.trimEnd(File.separatorChar) + File.separator
                if (ci) target.startsWith(prefix, ignoreCase = true) else target.startsWith(prefix)
            }
        }.getOrDefault(false)
    }

    private fun deleteAppOwnedAudioFile(path: String?) {
        if (isAppOwnedAudioPath(path)) {
            runCatching { File(path!!).delete() }
        }
    }

    fun removeTracksByIds(
        trackIds: Collection<String>,
        deleteLocalFiles: Boolean = true,
        pruneEmptyPlaylists: Boolean = false
    ): Set<String> {
        val targetSet = trackIds.toSet()
        if (targetSet.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        val (pathsToDelete, removedIds) = synchronized(lock) {
            val cur = _state.value
            val doomedTracks = cur.tracks.filter { it.id in targetSet }
            if (doomedTracks.isEmpty()) return@synchronized emptyList<String>() to emptySet()
            val doomedIds = doomedTracks.map { it.id }.toSet()
            val nextTracks = cur.tracks.filterNot { it.id in doomedIds }
            val nextDelTr = LibraryMergeEngine.mergeMapsMax(cur.deletedTrackIds, doomedIds.associateWith { now }, now)
            val (nextPlaylists, nextDelPl) = if (pruneEmptyPlaylists) {
                val affectedPl = doomedTracks.map { it.playlistId }.toSet()
                val survivingPl = nextTracks.mapTo(HashSet()) { it.playlistId }
                val emptyPl = affectedPl.filterNot { it in survivingPl }.toSet()
                if (emptyPl.isNotEmpty()) {
                    cur.playlists.filterNot { it.id in emptyPl } to
                        LibraryMergeEngine.mergeMapsMax(cur.deletedPlaylistIds, emptyPl.associateWith { now }, now)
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
                    deletedTrackIds = nextDelTr,
                    deletedPlaylistIds = nextDelPl
                )
            )
            val survivingPaths = nextTracks.mapNotNull { it.localPath }.toSet()
            doomedTracks.mapNotNull { it.localPath }.filter { it !in survivingPaths } to doomedIds
        }
        if (deleteLocalFiles) {
            pathsToDelete.forEach { deleteAppOwnedAudioFile(it) }
        }
        return removedIds
    }

    fun resetDownloadedFiles(trackIds: Collection<String>, onlyAppOwned: Boolean = true): Set<String> {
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
                } else t
            }
            persistLocked(cur.copy(tracks = nextTracks))
            val survivingPaths = nextTracks.mapNotNull { it.localPath }.toSet()
            targets.mapNotNull { it.localPath }.filter { it !in survivingPaths } to resetSet
        }
        pathsToDelete.forEach { deleteAppOwnedAudioFile(it) }
        return resetIds
    }

    fun removeTrack(trackId: String): Boolean {
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            if (cur.tracks.none { it.id == trackId }) return@synchronized false
            val nextTracks = cur.tracks.filterNot { it.id == trackId }
            val nextDelTr = LibraryMergeEngine.mergeMapsMax(cur.deletedTrackIds, mapOf(trackId to now), now)
            persistLocked(cur.copy(tracks = nextTracks, deletedTrackIds = nextDelTr))
            true
        }
    }

    fun addTrackToPlaylist(trackId: String, targetPlaylistId: String, copy: Boolean = true): Boolean {
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            if (cur.playlists.none { it.id == targetPlaylistId }) return@synchronized false
            val src = cur.tracks.firstOrNull { it.id == trackId } ?: return@synchronized false
            if (!copy && src.playlistId == targetPlaylistId) return@synchronized false
            val nextTracks = if (copy) {
                val clone = src.copy(
                    id = "${src.id}_dcp_${java.util.UUID.randomUUID().toString().take(8)}",
                    playlistId = targetPlaylistId,
                    addedAtEpochMs = now,
                    updatedAtMs = now
                )
                cur.tracks + clone
            } else {
                cur.tracks.map { if (it.id == trackId) it.copy(playlistId = targetPlaylistId, updatedAtMs = now) else it }
            }
            val nextPlaylists = cur.playlists.map {
                if (it.id == targetPlaylistId) it.copy(updatedAtMs = now, lastSyncedMs = now) else it
            }
            persistLocked(cur.copy(playlists = nextPlaylists, tracks = nextTracks))
            true
        }
    }

    fun toggleLike(track: TrackItem) {
        val key = DailyMixEngine.trackKey(track.artist, track.title)
        if (key.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cur = _state.value
            val next = if (key in cur.likedTrackKeys) {
                cur.copy(
                    likedTrackKeys = cur.likedTrackKeys - key,
                    unlikedTrackKeys = LibraryMergeEngine.mergeMapsMax(cur.unlikedTrackKeys, mapOf(key to now), now)
                )
            } else {
                cur.copy(
                    likedTrackKeys = cur.likedTrackKeys + key,
                    likedTrackTimestamps = cur.likedTrackTimestamps + (key to now),
                    unlikedTrackKeys = cur.unlikedTrackKeys - key
                )
            }
            persistLocked(next)
        }
    }

    fun updateCloudAccountConfig(config: CloudAccountConfig) {
        synchronized(lock) {
            persistLocked(_state.value.copy(cloudAccount = config))
        }
    }

    fun applyCloudSyncedState(merged: AppDatabaseState, cloudAccount: CloudAccountConfig) {
        synchronized(lock) {
            persistLocked(merged.copy(cloudAccount = cloudAccount))
        }
    }

    fun loadSecrets(): DesktopSecrets {
        if (!secretsFile.isFile) return DesktopSecrets()
        return runCatching { json.decodeFromString<DesktopSecrets>(secretsFile.readText(Charsets.UTF_8)) }
            .getOrDefault(DesktopSecrets())
    }

    fun saveSecrets(transform: (DesktopSecrets) -> DesktopSecrets) {
        synchronized(lock) {
            val next = transform(loadSecrets())
            AtomicFiles.writeTextAtomic(secretsFile, json.encodeToString(next))
            runCatching {
                secretsFile.setReadable(false, false)
                secretsFile.setReadable(true, true)
                secretsFile.setWritable(false, false)
                secretsFile.setWritable(true, true)
            }
        }
    }

    fun updateDspSettings(
        replayGainEnabled: Boolean? = null,
        skipSilence: Boolean? = null,
        crossfadeSec: Int? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(
                cur.copy(
                    replayGainEnabled = replayGainEnabled ?: cur.replayGainEnabled,
                    skipSilence = skipSilence ?: cur.skipSilence,
                    crossfadeSec = (crossfadeSec ?: cur.crossfadeSec).coerceIn(0, 8)
                )
            )
        }
    }

    fun updateThemeSettings(
        themeId: AppThemeId? = null,
        fogSpeed: Float? = null,
        fogIntensity: Float? = null,
        dynamicCoverFog: Boolean? = null
    ) {
        synchronized(lock) {
            val cur = _state.value
            val nextTheme = themeId ?: cur.effectiveTheme
            val nextSpeed = fogSpeed?.let { if (it.isFinite()) it.coerceIn(0f, 1.5f) else cur.effectiveFogSpeed } ?: cur.effectiveFogSpeed
            val nextInt = fogIntensity?.let { if (it.isFinite()) it.coerceIn(0f, 1.4f) else cur.effectiveFogIntensity } ?: cur.effectiveFogIntensity
            persistLocked(
                cur.copy(
                    themeId = nextTheme,
                    amoledTheme = nextTheme == AppThemeId.AMOLED,
                    fogSpeed = nextSpeed,
                    fogIntensity = nextInt,
                    dynamicCoverFog = dynamicCoverFog ?: cur.dynamicCoverFog
                )
            )
        }
    }

    fun upsertSearchTrack(item: com.savewave.app.healer.CrossSearchResult): TrackItem {
        val plId = "search_tuneark"
        val tid = com.savewave.app.importer.PlaylistParsers.stableTrackId(plId, item.artist, item.title, item.url.hashCode())
        val now = System.currentTimeMillis()
        return synchronized(lock) {
            val cur = _state.value
            val existing = cur.tracks.firstOrNull { it.id == tid }
            if (existing != null) return@synchronized existing
            val nextPlaylists = if (cur.playlists.any { it.id == plId }) cur.playlists
            else cur.playlists + PlaylistEntry(
                id = plId,
                name = "Поиск TuneArk",
                sourcePlatform = SourcePlatform.MANUAL,
                createdAtMs = now,
                lastSyncedMs = now,
                updatedAtMs = now
            )
            val srcPlatform = when (item.source) {
                "Яндекс" -> SourcePlatform.YANDEX_MUSIC
                "ВК" -> SourcePlatform.VK
                "SoundCloud" -> SourcePlatform.SOUNDCLOUD
                "Deezer" -> SourcePlatform.DEEZER
                else -> SourcePlatform.YOUTUBE
            }
            val created = TrackItem(
                id = tid,
                playlistId = plId,
                artist = item.artist,
                title = item.title,
                albumName = item.albumName,
                ymTrackId = item.ymTrackId,
                durationSec = item.durationSec,
                sourcePlatform = srcPlatform,
                originalAvailable = true,
                directStreamUrl = item.directStreamUrl,
                coverUrl = item.coverUrl,
                status = TrackStatus.BLOCKED_NEEDS_HEAL,
                healedSource = item.source,
                healedUrl = item.url.takeIf { it.startsWith("https://") },
                addedAtEpochMs = now,
                updatedAtMs = now
            )
            persistLocked(
                cur.copy(
                    playlists = nextPlaylists,
                    tracks = cur.tracks + created,
                    deletedTrackIds = cur.deletedTrackIds - tid
                )
            )
            created
        }
    }

    fun upsertImportedPlaylist(playlist: PlaylistEntry, incomingTracks: List<TrackItem>): SyncResult {
        val now = System.currentTimeMillis()
        val deduped = incomingTracks.distinctBy { it.id }.map { it.copy(addedAtEpochMs = if (it.addedAtEpochMs > 0L) it.addedAtEpochMs else now, updatedAtMs = now) }
        return synchronized(lock) {
            val cur = _state.value
            val cleanPl = playlist.copy(updatedAtMs = now, lastSyncedMs = now)
            val plIds = deduped.map { it.id }.toSet()
            val nextPlaylists = cur.playlists.filterNot { it.id == cleanPl.id } + cleanPl
            val existingKeys = cur.tracks.filter { it.playlistId == cleanPl.id }.map { "${it.artist.lowercase()}|${it.title.lowercase()}" }.toSet()
            val addedTracks = deduped.filter { "${it.artist.lowercase()}|${it.title.lowercase()}" !in existingKeys }
            persistLocked(
                cur.copy(
                    playlists = nextPlaylists,
                    tracks = cur.tracks + addedTracks,
                    deletedPlaylistIds = cur.deletedPlaylistIds - cleanPl.id,
                    deletedTrackIds = cur.deletedTrackIds - plIds
                )
            )
            SyncResult(added = addedTracks.size, kept = deduped.size - addedTracks.size)
        }
    }

    fun exportBackupJson(): String = json.encodeToString(LibraryMergeEngine.toBackupDto(_state.value))

    fun importBackupJson(rawJson: String, mergeOnly: Boolean = true): Result<SyncResult> = runCatching {
        val dto = json.decodeFromString<TuneArkBackupDto>(rawJson)
        val existingFiles = audioDir.listFiles()?.filter { it.isFile }.orEmpty()
        synchronized(lock) {
            val cur = _state.value
            val merged = LibraryMergeEngine.merge(
                local = cur,
                remote = dto,
                mergeOnly = mergeOnly,
                matchLocalFile = { b ->
                    existingFiles.firstOrNull { it.nameWithoutExtension.contains(b.id) }?.let { f ->
                        LocalAudioFileMatch(f.absolutePath, f.extension.lowercase())
                    }
                }
            )
            persistLocked(merged.nextState)
            merged.syncResult
        }
    }

    fun buildLanManifest(): LanSyncManifestMeta {
        val tracks = _state.value.tracks
        val ids = ArrayList<String>()
        val exts = LinkedHashMap<String, String>()
        val sizes = LinkedHashMap<String, Long>()
        for (t in tracks) {
            val f = resolveLocalFile(t.id) ?: continue
            ids += t.id
            exts[t.id] = f.extension.lowercase()
            sizes[t.id] = f.length()
        }
        return LanSyncManifestMeta(
            backupJson = exportBackupJson(),
            availableTrackIds = ids,
            trackExts = exts,
            trackSizes = sizes
        )
    }

    fun resolveLocalFile(trackId: String): File? {
        val t = _state.value.tracks.firstOrNull { it.id == trackId } ?: return null
        val lp = t.localPath?.takeIf { it.isNotBlank() } ?: return null
        val f = File(lp)
        return f.takeIf { it.isFile }
    }

    fun linkSyncedFiles(downloaded: Map<String, File>) {
        if (downloaded.isEmpty()) return
        synchronized(lock) {
            val cur = _state.value
            val updated = cur.tracks.map { t ->
                val f = downloaded[t.id] ?: return@map t
                val (rgDb, rgPeak) = readReplayGain(f)
                t.copy(
                    status = TrackStatus.READY_OFFLINE,
                    localPath = f.absolutePath,
                    localExt = f.extension.lowercase(),
                    healedSource = t.healedSource ?: "LAN Sync",
                    replayGainDb = rgDb ?: t.replayGainDb,
                    replayGainPeak = rgPeak ?: t.replayGainPeak,
                    lastError = null
                )
            }
            persistLocked(cur.copy(tracks = updated))
        }
    }

    private fun readAudioTrack(file: File): TrackItem? = runCatching {
        val canonical = file.canonicalFile
        val af = AudioFileIO.read(canonical)
        val tag = af.tag
        val rawArtist = runCatching { tag?.getFirst(FieldKey.ARTIST) }.getOrNull()?.trim().orEmpty()
        val rawTitle = runCatching { tag?.getFirst(FieldKey.TITLE) }.getOrNull()?.trim().orEmpty()
        val album = runCatching { tag?.getFirst(FieldKey.ALBUM) }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val durSec = (af.audioHeader?.trackLength ?: 0).toLong().coerceAtLeast(0L)
        val title = rawTitle.ifBlank { canonical.nameWithoutExtension }
        val artist = rawArtist.ifBlank { "Локальный исполнитель" }
        val (rgDb, rgPeak) = readReplayGain(canonical)
        TrackItem(
            id = "dsk_" + sha12(canonical.absolutePath),
            playlistId = DESKTOP_LOCAL_PLAYLIST_ID,
            artist = artist,
            title = title,
            albumName = album,
            durationSec = durSec,
            sourcePlatform = SourcePlatform.LOCAL_FILE,
            originalAvailable = true,
            status = TrackStatus.READY_OFFLINE,
            healedSource = "Desktop",
            localPath = canonical.absolutePath,
            localExt = canonical.extension.lowercase(),
            replayGainDb = rgDb,
            replayGainPeak = rgPeak,
            folderName = canonical.parentFile?.name,
            addedAtEpochMs = canonical.lastModified()
        )
    }.getOrNull()

    private fun readReplayGain(file: File): Pair<Float?, Float?> = runCatching {
        val tag = AudioFileIO.read(file).tag ?: return@runCatching null to null
        var gain: Float? = null
        var peak: Float? = null
        for (k in listOf("REPLAYGAIN_TRACK_GAIN", "replaygain_track_gain", "R128_TRACK_GAIN")) {
            if (gain != null) break
            val raw = runCatching { tag.getFirst(k) }.getOrNull()?.trim() ?: continue
            val num = raw.replace(Regex("""(?i)\s*dB\b.*"""), "").trim().toFloatOrNull() ?: continue
            gain = (if (k == "R128_TRACK_GAIN") num / 256f else num).coerceIn(-18f, 12f)
        }
        for (k in listOf("REPLAYGAIN_TRACK_PEAK", "replaygain_track_peak")) {
            if (peak != null) break
            val num = runCatching { tag.getFirst(k) }.getOrNull()?.trim()?.toFloatOrNull() ?: continue
            if (num.isFinite() && num > 0.01f) peak = num.coerceIn(0.01f, 8.0f)
        }
        if (gain == null || peak == null) {
            val it = tag.fields
            while (it.hasNext() && (gain == null || peak == null)) {
                val field = it.next()
                if (field is AbstractID3v2Frame && field.body is FrameBodyTXXX) {
                    val body = field.body as FrameBodyTXXX
                    val desc = body.description.orEmpty()
                    if (gain == null && (desc.equals("REPLAYGAIN_TRACK_GAIN", true) || desc.equals("R128_TRACK_GAIN", true))) {
                        val num = body.text?.replace(Regex("""(?i)\s*dB\b.*"""), "")?.trim()?.toFloatOrNull()
                        if (num != null) gain = (if (desc.equals("R128_TRACK_GAIN", true)) num / 256f else num).coerceIn(-18f, 12f)
                    } else if (peak == null && desc.equals("REPLAYGAIN_TRACK_PEAK", true)) {
                        val num = body.text?.trim()?.toFloatOrNull()
                        if (num != null && num.isFinite() && num > 0.01f) peak = num.coerceIn(0.01f, 8.0f)
                    }
                } else if (gain == null && field.id.contains("replaygain_track_gain", true)) {
                    val raw = (field as? TagTextField)?.content ?: field.toString()
                    val num = raw.replace(Regex("""(?i)\s*dB\b.*"""), "").trim().toFloatOrNull()
                    if (num != null) gain = num.coerceIn(-18f, 12f)
                }
            }
        }
        gain to peak
    }.getOrDefault(null to null)

    private fun sha12(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val DESKTOP_LOCAL_PLAYLIST_ID = "desktop_local"
        internal val SUPPORTED_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "webm")

        fun defaultDataDir(): File {
            val os = System.getProperty("os.name").lowercase(Locale.US)
            val home = System.getProperty("user.home")
            return when {
                os.contains("win") -> {
                    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
                    if (appData != null) File(appData, "TuneArk") else File(home, ".tuneark")
                }
                os.contains("mac") -> File(home, "Library/Application Support/TuneArk")
                else -> {
                    val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                    if (xdg != null) File(xdg, "tuneark") else File(home, ".local/share/tuneark")
                }
            }
        }
    }
}
