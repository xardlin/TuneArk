package com.savewave.app.recognize

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import io.github.hitenpatel.songprint.Pcm
import io.github.hitenpatel.songprint.SignatureGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

data class RecordedAudioSignature(
    val signatureBytes: ByteArray,
    val sampleCount16k: Int
)

data class ShazamMatchResult(
    val title: String,
    val artist: String,
    val coverUrl: String? = null
)

class ShazamRecognizer(private val client: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val shazamClient by lazy {
        client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    @SuppressLint("MissingPermission")
    suspend fun captureSignatureFromMic(
        context: Context,
        durationSec: Int = 8,
        onProgress: (Float) -> Unit
    ): RecordedAudioSignature = withContext(Dispatchers.IO) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        require(granted) { "Нет доступа к микрофону" }

        val targetRates = intArrayOf(16_000, 44_100)
        var recorder: AudioRecord? = null
        var chosenRate = 16_000
        var minBuf = 0

        for (rate in targetRates) {
            val mb = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (mb <= 0) continue
            val rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(mb * 2, rate * 2)
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                recorder = rec
                chosenRate = rate
                minBuf = mb
                break
            } else {
                runCatching { rec?.release() }
            }
        }
        val activeRec = recorder ?: error("Не удалось запустить микрофон")

        try {
            val totalSamples = chosenRate * durationSec.coerceIn(5, 12)
            val collected = ShortArray(totalSamples)
            val chunk = ShortArray((minBuf / 2).coerceIn(1024, 4096))
            var offset = 0
            var energySum = 0.0

            activeRec.startRecording()
            val deadlineMs = System.currentTimeMillis() + (durationSec.coerceIn(5, 12) + 5) * 1000L
            while (offset < totalSamples) {
                currentCoroutineContext().ensureActive()
                val toRead = minOf(chunk.size, totalSamples - offset)
                val read = activeRec.read(chunk, 0, toRead, AudioRecord.READ_NON_BLOCKING)
                if (read < 0) error("Ошибка чтения микрофона ($read)")
                if (read == 0) {
                    if (System.currentTimeMillis() > deadlineMs) {
                        error("Таймаут записи микрофона")
                    }
                    delay(20L)
                    continue
                }
                System.arraycopy(chunk, 0, collected, offset, read)
                for (i in 0 until read) {
                    val s = chunk[i].toDouble()
                    energySum += s * s
                }
                offset += read
                onProgress((offset.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f))
            }
            val rms = if (offset > 0) sqrt(energySum / offset) else 0.0
            require(rms >= 25.0) { "Слишком тихо — не слышно музыку, поднесите ближе" }

            val captured = if (offset == collected.size) collected else collected.copyOf(offset)
            val mono16k = if (chosenRate == 16_000) {
                captured
            } else {
                Pcm.resampleToMono16k(captured, chosenRate, 1)
            }
            val signature = SignatureGenerator().generateSignature(mono16k)
            RecordedAudioSignature(signatureBytes = signature, sampleCount16k = mono16k.size)
        } finally {
            runCatching { activeRec.stop() }
            runCatching { activeRec.release() }
        }
    }

    suspend fun recognizeSignature(recorded: RecordedAudioSignature): Result<ShazamMatchResult?> =
        withContext(Dispatchers.IO) {
            try {
                val uuid1 = UUID.randomUUID().toString().uppercase()
                val uuid2 = UUID.randomUUID().toString().uppercase()
                val url = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$uuid1/$uuid2" +
                    "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"
                val sigB64 = Base64.getEncoder().encodeToString(recorded.signatureBytes)
                val sampleMs = (recorded.sampleCount16k.toDouble() / SignatureGenerator.SAMPLE_RATE * 1000.0).toInt()
                val payload = """
                    {
                      "signature": {
                        "uri": "data:audio/vnd.shazam.sig;base64,$sigB64",
                        "samplems": $sampleMs
                      },
                      "timestamp": ${System.currentTimeMillis()},
                      "context": {},
                      "geolocation": {}
                    }
                """.trimIndent()
                val req = Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Content-Language", "en_US")
                    .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14)")
                    .build()
                val body = shazamClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Shazam HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                currentCoroutineContext().ensureActive()
                Result.success(parseResponse(body))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    fun parseResponse(rawJson: String): ShazamMatchResult? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val track = root["track"] as? kotlinx.serialization.json.JsonObject ?: return null
            val title = track["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val artist = track["subtitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isBlank()) return null
            val images = track["images"] as? kotlinx.serialization.json.JsonObject
            val cover = (images?.get("coverarthq")?.jsonPrimitive?.contentOrNull
                ?: images?.get("coverart")?.jsonPrimitive?.contentOrNull)
                ?.trim()
                ?.takeIf { it.startsWith("https://") }
            ShazamMatchResult(
                title = title,
                artist = artist.ifBlank { "Неизвестный артист" },
                coverUrl = cover
            )
        }.getOrNull()
    }
}
