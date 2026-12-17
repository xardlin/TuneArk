package com.savewave.app.station

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlin.math.max
import kotlin.math.round

data class QuasarSpeaker(
    val deviceId: String,
    val name: String,
    val platform: String,
    val type: String = ""
)

data class DiscoveredStation(
    val deviceId: String,
    val name: String,
    val platform: String,
    val lanIp: String,
    val port: Int = 1961,
    val pinMismatch: Boolean = false
) {
    val supportsBluetoothSink: Boolean
        get() = StationProtocol.supportsClassicBluetooth(platform)
}

data class StationPlayerState(
    val status: String = "idle",
    val progressSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val title: String = "",
    val artist: String = "",
    val externalId: String = "",
    val volume: Double = 0.4,
    val aliceState: String = "IDLE",
    val rawError: String? = null
)

object StationProtocol {

    private val json = Json { ignoreUnknownKeys = true }
    private val NATIVE_EXTS = setOf("mp3", "m4a", "mp4", "aac", "flac", "wav")

    fun isStationNativeFormat(ext: String?): Boolean {
        val clean = ext?.trim()?.lowercase()?.removePrefix(".") ?: return false
        return clean in NATIVE_EXTS
    }

    fun supportsClassicBluetooth(platform: String): Boolean {
        val p = platform.trim().lowercase()
        return p.isNotBlank() && p != "yandexmicro"
    }

    fun monotonicSentTime(nowMs: Long, lastSentTimeMs: Long): Long =
        max(nowMs, lastSentTimeMs + 1L)

    fun encodeExternalCommandProtobuf(commandName: String, jsonPayload: String?): ByteArray {
        val out = ByteArrayOutputStream()
        writeStringField(out, 1, commandName)
        if (!jsonPayload.isNullOrBlank()) {
            writeStringField(out, 2, jsonPayload)
        }
        return out.toByteArray()
    }

    private fun writeStringField(out: ByteArrayOutputStream, tag: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeVarint(out, (tag shl 3) or 2)
        writeVarint(out, bytes.size)
        out.write(bytes)
    }

    private fun writeVarint(out: ByteArrayOutputStream, vInitial: Int) {
        var v = vInitial
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }

    fun buildEnvelope(
        conversationToken: String,
        requestId: String = UUID.randomUUID().toString(),
        sentTimeMs: Long,
        payloadJsonObj: JsonObject
    ): String = buildJsonObject {
        put("conversationToken", conversationToken)
        put("id", requestId)
        put("sentTime", sentTimeMs)
        put("payload", payloadJsonObj)
    }.toString()

    fun buildAudioPlayPayload(
        streamUrl: String,
        ext: String,
        streamId: String,
        title: String,
        artist: String,
        coverUrl: String? = null
    ): JsonObject {
        val hls = ext.equals("m3u8", ignoreCase = true)
        val inner = buildJsonObject {
            put("stream", buildJsonObject {
                put("url", streamUrl)
                put("format", if (hls) "HLS" else "MP3")
                put("type", if (hls) "FmRadio" else "Track")
                if (streamId.isNotBlank()) put("id", streamId)
            })
            put("metadata", buildJsonObject {
                if (title.isNotBlank()) put("title", title)
                if (artist.isNotBlank()) put("subtitle", artist)
                if (!coverUrl.isNullOrBlank() && coverUrl.startsWith("https://")) {
                    put("art_image_url", coverUrl)
                }
            })
        }
        val protoBytes = encodeExternalCommandProtobuf("audio_play", inner.toString())
        val b64 = Base64.getEncoder().encodeToString(protoBytes)
        return buildJsonObject {
            put("command", "externalCommandBypass")
            put("data", b64)
        }
    }

    fun buildControlPayload(command: String): JsonObject = buildJsonObject {
        put("command", command)
    }

    fun buildSetVolumePayload(volume01: Double): JsonObject = buildJsonObject {
        put("command", "setVolume")
        val clamped = (round(volume01.coerceIn(0.0, 1.0) * 10.0) / 10.0)
        put("volume", clamped)
    }

    fun buildRewindPayload(positionSec: Long): JsonObject = buildJsonObject {
        put("command", "rewind")
        put("position", positionSec.coerceAtLeast(0L))
    }

    fun buildSendTextPayload(text: String): JsonObject = buildJsonObject {
        put("command", "sendText")
        put("text", text)
    }

    fun buildPlayMusicPayload(ymTrackId: String): JsonObject = buildJsonObject {
        put("command", "playMusic")
        put("type", "track")
        put("id", ymTrackId)
    }

    fun parseDeviceListJson(rawJson: String): List<QuasarSpeaker> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["devices"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return emptyList()
        val out = mutableListOf<QuasarSpeaker>()
        for (el in arr) {
            val d = runCatching { el.jsonObject }.getOrNull() ?: continue
            val id = d["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val name = d["name"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { "Яндекс Станция" } ?: "Яндекс Станция"
            val platform = d["platform"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val type = d["type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isNotBlank() && (platform.isNotBlank() || type.contains("smart_speaker"))) {
                out += QuasarSpeaker(id, name, platform, type)
            }
        }
        return out
    }

    fun parseGlagolTokenJson(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        if (root["status"]?.jsonPrimitive?.contentOrNull != "ok") return null
        return root["token"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
    }

    fun parseStationStateMessage(rawJson: String): Pair<StationPlayerState?, Boolean> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null to false
        val statusStr = root["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val errorCode = root["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (statusStr.equals("AUTH_TOKEN_INVALID", ignoreCase = true) ||
            errorCode.equals("AUTH_TOKEN_INVALID", ignoreCase = true)
        ) {
            return null to true
        }
        val stateObj = root["state"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return null to false
        val ps = stateObj["playerState"]?.let { runCatching { it.jsonObject }.getOrNull() }
        val playingFlag = stateObj["playing"]?.jsonPrimitive?.booleanOrNull
        val pStatus = ps?.get("status")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: when (playingFlag) {
                true -> "playing"
                false -> "idle"
                null -> "idle"
            }
        val extra = ps?.get("extra")?.let { runCatching { it.jsonObject }.getOrNull() }
        return StationPlayerState(
            status = pStatus.lowercase(),
            progressSec = ps?.get("progress")?.jsonPrimitive?.doubleOrNull?.takeIf { !it.isNaN() } ?: 0.0,
            durationSec = ps?.get("duration")?.jsonPrimitive?.doubleOrNull?.takeIf { !it.isNaN() } ?: 0.0,
            title = ps?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { extra?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty() },
            artist = ps?.get("subtitle")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { extra?.get("artist")?.jsonPrimitive?.contentOrNull.orEmpty() },
            externalId = ps?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { ps?.get("entity_id")?.jsonPrimitive?.contentOrNull.orEmpty() },
            volume = stateObj["volume"]?.jsonPrimitive?.doubleOrNull?.takeIf { !it.isNaN() }
                ?: ps?.get("volume")?.jsonPrimitive?.doubleOrNull?.takeIf { !it.isNaN() } ?: 0.4,
            aliceState = stateObj["aliceState"]?.jsonPrimitive?.contentOrNull ?: "IDLE",
            rawError = errorCode.takeIf { it.isNotBlank() }
        ) to false
    }
}
