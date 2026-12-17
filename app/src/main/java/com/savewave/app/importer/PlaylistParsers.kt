package com.savewave.app.importer

import com.savewave.app.healer.AudioHealer
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

object PlaylistParsers {

    private val json = Json { ignoreUnknownKeys = true }
    private val EXTINF_RE = Regex("""^#EXTINF:(-?\d+)\s*,(.*)$""")

    fun stableTrackId(playlistId: String, artist: String, title: String, index: Int): String {
        val raw = "$playlistId|${artist.lowercase().trim()}|${title.lowercase().trim()}|$index"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    fun parseM3uOrText(playlistId: String, rawText: String, platform: SourcePlatform = SourcePlatform.M3U): List<TrackItem> {
        val items = mutableListOf<TrackItem>()
        var pendingDuration = 0L
        var idx = 0

        for (rawLine in rawText.lines()) {
            val line = rawLine.trim()
            if (line.isBlank()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue

            val extMatch = EXTINF_RE.matchEntire(line)
            if (extMatch != null) {
                pendingDuration = extMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val label = extMatch.groupValues[2].trim()
                if (listOf(" — ", " – ", " - ").any { label.contains(it) }) {
                    val (artist, title) = splitArtistTitle(label)
                    items += buildItem(playlistId, idx++, artist, title, pendingDuration, platform, available = false)
                    pendingDuration = 0L
                }
                continue
            }

            if (line.startsWith("#")) continue
            val isMediaOrPlaylistPath = listOf(
                ".mp3", ".m4a", ".opus", ".flac", ".ogg", ".wav", ".aac", ".webm", ".m4b", ".m3u", ".m3u8"
            ).any { ext -> line.endsWith(ext, ignoreCase = true) }
            if (!line.startsWith("http://", ignoreCase = true) && !line.startsWith("https://", ignoreCase = true) &&
                !isMediaOrPlaylistPath
            ) {
                val (artist, title) = splitArtistTitle(line)
                if (title.isNotBlank()) {
                    items += buildItem(playlistId, idx++, artist, title, pendingDuration, platform, available = false)
                }
            }
            pendingDuration = 0L
        }
        return items
    }

    fun parseYandexPlaylistJson(playlistId: String, jsonText: String): Pair<String, List<TrackItem>> {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val result = root["result"]?.asObjOrNull() ?: root
        val playlistName = result["title"]?.asStrOrNull()?.takeIf { it.isNotBlank() } ?: "Яндекс Музыка"
        val rawTracks = result["tracks"]?.asArrOrNull() ?: JsonArray(emptyList())
        val items = mutableListOf<TrackItem>()
        val seenIds = mutableSetOf<String>()

        rawTracks.forEachIndexed { i, el ->
            val entry = el.asObjOrNull() ?: return@forEachIndexed
            val t = entry["track"]?.asObjOrNull() ?: entry
            val title = t["title"]?.asStrOrNull()?.trim().orEmpty()
            val artistsArr = t["artists"]?.asArrOrNull()
            val artists = artistsArr?.mapNotNull { it.asObjOrNull()?.get("name")?.asStrOrNull()?.trim()?.takeIf { n -> n.isNotBlank() } }
                ?: emptyList()
            val artist = artists.joinToString(", ").ifBlank { "Неизвестный исполнитель" }
            val durationSec = ((t["durationMs"]?.asLongOrNull() ?: 0L) / 1000L).coerceAtLeast(0L)
            val available = t["available"]?.asBoolOrNull() ?: true
            val trackId = t["id"]?.asStrOrNull()?.takeIf { it.isNotBlank() }
            val albumName = t["albums"]?.asArrOrNull()?.firstOrNull()?.asObjOrNull()?.get("title")?.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }
            val rawCoverUri = t["coverUri"]?.asStrOrNull()
                ?: t["albums"]?.asArrOrNull()?.firstOrNull()?.asObjOrNull()?.get("coverUri")?.asStrOrNull()
            val coverUrl = normalizeYmCoverUrl(rawCoverUri)

            val status = when {
                title.isBlank() -> TrackStatus.METADATA_UNKNOWN
                available -> TrackStatus.AVAILABLE_ORIGINAL
                else -> TrackStatus.BLOCKED_NEEDS_HEAL
            }
            val stableId = trackId?.let { "${playlistId}_ym_$it" } ?: stableTrackId(playlistId, artist, title, i)
            if (!seenIds.add(stableId)) return@forEachIndexed

            items += TrackItem(
                id = stableId,
                playlistId = playlistId,
                artist = artist,
                title = title.ifBlank { "Удалённый трек #${i + 1}" },
                albumName = albumName,
                ymTrackId = trackId,
                durationSec = durationSec,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                originalAvailable = available && title.isNotBlank(),
                coverUrl = coverUrl,
                status = status
            )
        }
        return playlistName to items
    }

    fun parseVkScrapedJson(playlistId: String, jsonText: String, fallbackName: String = "ВК Музыка"): Pair<String, List<TrackItem>> {
        val parsed = json.parseToJsonElement(jsonText.trim())
        var name = fallbackName
        val array: JsonArray = when (parsed) {
            is JsonObject -> {
                name = parsed["name"]?.asStrOrNull()?.takeIf { it.isNotBlank() } ?: fallbackName
                parsed["tracks"]?.asArrOrNull() ?: JsonArray(emptyList())
            }
            is JsonArray -> parsed
            else -> JsonArray(emptyList())
        }

        val items = mutableListOf<TrackItem>()
        val seenIds = mutableSetOf<String>()
        array.forEachIndexed { i, el ->
            val obj = el.asObjOrNull() ?: return@forEachIndexed
            val artist = (obj["artist"]?.asStrOrNull() ?: obj["performer"]?.asStrOrNull()).orEmpty().trim()
            val title = obj["title"]?.asStrOrNull().orEmpty().trim()
            val durationSec = (obj["duration"]?.asLongOrNull()
                ?: obj["duration"]?.asDoubleOrNull()?.toLong()
                ?: 0L).coerceIn(0L, 24L * 3600L)
            val isBlocked = (obj["isBlocked"]?.asBoolOrNull() ?: false) || (obj["blocked"]?.asBoolOrNull() ?: false)
            val vkId = obj["id"]?.asStrOrNull().orEmpty().trim()
            val rawStream = (obj["directStreamUrl"]?.asStrOrNull() ?: obj["streamUrl"]?.asStrOrNull())
                ?.trim()
                ?.takeIf { AudioHealer.isAllowedVkStreamUrl(it) }
            val coverUrl = obj["coverUrl"]?.asStrOrNull()?.trim()
                ?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
            val stableId = vkId.takeIf { it.isNotBlank() }?.let { "${playlistId}_vk_$it" }
                ?: stableTrackId(playlistId, artist, title, i)
            if (!seenIds.add(stableId)) return@forEachIndexed

            val status = when {
                title.isBlank() && artist.isBlank() -> TrackStatus.METADATA_UNKNOWN
                isBlocked -> TrackStatus.BLOCKED_NEEDS_HEAL
                else -> TrackStatus.AVAILABLE_ORIGINAL
            }

            items += TrackItem(
                id = stableId,
                playlistId = playlistId,
                artist = artist.ifBlank { "Неизвестный исполнитель" },
                title = title.ifBlank { "Недоступный трек #${i + 1}" },
                durationSec = durationSec,
                sourcePlatform = SourcePlatform.VK,
                originalAvailable = (!isBlocked && (title.isNotBlank() || rawStream != null)),
                directStreamUrl = rawStream,
                coverUrl = coverUrl,
                status = status
            )
        }
        return name to items
    }

    fun parseYmWebViewJson(playlistId: String, jsonText: String, fallbackName: String = "Яндекс Музыка"): Pair<String, List<TrackItem>> {
        val parsed = json.parseToJsonElement(jsonText.trim())
        val obj = parsed.asObjOrNull()
        val resultObj = obj?.get("result")?.asObjOrNull()
        val playlistObj = obj?.get("playlist")?.asObjOrNull() ?: resultObj?.get("playlist")?.asObjOrNull()
        if (playlistObj != null && playlistObj["tracks"] != null) {
            val wrapped = JsonObject(mapOf("result" to playlistObj))
            return parseYandexPlaylistJson(playlistId, wrapped.toString())
        }
        if (resultObj != null && resultObj["tracks"] != null) {
            return parseYandexPlaylistJson(playlistId, jsonText)
        }
        val name = obj?.get("name")?.asStrOrNull()?.takeIf { it.isNotBlank() } ?: fallbackName
        val array = obj?.get("tracks")?.asArrOrNull() ?: JsonArray(emptyList())
        val items = mutableListOf<TrackItem>()
        val seenIds = mutableSetOf<String>()
        array.forEachIndexed { i, el ->
            val t = el.asObjOrNull() ?: return@forEachIndexed
            val title = t["title"]?.asStrOrNull()?.trim().orEmpty()
            val artist = t["artist"]?.asStrOrNull()?.trim().orEmpty()
            val durationSec = (t["duration"]?.asLongOrNull()
                ?: t["duration"]?.asDoubleOrNull()?.toLong()
                ?: ((t["durationMs"]?.asLongOrNull() ?: 0L) / 1000L)).coerceIn(0L, 24L * 3600L)
            val available = t["available"]?.asBoolOrNull() ?: !(t["isBlocked"]?.asBoolOrNull() ?: false)
            val ymId = t["id"]?.asStrOrNull()?.trim().orEmpty()
            val albumName = t["albumName"]?.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }
            val coverUrl = normalizeYmCoverUrl(t["coverUrl"]?.asStrOrNull() ?: t["coverUri"]?.asStrOrNull())
            val stableId = ymId.takeIf { it.isNotBlank() }?.let { "${playlistId}_ym_$it" }
                ?: stableTrackId(playlistId, artist, title, i)
            if (!seenIds.add(stableId)) return@forEachIndexed
            items += TrackItem(
                id = stableId,
                playlistId = playlistId,
                artist = artist.ifBlank { "Неизвестный исполнитель" },
                title = title.ifBlank { "Трек #${i + 1}" },
                albumName = albumName,
                ymTrackId = ymId.takeIf { it.isNotBlank() },
                durationSec = durationSec,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                originalAvailable = available && title.isNotBlank(),
                coverUrl = coverUrl,
                status = when {
                    title.isBlank() && artist.isBlank() -> TrackStatus.METADATA_UNKNOWN
                    available -> TrackStatus.AVAILABLE_ORIGINAL
                    else -> TrackStatus.BLOCKED_NEEDS_HEAL
                }
            )
        }
        return name to items
    }

