package com.savewave.app.importer

import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

data class CueParseResult(
    val playlist: PlaylistEntry,
    val tracks: List<TrackItem>,
    val referencedAudioFile: String?
)

/** Parses .cue sheets (UTF-8 or Windows-1251) into virtual clipped TrackItems. */
object CueSheetParser {

    private val QUOTED_RE = Regex(""""([^"]+)"""")
    private val INDEX_RE = Regex("""^INDEX\s+(\d+)\s+(\d+):(\d+):(\d+)""", RegexOption.IGNORE_CASE)
    private val TRACK_RE = Regex("""^TRACK\s+(\d+)\s+AUDIO""", RegexOption.IGNORE_CASE)
    private val RG_TRACK_RE = Regex("""^REM\s+REPLAYGAIN_TRACK_GAIN\s+([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val RG_ALBUM_RE = Regex("""^REM\s+REPLAYGAIN_ALBUM_GAIN\s+([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    fun decodeCueBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1251"))
        }
    }

    fun parseTimeToMs(mm: Long, ss: Long, ff: Long): Long =
        ((mm * 60L + ss) * 1000L + (ff * 1000L) / 75L).coerceAtLeast(0L)

    fun parse(
        rawCueText: String,
        fallbackName: String = "CUE Альбом",
        resolvedAudioPath: String? = null,
        resolvedAudioExt: String? = null,
        totalAudioDurationMs: Long = 0L
    ): CueParseResult {
        var albumTitle = fallbackName.trim().ifBlank { "CUE Альбом" }
        var albumPerformer = ""
        var albumRgDb: Float? = null
        var currentFile: String? = null

        data class MutableCueTrack(
            val number: Int,
            val fileRef: String?,
            var title: String = "",
            var performer: String = "",
            var index01Ms: Long? = null,
            var index00Ms: Long? = null,
            var trackRgDb: Float? = null
        )

        val rawTracks = mutableListOf<MutableCueTrack>()
        var currentTrack: MutableCueTrack? = null

        for (rawLine in rawCueText.lines()) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            val upper = line.uppercase()

            val rgAlb = RG_ALBUM_RE.find(line)
            if (rgAlb != null) {
                albumRgDb = rgAlb.groupValues[1].toFloatOrNull()
                continue
            }
            val rgTrk = RG_TRACK_RE.find(line)
            if (rgTrk != null) {
                currentTrack?.trackRgDb = rgTrk.groupValues[1].toFloatOrNull()
                continue
            }

            if (upper.startsWith("FILE ")) {
                val fName = extractFileArg(line.substring(5))
                if (fName.isNotBlank()) currentFile = fName
                continue
            }
            val trkMatch = TRACK_RE.find(line)
            if (trkMatch != null) {
                val num = trkMatch.groupValues[1].toIntOrNull() ?: (rawTracks.size + 1)
                currentTrack = MutableCueTrack(number = num, fileRef = currentFile)
                rawTracks += currentTrack!!
                continue
            }
            if (upper.startsWith("TRACK ")) {
                currentTrack = null
                continue
            }
            if (upper.startsWith("TITLE ")) {
                val value = extractTextArg(line.substring(6))
                if (currentTrack == null) {
                    if (value.isNotBlank()) albumTitle = value
                } else {
                    currentTrack.title = value
                }
                continue
            }
            if (upper.startsWith("PERFORMER ")) {
                val value = extractTextArg(line.substring(10))
                if (currentTrack == null) {
                    if (value.isNotBlank()) albumPerformer = value
                } else {
                    currentTrack.performer = value
                }
                continue
            }
            INDEX_RE.find(line)?.let { m ->
                val tr = currentTrack ?: return@let
                val idxCode = m.groupValues[1].toIntOrNull() ?: return@let
                val ms = parseTimeToMs(
                    m.groupValues[2].toLongOrNull() ?: 0L,
                    m.groupValues[3].toLongOrNull() ?: 0L,
                    m.groupValues[4].toLongOrNull() ?: 0L
                )
                if (idxCode == 1) tr.index01Ms = ms
                else if (idxCode == 0 && tr.index00Ms == null) tr.index00Ms = ms
            }
        }

        val firstNonNullFile = rawTracks.firstNotNullOfOrNull { it.fileRef }
        val normalizedTracks = rawTracks.map { tr ->
            if (tr.fileRef == null && firstNonNullFile != null) tr.copy(fileRef = firstNonNullFile) else tr
        }
        val indexedTracks = normalizedTracks.filter { (it.index01Ms ?: it.index00Ms) != null }
        val playlistId = "cue_" + sha12("$albumPerformer|$albumTitle|${firstNonNullFile.orEmpty()}")
        val distinctFiles = indexedTracks.mapNotNull { it.fileRef }.distinct()
        val singleFile = distinctFiles.size <= 1
        val resolvedRefFile = distinctFiles.firstOrNull() ?: currentFile
        val hasLocal = singleFile && !resolvedAudioPath.isNullOrBlank() && (
            resolvedAudioPath.startsWith("content://") || File(resolvedAudioPath).isFile
        )
        val ext = resolvedAudioExt?.lowercase()?.takeIf { it.isNotBlank() }
            ?: resolvedRefFile?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotBlank() }

        val items = mutableListOf<TrackItem>()
        for (i in indexedTracks.indices) {
            val cur = indexedTracks[i]
            val startMs = cur.index01Ms ?: cur.index00Ms ?: continue
            val next = indexedTracks.getOrNull(i + 1)
            val sameFileAsNext = next != null && next.fileRef == cur.fileRef
            val endMs: Long? = when {
                sameFileAsNext -> (next!!.index01Ms ?: next.index00Ms)?.takeIf { it > startMs }
                singleFile && totalAudioDurationMs > startMs -> totalAudioDurationMs
                else -> null
            }
            val durSec = when {
                endMs != null -> ((endMs - startMs) / 1000L).coerceAtLeast(1L)
                else -> 0L
            }
            val artist = cur.performer.ifBlank { albumPerformer }.ifBlank { "Неизвестный исполнитель" }
            val title = cur.title.ifBlank { "Трек ${cur.number}" }
            val tid = "cue_" + sha12("$playlistId|${cur.number}|$startMs|${cur.fileRef.orEmpty()}")
            items += TrackItem(
                id = tid,
                playlistId = playlistId,
                artist = artist,
                title = title,
                albumName = albumTitle,
                durationSec = durSec,
                sourcePlatform = SourcePlatform.CUE,
                originalAvailable = true,
                status = if (hasLocal) TrackStatus.READY_OFFLINE else TrackStatus.AVAILABLE_ORIGINAL,
                healedSource = if (hasLocal) "CUE ${ext?.uppercase() ?: "AUDIO"}" else null,
                localPath = if (hasLocal) resolvedAudioPath else null,
                localExt = if (hasLocal) ext else null,
                replayGainDb = cur.trackRgDb ?: albumRgDb,
                clipStartMs = if (hasLocal) startMs else null,
                clipEndMs = if (hasLocal) endMs else null,
                addedAtEpochMs = System.currentTimeMillis()
            )
        }

        val plName = if (albumPerformer.isNotBlank() && !albumTitle.contains(albumPerformer, ignoreCase = true)) {
            "$albumPerformer — $albumTitle"
        } else albumTitle
        val entry = PlaylistEntry(
            id = playlistId,
            name = plName,
            sourcePlatform = SourcePlatform.CUE
        )
        return CueParseResult(entry, items, resolvedRefFile.takeIf { singleFile })
    }

    private fun extractFileArg(raw: String): String {
        val t = raw.trim()
        val quoted = QUOTED_RE.find(t)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        return t.replace(Regex("""\s+(?:WAVE|MP3|FLAC|BINARY|AIFF|MOTOROLA)\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .trim('"')
    }

    private fun extractTextArg(raw: String): String {
        val t = raw.trim()
        val quoted = QUOTED_RE.find(t)?.groupValues?.getOrNull(1)
        if (!quoted.isNullOrBlank()) return quoted.trim()
        return t.trim('"')
    }

    private fun sha12(raw: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }
}
