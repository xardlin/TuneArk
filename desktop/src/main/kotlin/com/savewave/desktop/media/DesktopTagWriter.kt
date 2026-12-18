package com.savewave.desktop.media

import com.savewave.app.data.AtomicFiles
import com.savewave.app.model.TrackItem
import kotlinx.coroutines.CancellationException
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.StandardArtwork
import org.jaudiotagger.tag.reference.PictureTypes
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * Pure-JVM audio file verifier and atomic ID3/MP4/FLAC/OGG tag + artwork + lyrics writer for Desktop.
 */
object DesktopTagWriter {

    private val TAGGABLE_EXTS = setOf("mp3", "m4a", "flac", "ogg")

    fun verifyAudioFile(file: File, minBytes: Long = 4096L): Result<Unit> = runCatching {
        require(file.isFile && file.length() >= minBytes) { "Повреждённый или пустой аудиофайл" }
        val head = ByteArray(16)
        val n = FileInputStream(file).use { it.read(head) }
        require(n >= 4) { "Слишком короткий заголовок файла" }
        val ext = file.extension.lowercase()
        val hasValidMagic = hasRecognizedAudioMagic(head, n)
        require(hasValidMagic) { "Файл не распознан как аудио-контейнер" }

        if (ext in TAGGABLE_EXTS || ext == "wav") {
            val af = AudioFileIO.read(file)
            val hdr = af.audioHeader
            require(hdr != null) { "Не удалось прочитать аудио-заголовок" }
            val lenSec = hdr.trackLength
            if (lenSec in 0..0 && file.length() < 16_384L) {
                error("Слишком короткая аудиодорожка")
            }
        }
    }

    internal fun hasRecognizedAudioMagic(head: ByteArray, n: Int): Boolean {
        if (n < 4) return false
        // ID3 (MP3)
        if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) return true
        // Raw MP3/AAC ADTS frame sync (0xFF 0xE0..0xFF)
        if ((head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0) return true
        // FLAC
        if (head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() && head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()) return true
        // OGG / Opus
        if (head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() && head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte()) return true
        // WebM / Matroska
        if (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) return true
        // RIFF WAV
        if (head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte()) return true
        // MP4 / M4A (ftyp at offset 4)
        if (n >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()) return true
        return false
    }

    suspend fun writeTagsAndArtAtomic(
        audioFile: File,
        ext: String,
        track: TrackItem,
        albumFallback: String?,
        artworkRepo: DesktopArtworkAndLyrics?
    ): Boolean {
        val cleanExt = ext.lowercase()
        if (!audioFile.isFile || cleanExt !in TAGGABLE_EXTS) return false

        val coverBytes = try {
            artworkRepo?.loadCoverJpegBytes(track, maxPx = 500)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val lyricsText = try {
            artworkRepo?.loadLyrics(track)?.let { lyr ->
                if (lyr.syncedLines.isNotEmpty()) {
                    lyr.plainText?.takeIf { it.contains('[') } ?: lyr.plainText
                } else {
                    lyr.plainText
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        return writeTagsDirectAtomic(
            audioFile = audioFile,
            ext = cleanExt,
            title = track.title,
            artist = track.artist,
            album = track.albumName?.takeIf { it.isNotBlank() } ?: albumFallback?.takeIf { it.isNotBlank() },
            coverJpegBytes = coverBytes,
            lyricsText = lyricsText
        )
    }

    fun writeTagsDirectAtomic(
        audioFile: File,
        ext: String,
        title: String,
        artist: String,
        album: String?,
        coverJpegBytes: ByteArray? = null,
        lyricsText: String? = null
    ): Boolean {
        val cleanExt = ext.lowercase()
        if (!audioFile.isFile || cleanExt !in TAGGABLE_EXTS) return false
        val parent = audioFile.parentFile ?: return false
        val tmp = File(parent, ".tmp_tag_${UUID.randomUUID().toString().take(10)}.$cleanExt")
        return try {
            audioFile.copyTo(tmp, overwrite = true)
            val af = AudioFileIO.read(tmp)
            val tag = af.tagOrCreateAndSetDefault
            if (title.isNotBlank()) tag.setField(FieldKey.TITLE, title)
            if (artist.isNotBlank()) tag.setField(FieldKey.ARTIST, artist)
            if (!album.isNullOrBlank()) tag.setField(FieldKey.ALBUM, album)
            runCatching { tag.setField(FieldKey.COMMENT, "TuneArk") }
            if (!lyricsText.isNullOrBlank()) {
                runCatching { tag.setField(FieldKey.LYRICS, lyricsText) }
            }
            if (coverJpegBytes != null && coverJpegBytes.isNotEmpty()) {
                val art = StandardArtwork().apply {
                    binaryData = coverJpegBytes
                    mimeType = "image/jpeg"
                    pictureType = PictureTypes.DEFAULT_ID
                }
                tag.deleteArtworkField()
                tag.setField(art)
            }
            af.commit()
            AtomicFiles.moveReplacing(tmp, audioFile)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }
}