    internal fun normalizeYmCoverUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        val replaced = trimmed.replace("%%", "400x400")
        val withScheme = when {
            replaced.startsWith("https://", ignoreCase = true) -> replaced
            replaced.startsWith("//") -> "https:$replaced"
            replaced.startsWith("http://", ignoreCase = true) -> return null
            else -> "https://$replaced"
        }
        return withScheme.takeIf { AudioHealer.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
    }

    fun splitArtistTitle(raw: String): Pair<String, String> {
        val cleaned = raw.trim()
        val separators = listOf(" — ", " – ", " - ")
        for (sep in separators) {
            val idx = cleaned.indexOf(sep)
            if (idx > 0) {
                return cleaned.substring(0, idx).trim() to cleaned.substring(idx + sep.length).trim()
            }
        }
        return "Неизвестный исполнитель" to cleaned
    }

    private fun buildItem(
        playlistId: String,
        idx: Int,
        artist: String,
        title: String,
        durationSec: Long,
        platform: SourcePlatform,
        available: Boolean
    ): TrackItem = TrackItem(
        id = stableTrackId(playlistId, artist, title, idx),
        playlistId = playlistId,
        artist = artist,
        title = title,
        durationSec = durationSec,
        sourcePlatform = platform,
        originalAvailable = available,
        status = if (available) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
    )
}

internal fun JsonElement.asObjOrNull(): JsonObject? = this as? JsonObject
internal fun JsonElement.asArrOrNull(): JsonArray? = this as? JsonArray
internal fun JsonElement.asStrOrNull(): String? = runCatching { this.jsonPrimitive.contentOrNull }.getOrNull()
internal fun JsonElement.asLongOrNull(): Long? = runCatching { this.jsonPrimitive.longOrNull }.getOrNull()
internal fun JsonElement.asDoubleOrNull(): Double? = runCatching { this.jsonPrimitive.doubleOrNull }.getOrNull()
internal fun JsonElement.asBoolOrNull(): Boolean? = runCatching { this.jsonPrimitive.booleanOrNull }.getOrNull()
