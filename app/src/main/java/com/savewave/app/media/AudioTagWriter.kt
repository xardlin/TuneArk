package com.savewave.app.media

import android.content.Context
import android.graphics.Bitmap
import com.savewave.app.data.AtomicFiles
import com.savewave.app.model.TrackItem
import com.savewave.app.network.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagTextField
import org.jaudiotagger.tag.id3.AbstractID3v2Frame
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.reference.PictureTypes
import java.io.ByteArrayOutputStream
import java.io.File

data class ReplayGainInfo(
    val gainDb: Float? = null,
    val peak: Float? = null
)

object AudioTagWriter {

    private val SUPPORTED_EXTS = setOf("mp3", "m4a", "flac", "ogg")

    suspend fun writeTagsAndArtIfSupported(
        @Suppress("UNUSED_PARAMETER") context: Context,
        audioFile: File,
        ext: String,
        track: TrackItem,
        albumFallback: String?,
        artworkRepo: ArtworkAndLyricsRepository?,
        fastBatchMode: Boolean = false
    ) {
        if (!audioFile.isFile || ext.lowercase() !in SUPPORTED_EXTS) return
        val coverBytes = artworkRepo?.let { repo ->
            val bmp = try {
                if (fastBatchMode) {
                    if (!track.coverUrl.isNullOrBlank()) {
                        withTimeoutOrNull(3_000L) { repo.loadCoverBitmap(track.coverUrl, maxPx = 500) }
                    } else null
                } else {
                    repo.loadCoverBitmap(track.coverUrl, maxPx = 500)
                        ?: repo.findCoverFallbackUrl(track.artist, track.title)?.let { repo.loadCoverBitmap(it, maxPx = 500) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            bmp?.let { bitmapToJpegBytes(it) }
        }
        val lyricsText = if (fastBatchMode) {
            null
        } else {
            try {
                artworkRepo?.getOrFetchLyrics(track)?.let { it.syncedLyrics ?: it.plainLyrics }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }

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
        }.onFailure { err ->
            DiagnosticsLog.record("TAGS", "${track.artist} - ${track.title}: ${err.message ?: err.javaClass.simpleName}")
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

    fun writeLyricsIfSupported(audioFile: File, ext: String, lyricsText: String): Boolean {
        if (!audioFile.isFile || ext.lowercase() !in SUPPORTED_EXTS) return false
        return runCatching {
            val af = AudioFileIO.read(audioFile)
            val tag = af.tagOrCreateAndSetDefault
            if (lyricsText.isBlank()) tag.deleteField(FieldKey.LYRICS)
            else tag.setField(FieldKey.LYRICS, lyricsText)
            af.commit()
            true
        }.getOrDefault(false)
    }

    fun writeCoverBytesIfSupported(audioFile: File, ext: String, coverBytes: ByteArray): Boolean {
        val cleanExt = ext.lowercase()
        if (!audioFile.isFile || cleanExt !in SUPPORTED_EXTS || coverBytes.isEmpty()) return false
        val parent = audioFile.parentFile ?: return false
        val tmp = File(parent, ".tmp_art_${System.currentTimeMillis()}.$cleanExt")
        return try {
            audioFile.copyTo(tmp, overwrite = true)
            val af = AudioFileIO.read(tmp)
            val tag = af.tagOrCreateAndSetDefault
            val artwork = AndroidArtwork().apply {
                binaryData = coverBytes
                mimeType = "image/jpeg"
                pictureType = PictureTypes.DEFAULT_ID
            }
            tag.deleteArtworkField()
            tag.setField(artwork)
            af.commit()
            AtomicFiles.moveReplacing(tmp, audioFile)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    fun readReplayGainDb(audioFile: File): Float? = readReplayGainInfo(audioFile).gainDb

    fun readReplayGainInfo(audioFile: File): ReplayGainInfo {
        if (!audioFile.isFile) return ReplayGainInfo()
        return runCatching {
            val tag = AudioFileIO.read(audioFile).tag ?: return ReplayGainInfo()
            var gainDb: Float? = null
            var peak: Float? = null

            val gainKeys = listOf("REPLAYGAIN_TRACK_GAIN", "replaygain_track_gain", "R128_TRACK_GAIN")
            for (k in gainKeys) {
                if (gainDb != null) break
                val raw = runCatching { tag.getFirst(k) }.getOrNull()?.trim() ?: continue
                if (raw.isBlank()) continue
                gainDb = parseReplayGainDb(raw, isR128 = k == "R128_TRACK_GAIN")
            }
            val peakKeys = listOf("REPLAYGAIN_TRACK_PEAK", "replaygain_track_peak")
            for (k in peakKeys) {
                if (peak != null) break
                val raw = runCatching { tag.getFirst(k) }.getOrNull()?.trim() ?: continue
                if (raw.isBlank()) continue
                peak = parseReplayGainPeak(raw)
            }

            if (gainDb == null || peak == null) {
                val it = tag.fields
                while (it.hasNext() && (gainDb == null || peak == null)) {
                    val field = it.next()
                    if (field is AbstractID3v2Frame) {
                        val body = field.body
                        if (body is FrameBodyTXXX) {
                            val desc = body.description.orEmpty()
                            if (gainDb == null && (desc.equals("REPLAYGAIN_TRACK_GAIN", ignoreCase = true) ||
                                    desc.equals("R128_TRACK_GAIN", ignoreCase = true))
                            ) {
                                gainDb = parseReplayGainDb(body.text, isR128 = desc.equals("R128_TRACK_GAIN", ignoreCase = true))
                            } else if (peak == null && desc.equals("REPLAYGAIN_TRACK_PEAK", ignoreCase = true)) {
                                peak = parseReplayGainPeak(body.text)
                            }
                        }
                    } else if (gainDb == null && (field.id.contains("replaygain_track_gain", ignoreCase = true) ||
                            field.id.contains("R128_TRACK_GAIN", ignoreCase = true))
                    ) {
                        val rawVal = (field as? TagTextField)?.content ?: field.toString()
                        gainDb = parseReplayGainDb(rawVal, isR128 = field.id.contains("R128_TRACK_GAIN", ignoreCase = true))
                    } else if (peak == null && field.id.contains("replaygain_track_peak", ignoreCase = true)) {
                        val rawVal = (field as? TagTextField)?.content ?: field.toString()
                        peak = parseReplayGainPeak(rawVal)
                    }
                }
            }
            ReplayGainInfo(gainDb = gainDb, peak = peak)
        }.getOrDefault(ReplayGainInfo())
    }

    private fun parseReplayGainDb(raw: String?, isR128: Boolean): Float? {
        val cleaned = raw?.trim().orEmpty()
            .replace(Regex("""(?i)\s*dB\b.*"""), "")
            .trim()
        val num = cleaned.toFloatOrNull() ?: return null
        val db = if (isR128) (num / 256f) else num
        return db.coerceIn(-18f, 12f)
    }

    private fun parseReplayGainPeak(raw: String?): Float? {
        val num = raw?.trim()?.toFloatOrNull() ?: return null
        if (!num.isFinite() || num <= 0.01f) return null
        return num.coerceIn(0.01f, 8.0f)
    }

    private fun bitmapToJpegBytes(bmp: Bitmap): ByteArray? {
        if (bmp.isRecycled) return null
        return ByteArrayOutputStream().use { baos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
            baos.toByteArray()
        }
    }
}
