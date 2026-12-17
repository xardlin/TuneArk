package com.savewave.app.importer

import android.content.ContentUris
import android.content.Context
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

object LocalAudioImporter {
    const val LOCAL_PLAYLIST_ID = "local_library"
    private val ALLOWED_EXTS = setOf("mp3", "m4a", "flac", "ogg", "opus", "aac", "wav")

    suspend fun scanAndAdoptMediaStore(
        context: Context,
        audioDir: File,
        maxTracks: Int = 600
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DISPLAY_NAME
            )
            val selection = "${MediaStore.Audio.Media.DURATION} >= 15000 AND (${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%')"
            val out = mutableListOf<TrackItem>()
            resolver.query(uri, projection, selection, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext() && out.size < maxTracks) {
                    val mediaId = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol).orEmpty()
                    val ext = displayName.substringAfterLast('.', "").lowercase().let {
                        if (it in ALLOWED_EXTS) it else "mp3"
                    }
                    val rawTitle = cursor.getString(titleCol)?.trim().orEmpty()
                        .ifBlank { displayName.substringBeforeLast('.') }
                    if (rawTitle.isBlank()) continue
                    val rawArtist = cursor.getString(artistCol)?.trim().orEmpty()
                        .let { if (it.isBlank() || it == "<unknown>") "Неизвестный" else it }
                    val album = cursor.getString(albumCol)?.trim()?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    val durSec = (cursor.getLong(durCol) / 1000L).coerceAtLeast(0L)

                    val trackId = "loc_" + sha12("$mediaId|$displayName")
                    val destFile = File(audioDir, "${trackId}.$ext")
                    if (!destFile.isFile || destFile.length() < 4096L) {
                        val contentUri = ContentUris.withAppendedId(uri, mediaId)
                        val copied = runCatching {
                            resolver.openInputStream(contentUri)?.use { inp ->
                                FileOutputStream(destFile).use { fos -> inp.copyTo(fos, 16 * 1024) }
                            }
                            destFile.isFile && destFile.length() >= 4096L
                        }.getOrDefault(false)
                        if (!copied) {
                            runCatching { destFile.delete() }
                            continue
                        }
                    }

                    val rgDb = AudioTagWriter.readReplayGainDb(destFile)
                    out += TrackItem(
                        id = trackId,
                        playlistId = LOCAL_PLAYLIST_ID,
                        artist = rawArtist,
                        title = rawTitle,
                        albumName = album,
                        durationSec = durSec,
                        sourcePlatform = SourcePlatform.LOCAL_FILE,
                        originalAvailable = true,
                        status = TrackStatus.READY_OFFLINE,
                        healedSource = "Память устройства",
                        localPath = destFile.absolutePath,
                        localExt = ext,
                        replayGainDb = rgDb
                    )
                }
            }
            PlaylistEntry(
                id = LOCAL_PLAYLIST_ID,
                name = "Локальная музыка",
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                sourceUrl = ""
            ) to out
        }
    }

    private fun sha12(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }
}
