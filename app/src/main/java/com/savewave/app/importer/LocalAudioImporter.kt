package com.savewave.app.importer

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.savewave.app.media.AudioTagWriter
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class LocalScanResult(val playlists: List<PlaylistEntry>, val tracks: List<TrackItem>, val skippedCount: Int = 0)

object LocalAudioImporter {
    const val LOCAL_PLAYLIST_ID = "local_library"
    private val ALLOWED_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "aac", "wav")
    private val EXCLUDED_SEGMENTS = setOf(
        "tuneark", "savewave", "whatsapp", "whatsapp audio", "whatsapp voice notes",
        "telegram", "telegram audio", "viber", "recordings", "voice", "voice notes",
        "voice recorder", "call recordings", "calls", "ringtones", "notifications",
        "alarms", "android", ".thumbnails"
    )
    private val TRACK_PREFIX_REGEX = Regex("""^\d{1,3}\s*[.)_-]\s+""")
    private val ARTIST_TITLE_SEPARATORS = listOf(" — ", " – ", " - ")

    fun isExcludedFolder(relativePath: String?, bucketName: String?): Boolean {
        val segments = listOfNotNull(relativePath, bucketName)
            .flatMap { it.split('/', '\\') }
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
        return segments.any { seg ->
            seg in EXCLUDED_SEGMENTS || seg.startsWith("whatsapp ") || seg.startsWith("telegram ")
        }
    }

    fun extractFolderName(relativePath: String?, bucketName: String?): String {
        val rel = relativePath?.trim()?.trim('/')?.takeIf { it.isNotBlank() }
        return rel?.substringAfterLast('/')?.trim()?.takeIf { it.isNotBlank() }
            ?: bucketName?.trim()?.takeIf { it.isNotBlank() } ?: "Музыка"
    }

    fun parseArtistAndTitle(rawArtist: String?, rawTitle: String?, displayName: String?): Pair<String, String> {
        val baseFile = displayName.orEmpty().substringBeforeLast('.').trim()
        val cleanArtist = rawArtist?.trim()?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) && it != "Неизвестный" }
        val cleanTitle = rawTitle?.trim()?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) } ?: baseFile
        if (cleanArtist != null) return cleanArtist to cleanTitle
        val splitSource = listOf(cleanTitle, baseFile).firstOrNull { src ->
            ARTIST_TITLE_SEPARATORS.any { src.contains(it) }
        }?.replaceFirst(TRACK_PREFIX_REGEX, "")?.trim()
        if (splitSource != null) {
            for (sep in ARTIST_TITLE_SEPARATORS) {
                val idx = splitSource.indexOf(sep)
                if (idx > 0 && idx + sep.length < splitSource.length) {
                    val left = splitSource.substring(0, idx).trim()
                    val right = splitSource.substring(idx + sep.length).trim()
                    if (left.isNotBlank() && right.isNotBlank()) return left to right
                }
            }
        }
        return "Неизвестный" to cleanTitle.ifBlank { "Без названия" }
    }

    suspend fun scanAndAdoptMediaStore(
        context: Context,
        audioDir: File,
        groupByFolders: Boolean = false,
        maxTracks: Int = 800
    ): Result<LocalScanResult> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val cols = mutableListOf(
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.IS_MUSIC
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cols += MediaStore.Audio.Media.RELATIVE_PATH
                cols += MediaStore.Audio.Media.BUCKET_DISPLAY_NAME
            }
            val qFilter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) " AND ${MediaStore.Audio.Media.IS_PODCAST} = 0" else ""
            val selection = "${MediaStore.Audio.Media.DURATION} >= 15000 AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0 AND " +
                "${MediaStore.Audio.Media.IS_NOTIFICATION} = 0 AND ${MediaStore.Audio.Media.IS_ALARM} = 0$qFilter"
            val out = mutableListOf<TrackItem>()
            val playlistsById = linkedMapOf<String, PlaylistEntry>()
            var skipped = 0
            resolver.query(uri, cols.toTypedArray(), selection, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val addedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val musicCol = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME) else -1
                while (c.moveToNext() && out.size < maxTracks) {
                    val relPath = if (relCol >= 0) c.getString(relCol) else null
                    val bucket = if (bucketCol >= 0) c.getString(bucketCol) else null
                    val isMusic = if (musicCol >= 0) c.getInt(musicCol) else 1
                    if (isExcludedFolder(relPath, bucket) || (isMusic == 0 && relPath == null)) { skipped++; continue }
                    val displayName = c.getString(nameCol).orEmpty()
                    val (artist, title) = parseArtistAndTitle(c.getString(artistCol), c.getString(titleCol), displayName)
                    if (title.isBlank()) continue
                    val mediaId = c.getLong(idCol)
                    val ext = displayName.substringAfterLast('.', "").lowercase().let { if (it in ALLOWED_EXTS) it else "mp3" }
                    val album = c.getString(albumCol)?.trim()?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
                    val durSec = (c.getLong(durCol) / 1000L).coerceAtLeast(0L)
                    val addedMs = if (addedCol >= 0) c.getLong(addedCol).coerceAtLeast(0L) * 1000L else System.currentTimeMillis()
                    val folder = extractFolderName(relPath, bucket)
                    val pid = if (groupByFolders) "local_dir_" + sha12(folder.lowercase()) else LOCAL_PLAYLIST_ID
                    val pname = if (groupByFolders) "Папка: $folder" else "Локальная музыка"
                    playlistsById.putIfAbsent(pid, PlaylistEntry(id = pid, name = pname, sourcePlatform = SourcePlatform.LOCAL_FILE))
                    val trackId = "loc_" + sha12("$mediaId|$displayName")
                    val destFile = File(audioDir, "$trackId.$ext")
                    if (!destFile.isFile || destFile.length() < 4096L) {
                        val partFile = File(audioDir, "$trackId.$ext.part")
                        val copied = runCatching {
                            resolver.openInputStream(ContentUris.withAppendedId(uri, mediaId))?.use { inp ->
                                FileOutputStream(partFile).use { fos -> inp.copyTo(fos, 16 * 1024) }
                            }
                            partFile.isFile && partFile.length() >= 4096L && (!destFile.exists() || destFile.delete()) && partFile.renameTo(destFile)
                        }.getOrDefault(false)
                        if (!copied) { runCatching { partFile.delete() }; continue }
                    }
                    out += TrackItem(
                        id = trackId, playlistId = pid, artist = artist, title = title, albumName = album,
                        durationSec = durSec, sourcePlatform = SourcePlatform.LOCAL_FILE, originalAvailable = true,
                        status = TrackStatus.READY_OFFLINE, healedSource = "Память: $folder",
                        localPath = destFile.absolutePath, localExt = ext,
                        replayGainDb = AudioTagWriter.readReplayGainDb(destFile),
                        folderName = folder, addedAtEpochMs = addedMs
                    )
                }
            }
            if (playlistsById.isEmpty() && !groupByFolders) {
                playlistsById[LOCAL_PLAYLIST_ID] = PlaylistEntry(LOCAL_PLAYLIST_ID, "Локальная музыка", SourcePlatform.LOCAL_FILE)
            }
            LocalScanResult(playlistsById.values.toList(), out, skipped)
        }
    }

    private fun sha12(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }
}
