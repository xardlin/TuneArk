package com.savewave.desktop

import com.savewave.app.data.AtomicFiles
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.BackupTrackDto
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.SyncResult
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.TuneArkBackupDto
import com.savewave.app.sync.LanSyncManifestMeta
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
import java.security.MessageDigest
import java.util.Locale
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
    val audioDir = File(dataDir, "audio").apply { mkdirs() }
    private val lock = Any()

    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<AppDatabaseState> = _state.asStateFlow()

    init {
        // Silence noisy jaudiotagger JUL info logs on desktop
        runCatching { Logger.getLogger("org.jaudiotagger").level = Level.OFF }
        dataDir.mkdirs()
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

    fun updateTrack(trackId: String, transform: (TrackItem) -> TrackItem) {
        synchronized(lock) {
            val cur = _state.value
            val next = cur.tracks.map { if (it.id == trackId) transform(it) else it }
            persistLocked(cur.copy(tracks = next))
        }
    }

    fun toggleLike(track: TrackItem) {
        val key = DailyMixEngine.trackKey(track.artist, track.title)
        synchronized(lock) {
            val cur = _state.value
            val nextKeys = if (key in cur.likedTrackKeys) cur.likedTrackKeys - key else cur.likedTrackKeys + key
            persistLocked(cur.copy(likedTrackKeys = nextKeys))
        }
    }

    fun updateDspSettings(replayGainEnabled: Boolean? = null, skipSilence: Boolean? = null) {
        synchronized(lock) {
            val cur = _state.value
            persistLocked(
                cur.copy(
                    replayGainEnabled = replayGainEnabled ?: cur.replayGainEnabled,
                    skipSilence = skipSilence ?: cur.skipSilence
                )
            )
        }
    }

    fun exportBackupJson(): String {
        val cur = _state.value
        val dto = TuneArkBackupDto(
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
            likedTrackKeys = cur.likedTrackKeys,
            playlists = cur.playlists,
            tracks = cur.tracks.map { t ->
                BackupTrackDto(
                    id = t.id,
                    playlistId = t.playlistId,
                    artist = t.artist,
                    title = t.title,
                    albumName = t.albumName,
                    ymTrackId = t.ymTrackId,
                    durationSec = t.durationSec,
                    sourcePlatform = t.sourcePlatform,
                    originalAvailable = t.originalAvailable,
                    coverUrl = t.coverUrl,
                    healedSource = t.healedSource,
                    healedUrl = t.healedUrl,
                    matchConfidence = t.matchConfidence,
                    lyricsOffsetMs = t.lyricsOffsetMs,
                    replayGainDb = t.replayGainDb,
                    replayGainPeak = t.replayGainPeak,
                    userEdited = t.userEdited,
                    folderName = t.folderName,
                    addedAtEpochMs = t.addedAtEpochMs,
                    clipStartMs = t.clipStartMs,
                    clipEndMs = t.clipEndMs,
                    playCount = t.playCount,
                    totalListenedMs = t.totalListenedMs,
                    lastPlayedAtMs = t.lastPlayedAtMs
                )
            }
        )
        return json.encodeToString(dto)
    }

    fun importBackupJson(rawJson: String, mergeOnly: Boolean = true): Result<SyncResult> = runCatching {
        val dto = json.decodeFromString<TuneArkBackupDto>(rawJson)
        val existingFiles = audioDir.listFiles()?.filter { it.isFile }.orEmpty()
        val deduped = dto.tracks.distinctBy { it.id }
        synchronized(lock) {
            val cur = _state.value
            val incomingById = deduped.associateBy { it.id }
            val existingById = cur.tracks.associateBy { it.id }
            val mergedPlaylists = if (mergeOnly) {
                (cur.playlists + dto.playlists).distinctBy { it.id }
            } else {
                (dto.playlists + cur.playlists).distinctBy { it.id }
            }
            var added = 0
            var kept = 0
            val updatedExisting = cur.tracks.map { prev ->
                val b = incomingById[prev.id]
                if (b != null) {
                    kept++
                    prev.copy(
                        healedSource = prev.healedSource ?: b.healedSource,
                        healedUrl = prev.healedUrl ?: b.healedUrl,
                        matchConfidence = maxOf(prev.matchConfidence, b.matchConfidence),
                        playCount = maxOf(prev.playCount, b.playCount),
                        totalListenedMs = maxOf(prev.totalListenedMs, b.totalListenedMs),
                        lastPlayedAtMs = maxOf(prev.lastPlayedAtMs, b.lastPlayedAtMs),
                        replayGainDb = prev.replayGainDb ?: b.replayGainDb,
                        replayGainPeak = prev.replayGainPeak ?: b.replayGainPeak
                    )
                } else prev
            }
            val newTracks = deduped.mapNotNull { b ->
                if (b.id in existingById) null
                else {
                    added++
                    val matched = existingFiles.firstOrNull { it.nameWithoutExtension.contains(b.id) }
                    TrackItem(
                        id = b.id,
                        playlistId = b.playlistId,
                        artist = b.artist,
                        title = b.title,
                        albumName = b.albumName,
                        ymTrackId = b.ymTrackId,
                        durationSec = b.durationSec,
                        sourcePlatform = b.sourcePlatform,
                        originalAvailable = b.originalAvailable,
                        coverUrl = b.coverUrl,
                        status = if (matched != null) TrackStatus.READY_OFFLINE else TrackStatus.BLOCKED_NEEDS_HEAL,
                        healedSource = b.healedSource,
                        healedUrl = b.healedUrl,
                        matchConfidence = b.matchConfidence,
                        localPath = matched?.absolutePath,
                        localExt = matched?.extension?.lowercase(),
                        lyricsOffsetMs = b.lyricsOffsetMs,
                        replayGainDb = b.replayGainDb,
                        replayGainPeak = b.replayGainPeak,
                        userEdited = b.userEdited,
                        folderName = b.folderName,
                        addedAtEpochMs = b.addedAtEpochMs,
                        playCount = b.playCount,
                        totalListenedMs = b.totalListenedMs,
                        lastPlayedAtMs = b.lastPlayedAtMs
                    )
                }
            }
            val next = if (mergeOnly) {
                cur.copy(
                    playlists = mergedPlaylists,
                    tracks = updatedExisting + newTracks,
                    likedTrackKeys = cur.likedTrackKeys + dto.likedTrackKeys
                )
            } else {
                cur.copy(
                    playlists = mergedPlaylists,
                    tracks = updatedExisting + newTracks,
                    likedTrackKeys = cur.likedTrackKeys + dto.likedTrackKeys,
                    skipSilence = dto.skipSilence,
                    crossfadeSec = dto.crossfadeSec,
                    replayGainEnabled = dto.replayGainEnabled
                )
            }
            persistLocked(next)
            SyncResult(added = added, kept = kept)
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
        private val SUPPORTED_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "wav")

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
