package com.savewave.app.media

import android.content.Context
import android.graphics.Bitmap
import com.savewave.app.model.TrackItem
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.reference.PictureTypes
import java.io.ByteArrayOutputStream
import java.io.File

object AudioTagWriter {

    private val SUPPORTED_EXTS = setOf("mp3", "m4a", "flac", "ogg")

    suspend fun writeTagsAndArtIfSupported(
        @Suppress("UNUSED_PARAMETER") context: Context,
        audioFile: File,
        ext: String,
        track: TrackItem,
        albumFallback: String?,
        artworkRepo: ArtworkAndLyricsRepository?
    ) {
        if (!audioFile.isFile || ext.lowercase() !in SUPPORTED_EXTS) return
        val coverBytes = artworkRepo?.let { repo ->
            val bmp = repo.loadCoverBitmap(track.coverUrl, maxPx = 500)
                ?: repo.findCoverFallbackUrl(track.artist, track.title)?.let { repo.loadCoverBitmap(it, maxPx = 500) }
            bmp?.let { bitmapToJpegBytes(it) }
        }
        val lyricsText = runCatching {
            artworkRepo?.getOrFetchLyrics(track)?.let { it.syncedLyrics ?: it.plainLyrics }
        }.getOrNull()

        runCatching {
            val af = AudioFileIO.read(audioFile)
            val tag = af.tagOrCreateAndSetDefault
            if (track.title.isNotBlank()) tag.setField(FieldKey.TITLE, track.title)
            if (track.artist.isNotBlank()) tag.setField(FieldKey.ARTIST, track.artist)
            val album = track.albumName?.takeIf { it.isNotBlank() } ?: albumFallback?.takeIf { it.isNotBlank() }
            if (!album.isNullOrBlank()) tag.setField(FieldKey.ALBUM, album)
            tag.setField(FieldKey.COMMENT, "TuneArk")
            if (!lyricsText.isNullOrBlank()) {
                runCatching { tag.setField(FieldKey.LYRICS, lyricsText) }
            }
            if (coverBytes != null && coverBytes.isNotEmpty()) {
                val artwork = AndroidArtwork().apply {
                    binaryData = coverBytes
                    mimeType = "image/jpeg"
                    pictureType = PictureTypes.DEFAULT_ID
                }
                tag.deleteArtworkField()
                tag.setField(artwork)
            }
            af.commit()
        }
    }

    fun readEmbeddedLyrics(audioFile: File): String? {
        if (!audioFile.isFile) return null
        return runCatching {
            val tag = AudioFileIO.read(audioFile).tag ?: return null
            val list = tag.getAll(FieldKey.LYRICS)
            list.firstOrNull { !it.isNullOrBlank() && it.contains('[') }
                ?: list.firstOrNull { !it.isNullOrBlank() }
                ?: tag.getFirst(FieldKey.LYRICS)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun readReplayGainDb(audioFile: File): Float? {
        if (!audioFile.isFile) return null
        return runCatching {
            val tag = AudioFileIO.read(audioFile).tag ?: return null
            val keys = listOf("REPLAYGAIN_TRACK_GAIN", "replaygain_track_gain", "R128_TRACK_GAIN")
            for (k in keys) {
                val raw = runCatching { tag.getFirst(k) }.getOrNull()?.trim() ?: continue
                if (raw.isBlank()) continue
                val num = raw.replace("dB", "", ignoreCase = true).trim().toFloatOrNull() ?: continue
                val db = if (k == "R128_TRACK_GAIN") (num / 256f) else num
                return db.coerceIn(-18f, 12f)
            }
            null
        }.getOrNull()
    }

    private fun bitmapToJpegBytes(bmp: Bitmap): ByteArray? {
        if (bmp.isRecycled) return null
        return ByteArrayOutputStream().use { baos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
            baos.toByteArray()
        }
    }
}
