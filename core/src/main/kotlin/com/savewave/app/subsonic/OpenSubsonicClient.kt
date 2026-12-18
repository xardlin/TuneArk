package com.savewave.app.subsonic

import com.savewave.app.model.OpenSubsonicConfig
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.network.UrlSafety
import com.savewave.app.sync.LanSyncProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

data class SubsonicPlaylistSummary(
    val id: String,
    val name: String,
    val songCount: Int
)

/**
 * Pure-JVM OpenSubsonic / Navidrome REST client (API v1.16.1, salted MD5 token auth).
 */
class OpenSubsonicClient(
    baseClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val secureRandom = SecureRandom()
    private val httpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun ping(cfg: OpenSubsonicConfig, password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = executeEndpoint(cfg, password, "ping")
            val version = root["version"]?.jsonPrimitive?.contentOrNull ?: "1.16.1"
            val type = root["type"]?.jsonPrimitive?.contentOrNull ?: "OpenSubsonic"
            "$type (API $version)"
        }
    }

    suspend fun getPlaylists(cfg: OpenSubsonicConfig, password: String): Result<List<SubsonicPlaylistSummary>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = executeEndpoint(cfg, password, "getPlaylists")
                val arr = root["playlists"]?.jsonObject?.get("playlist")?.jsonArray ?: return@runCatching emptyList()
                arr.mapNotNull { el ->
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Subsonic"
                    val count = obj["songCount"]?.jsonPrimitive?.intOrNull ?: 0
                    SubsonicPlaylistSummary(id, name, count)
                }
            }
        }

    suspend fun getPlaylistTracks(
        cfg: OpenSubsonicConfig,
        password: String,
        playlistId: String
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val root = executeEndpoint(cfg, password, "getPlaylist", mapOf("id" to playlistId))
            val pl = root["playlist"]?.jsonObject ?: error("Ответ не содержит playlist")
            val name = pl["name"]?.jsonPrimitive?.contentOrNull ?: "Subsonic"
            val entries = pl["entry"]?.jsonArray.orEmpty()
            val localPid = "sub_${playlistId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_")}"
            val tracks = entries.mapNotNull { el -> parseSong(el.jsonObject, localPid, cfg, password) }
            PlaylistEntry(
                id = localPid,
                name = name,
                sourcePlatform = SourcePlatform.OPENSUBSONIC,
                sourceUrl = cfg.serverUrl.trim()
            ) to tracks
        }
    }

    suspend fun searchTracks(
        cfg: OpenSubsonicConfig,
        password: String,
        query: String,
        count: Int = 30
    ): Result<List<TrackItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val root = executeEndpoint(
                cfg,
                password,
                "search3",
                mapOf(
                    "query" to query.trim(),
                    "songCount" to count.coerceIn(1, 100).toString(),
                    "albumCount" to "0",
                    "artistCount" to "0"
                )
            )
            val songs = root["searchResult3"]?.jsonObject?.get("song")?.jsonArray.orEmpty()
            songs.mapNotNull { el -> parseSong(el.jsonObject, "sub_search", cfg, password) }
        }
    }

    suspend fun star(cfg: OpenSubsonicConfig, password: String, songId: String, unstar: Boolean = false): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                executeEndpoint(cfg, password, if (unstar) "unstar" else "star", mapOf("id" to songId))
                Unit
            }
        }

    suspend fun scrobble(
        cfg: OpenSubsonicConfig,
        password: String,
        songId: String,
        submission: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            executeEndpoint(
                cfg,
                password,
                "scrobble",
                mapOf("id" to songId, "submission" to submission.toString())
            )
            Unit
        }
    }

    fun buildStreamUrl(cfg: OpenSubsonicConfig, password: String, songId: String): String =
        buildSignedUrl(cfg, password, "stream", mapOf("id" to songId)).toString()

    fun buildCoverArtUrl(cfg: OpenSubsonicConfig, password: String, coverArtId: String, size: Int = 400): String =
        buildSignedUrl(cfg, password, "getCoverArt", mapOf("id" to coverArtId, "size" to size.toString())).toString()

    private fun parseSong(
        obj: JsonObject,
        playlistId: String,
        cfg: OpenSubsonicConfig,
        password: String
    ): TrackItem? {
        val songId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isBlank()) return null
        val artist = obj["artist"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown"
        val album = obj["album"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        val durSec = obj["duration"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
        val coverId = obj["coverArt"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val coverUrl = coverId?.let { buildCoverArtUrl(cfg, password, it) }
        val streamUrl = buildStreamUrl(cfg, password, songId)
        val suffix = obj["suffix"]?.jsonPrimitive?.contentOrNull?.lowercase()
        return TrackItem(
            id = "sub_${songId.replace(Regex("""[^A-Za-z0-9_\-]"""), "_")}",
            playlistId = playlistId,
            artist = artist,
            title = title,
            albumName = album,
            durationSec = durSec,
            sourcePlatform = SourcePlatform.OPENSUBSONIC,
            originalAvailable = true,
            directStreamUrl = streamUrl,
            coverUrl = coverUrl,
            status = TrackStatus.AVAILABLE_ORIGINAL,
            healedSource = "Subsonic",
            healedUrl = streamUrl,
            localExt = suffix
        )
    }

    private fun executeEndpoint(
        cfg: OpenSubsonicConfig,
        password: String,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): JsonObject {
        val url = buildSignedUrl(cfg, password, endpoint, extraParams)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TuneArk/1.0")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("OpenSubsonic HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val subResp = root["subsonic-response"]?.jsonObject ?: error("Некорректный ответ OpenSubsonic")
            val status = subResp["status"]?.jsonPrimitive?.contentOrNull
            if (!status.equals("ok", ignoreCase = true)) {
                val errObj = subResp["error"]?.jsonObject
                val code = errObj?.get("code")?.jsonPrimitive?.intOrNull ?: 0
                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: "Ошибка OpenSubsonic"
                error("$msg (код $code)")
            }
            return subResp
        }
    }

    fun buildSignedUrl(
        cfg: OpenSubsonicConfig,
        password: String,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): HttpUrl {
        val base = validateBaseUrl(cfg.serverUrl)
        val user = cfg.username.trim()
        require(user.isNotBlank()) { "Укажите имя пользователя OpenSubsonic" }
        val salt = ByteArray(6).also { secureRandom.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val token = md5Hex(password + salt)
        val builder = base.newBuilder()
            .addPathSegment("rest")
            .addPathSegment("$endpoint.view")
            .addQueryParameter("u", user)
            .addQueryParameter("t", token)
            .addQueryParameter("s", salt)
            .addQueryParameter("v", API_VERSION)
            .addQueryParameter("c", CLIENT_NAME)
            .addQueryParameter("f", "json")
        extraParams.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build()
    }

    companion object {
        const val API_VERSION = "1.16.1"
        const val CLIENT_NAME = "TuneArk"

        fun isAllowedServerUrl(raw: String): Boolean = runCatching {
            validateBaseUrl(raw)
            true
        }.getOrDefault(false)

        fun validateBaseUrl(raw: String): HttpUrl {
            val trimmed = raw.trim().trimEnd('/')
            val parsed = trimmed.toHttpUrlOrNull() ?: error("Некорректный URL сервера")
            require(parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.fragment == null) {
                "Учётные данные в URL запрещены"
            }
            val host = parsed.host.lowercase()
            val isLanOrLocal = host == "localhost" || host == "127.0.0.1" || host.endsWith(".local") || LanSyncProtocol.isLanIpv4(host)
            if (parsed.isHttps) {
                if (!isLanOrLocal) {
                    val isIpLiteral = Regex("""^(\d{1,3}\.){3}\d{1,3}$|.*:.*""").matches(host)
                    require(!isIpLiteral && host.contains('.')) { "Укажите доменное имя сервера" }
                }
                return parsed
            }
            require(isLanOrLocal) { "Для удалённых серверов обязателен HTTPS (HTTP разрешён только в локальной сети)" }
            return parsed
        }

        fun md5Hex(raw: String): String =
            MessageDigest.getInstance("MD5")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
