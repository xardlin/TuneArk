package com.savewave.app.importer

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.savewave.app.data.AtomicFiles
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

data class SharedPlaylistTextImport(val name: String, val rawText: String, val isCue: Boolean = false)

data class SharedUriImportResult(
    val audioTracks: List<TrackItem> = emptyList(),
    val playlists: List<SharedPlaylistTextImport> = emptyList(),
    val audioDisplayNames: Map<String, String> = emptyMap()
)

object LocalAudioImporter {
    const val LOCAL_PLAYLIST_ID = "local_library"
    const val SHARED_PLAYLIST_ID = "shared_files_tuneark"
    private val ALLOWED_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "aac", "wav", "m4b")
    private val PLAYLIST_EXTS = setOf("m3u", "m3u8", "pls", "txt", "cue")
    private val MAX_SHARED_AUDIO_BYTES = 250L * 1024L * 1024L
    private val MAX_SHARED_TEXT_BYTES = 2 * 1024 * 1024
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
        @Suppress("UNUSED_PARAMETER") audioDir: File,
        groupByFolders: Boolean = false,
        maxTracks: Int = 2500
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
                    val contentUri = ContentUris.withAppendedId(uri, mediaId).toString()
                    out += TrackItem(
                        id = trackId, playlistId = pid, artist = artist, title = title, albumName = album,
                        durationSec = durSec, sourcePlatform = SourcePlatform.LOCAL_FILE, originalAvailable = true,
                        status = TrackStatus.READY_OFFLINE, healedSource = "Память: $folder",
                        localPath = contentUri, localExt = ext,
                        replayGainDb = null,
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

    suspend fun importSharedUris(
        context: Context,
        audioDir: File,
        uris: List<Uri>
    ): Result<SharedUriImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            audioDir.mkdirs()
            val resolver = context.contentResolver
            val importedTracks = mutableListOf<TrackItem>()
            val importedPlaylists = mutableListOf<SharedPlaylistTextImport>()
            val displayNames = mutableMapOf<String, String>()

            for ((idx, uri) in uris.distinct().take(40).withIndex()) {
                val mime = resolver.getType(uri)?.lowercase().orEmpty()
                var displayName = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
                var declaredSize = -1L
                runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                            if (nIdx >= 0) c.getString(nIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                            if (sIdx >= 0 && !c.isNull(sIdx)) declaredSize = c.getLong(sIdx)
                        }
                    }
                }
                val ext = displayName.substringAfterLast('.', "").lowercase()
                val looksLikePlaylist = ext in PLAYLIST_EXTS ||
                    mime.contains("mpegurl") || mime == "application/x-cue" ||
                    (mime == "text/plain" && ext != "mp3")

                if (looksLikePlaylist) {
                    if (declaredSize > MAX_SHARED_TEXT_BYTES) continue
                    val rawBytes = resolver.openInputStream(uri)?.use { ins ->
                        val buf = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            total += r
                            if (total > MAX_SHARED_TEXT_BYTES) error("Файл плейлиста слишком большой")
                            out.write(buf, 0, r)
                        }
                        out.toByteArray()
                    } ?: continue
                    val isCue = (ext == "cue" || mime == "application/x-cue")
                    val text = CueSheetParser.decodeCueBytes(rawBytes)
                    val plName = displayName.substringBeforeLast('.').ifBlank { "Импорт плейлиста" }
                    importedPlaylists += SharedPlaylistTextImport(plName, text, isCue = isCue)
                    continue
                }

                if (declaredSize > MAX_SHARED_AUDIO_BYTES) continue
                val cleanExt = when {
                    ext in ALLOWED_EXTS -> ext
                    mime.contains("flac") -> "flac"
                    mime.contains("ogg") || mime.contains("opus") -> "ogg"
                    mime.contains("mp4") || mime.contains("aac") -> "m4a"
                    mime.contains("wav") -> "wav"
                    mime.startsWith("audio/") -> "mp3"
                    else -> continue
                }
                val tempFile = File(audioDir, "shared_tmp_${System.currentTimeMillis()}_$idx.$cleanExt")
                var copiedBytes = 0L
                val copyOk = runCatching {
                    resolver.openInputStream(uri)?.use { ins ->
                        FileOutputStream(tempFile).use { fos ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val r = ins.read(buf)
                                if (r <= 0) break
                                copiedBytes += r
                                if (copiedBytes > MAX_SHARED_AUDIO_BYTES) error("Аудиофайл превышает 250 МБ")
                                fos.write(buf, 0, r)
                            }
                            fos.fd.sync()
                        }
                    } ?: error("Нет доступа к файлу")
                }.isSuccess
                if (!copyOk || copiedBytes <= 0L) {
                    tempFile.delete()
                    continue
                }

                val stableName = "shared_${sha12("$displayName|$copiedBytes")}.$cleanExt"
                val finalFile = File(audioDir, stableName)
                if (!finalFile.exists()) {
                    AtomicFiles.moveReplacing(tempFile, finalFile)
                } else {
                    tempFile.delete()
                }

                val mmr = MediaMetadataRetriever()
                var metaArtist: String? = null
                var metaTitle: String? = null
                var metaAlbum: String? = null
                var durSec = 0L
                try {
                    mmr.setDataSource(finalFile.absolutePath)
                    metaArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    metaTitle = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    metaAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    durSec = (ms / 1000L).coerceAtLeast(0L)
                } catch (_: Throwable) {
                } finally {
                    runCatching { mmr.release() }
                }

                val (artist, title) = parseArtistAndTitle(metaArtist, metaTitle, displayName)
                val trackId = "shf_" + sha12("${finalFile.name}|$artist|$title")
                if (displayName.isNotBlank()) displayNames[trackId] = displayName
                importedTracks += TrackItem(
                    id = trackId,
                    playlistId = SHARED_PLAYLIST_ID,
                    artist = artist,
                    title = title,
                    albumName = metaAlbum?.trim()?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) },
                    durationSec = durSec,
                    sourcePlatform = SourcePlatform.LOCAL_FILE,
                    originalAvailable = true,
                    status = TrackStatus.READY_OFFLINE,
                    healedSource = "Из чата / файла",
                    localPath = finalFile.absolutePath,
                    localExt = cleanExt,
                    folderName = "Из файлов",
                    addedAtEpochMs = System.currentTimeMillis()
                )
            }
            SharedUriImportResult(importedTracks, importedPlaylists, displayNames)
        }
    }
}
