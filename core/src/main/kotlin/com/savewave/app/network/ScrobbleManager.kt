package com.savewave.app.network

import com.savewave.app.model.PendingScrobbleEvent
import com.savewave.app.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ScrobbleFlushResult(
    val sentListenBrainz: Int = 0,
    val sentLastFm: Int = 0,
    val remaining: Int = 0,
    val error: String? = null
)

/**
 * Offline-first scrobbler for ListenBrainz (Token API) and Last.fm (track.scrobble signed POST).
 * Persists pending events in TrackStore and respects Last.fm rate limits + ListenBrainz TTL.
 */
class ScrobbleManager(
    private val store: ScrobbleStore,
    private val baseClient: OkHttpClient,
    private val clock: Clock = Clock.System
) {
    private val flushMutex = Mutex()
    private val httpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun enqueueTrackScrobble(artist: String, title: String, album: String?, durationSec: Long) {
        val cfg = store.state.value.scrobble
        if (!cfg.listenBrainzEnabled && !cfg.lastFmEnabled) return
        val cleanArtist = artist.trim()
        val cleanTitle = title.trim()
        if (cleanArtist.isBlank() || cleanTitle.isBlank()) return
        val nowSec = clock.nowMs() / 1000L
        val evt = PendingScrobbleEvent(
            id = UUID.randomUUID().toString(),
            artist = cleanArtist,
            title = cleanTitle,
            album = album?.trim()?.takeIf { it.isNotBlank() },
            durationSec = durationSec.coerceAtLeast(0L),
            listenedAtSec = nowSec,
            sentListenBrainz = !cfg.listenBrainzEnabled,
            sentLastFm = !cfg.lastFmEnabled
        )
        store.enqueuePendingScrobble(evt)
    }

    suspend fun flushQueue(): ScrobbleFlushResult = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            val st = store.state.value
            val cfg = st.scrobble
            val queue = st.pendingScrobbles
            if (queue.isEmpty()) return@withContext ScrobbleFlushResult()

            val lbToken = store.getListenBrainzToken()
            val lfmKey = store.getLastFmApiKey()
            val lfmSecret = store.getLastFmApiSecret()
            val lfmSession = store.getLastFmSessionKey()

            val nowSec = clock.nowMs() / 1000L
            val lbTtlCutoff = nowSec - 7L * 86_400L

            var lbSent = 0
            var lfmSent = 0
            var lastError: String? = null
            val lbSentIds = HashSet<String>()
            val lfmSentIds = HashSet<String>()

            // 1) ListenBrainz batch submit (max 50 per request)
            if (cfg.listenBrainzEnabled && lbToken.isNotBlank()) {
                val pendingLb = queue.filter { !it.sentListenBrainz && it.listenedAtSec >= lbTtlCutoff }.take(50)
                if (pendingLb.isNotEmpty()) {
                    val payload = buildListenBrainzImportPayload(pendingLb)
                    val req = Request.Builder()
                        .url("https://api.listenbrainz.org/1/submit-listens")
                        .header("Authorization", "Token $lbToken")
                        .header("User-Agent", "TuneArk/0.6")
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                    runCatching {
                        httpClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                pendingLb.forEach { ev ->
                                    lbSentIds += ev.id
                                    lbSent++
                                }
                            } else {
                                lastError = "ListenBrainz HTTP ${resp.code}"
                            }
                        }
                    }.onFailure { lastError = "ListenBrainz: ${it.message}" }
                }
            }

            // 2) Last.fm rate-limited submit (up to 10 per flush, 250ms spacing)
            if (cfg.lastFmEnabled && lfmKey.isNotBlank() && lfmSecret.isNotBlank() && lfmSession.isNotBlank()) {
                val pendingLfm = queue.filter { !it.sentLastFm }.take(10)
                for (ev in pendingLfm) {
                    val params = linkedMapOf(
                        "method" to "track.scrobble",
                        "api_key" to lfmKey,
                        "sk" to lfmSession,
                        "artist" to ev.artist,
                        "track" to ev.title,
                        "timestamp" to ev.listenedAtSec.toString()
                    )
                    if (!ev.album.isNullOrBlank()) params["album"] = ev.album
                    if (ev.durationSec > 0L) params["duration"] = ev.durationSec.toString()
                    val sig = computeLastFmSignature(params, lfmSecret)

                    val form = FormBody.Builder()
                    params.forEach { (k, v) -> form.add(k, v) }
                    form.add("api_sig", sig)
                    form.add("format", "json")

                    val req = Request.Builder()
                        .url("https://ws.audioscrobbler.com/2.0/")
                        .header("User-Agent", "TuneArk/0.6")
                        .post(form.build())
                        .build()
                    var hitRateLimit = false
                    var stopAuthError = false
                    runCatching {
                        httpClient.newCall(req).execute().use { resp ->
                            val bodyStr = resp.body?.string().orEmpty()
                            val lfmError = parseLastFmErrorCode(bodyStr)
                            if (resp.isSuccessful && lfmError == null) {
                                lfmSentIds += ev.id
                                lfmSent++
                            } else if (resp.code == 429 || lfmError == 29 || lfmError == 16) {
                                hitRateLimit = true
                                lastError = "Last.fm rate limit (${lfmError ?: 429})"
                            } else if (lfmError in setOf(4, 9, 10, 26)) {
                                stopAuthError = true
                                lastError = "Last.fm auth error ($lfmError)"
                            } else {
                                lastError = "Last.fm ${lfmError?.let { "error $it" } ?: "HTTP ${resp.code}"}"
                            }
                        }
                    }.onFailure { lastError = "Last.fm: ${it.message}" }
                    if (stopAuthError) break
                    if (hitRateLimit) {
                        delay(2000L)
                        break
                    }
                    delay(250L)
                }
            }

            val remainingCount = store.applyScrobbleFlushResults(
                lbSentIds = lbSentIds,
                lfmSentIds = lfmSentIds,
                lbTtlCutoffSec = lbTtlCutoff,
                listenBrainzEnabled = cfg.listenBrainzEnabled,
                lastFmEnabled = cfg.lastFmEnabled
            )
            ScrobbleFlushResult(lbSent, lfmSent, remainingCount, lastError)
        }
    }

    companion object {
        fun parseLastFmErrorCode(rawJson: String): Int? {
            if (rawJson.isBlank()) return null
            return runCatching {
                Json.parseToJsonElement(rawJson).jsonObject["error"]?.jsonPrimitive?.intOrNull
            }.getOrNull()
        }

        fun buildListenBrainzImportPayload(events: List<PendingScrobbleEvent>): String {
            val root = buildJsonObject {
                put("listen_type", if (events.size == 1) "single" else "import")
                put("payload", buildJsonArray {
                    for (ev in events) {
                        add(buildJsonObject {
                            put("listened_at", ev.listenedAtSec)
                            put("track_metadata", buildJsonObject {
                                put("artist_name", ev.artist)
                                put("track_name", ev.title)
                                if (!ev.album.isNullOrBlank()) put("release_name", ev.album)
                                put("additional_info", buildJsonObject {
                                    put("media_player", "TuneArk")
                                    if (ev.durationSec > 0L) put("duration_ms", ev.durationSec * 1000L)
                                })
                            })
                        })
                    }
                })
            }
            return Json.encodeToString(JsonObject.serializer(), root)
        }

        fun computeLastFmSignature(params: Map<String, String>, apiSecret: String): String {
            val sorted = TreeMap<String, String>(params)
            val sb = StringBuilder()
            for ((k, v) in sorted) {
                if (k == "format" || k == "callback") continue
                sb.append(k).append(v)
            }
            sb.append(apiSecret)
            val digest = MessageDigest.getInstance("MD5").digest(sb.toString().toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
