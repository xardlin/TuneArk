package com.savewave.app.importer

import com.savewave.app.model.AudioQualityMode
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.network.UrlSafety
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class YmDirectStream(
    val url: String,
    val ext: String,
    val bitrateKbps: Int
)

class YandexMusicImporter(private val client: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val apiClient = client.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
    private val userKindRe = Regex("""music\.yandex\.(?:ru|com|by|kz)/users/([^/?#]+)/playlists/(\d+)""")
    private val uuidRe = Regex("""music\.yandex\.(?:ru|com|by|kz)/playlists/([A-Za-z0-9.\-_]+)""")
    private val albumTrackRe = Regex("""music\.yandex\.(?:ru|com|by|kz)/album/\d+/track/(\d+)""")
    private val albumRe = Regex("""music\.yandex\.(?:ru|com|by|kz)/album/(\d+)(?:$|[/?#])""")

    suspend fun importFromUrlOrLikes(
        rawUrl: String,
        oauthToken: String = ""
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawUrl.trim()
            val playlistId = "ym_" + UUID.randomUUID().toString().take(8)

            val apiUrl = when {
                trimmed.equals("likes", ignoreCase = true) -> {
                    require(oauthToken.isNotBlank()) { "Для загрузки «Мне нравится» нужен токен ЯМ (или вставьте ссылку на публичный плейлист)." }
                    val uid = fetchAccountUid(oauthToken)
                    "https://api.music.yandex.net/users/$uid/playlists/3"
                }
                userKindRe.containsMatchIn(trimmed) -> {
                    val m = userKindRe.find(trimmed)!!
                    "https://api.music.yandex.net/users/${m.groupValues[1]}/playlists/${m.groupValues[2]}"
                }
                uuidRe.containsMatchIn(trimmed) -> {
                    val m = uuidRe.find(trimmed)!!
                    "https://api.music.yandex.net/playlist/${m.groupValues[1]}"
                }
                albumTrackRe.containsMatchIn(trimmed) -> {
                    val m = albumTrackRe.find(trimmed)!!
                    "https://api.music.yandex.net/tracks/${m.groupValues[1]}"
                }
                albumRe.containsMatchIn(trimmed) -> {
                    val m = albumRe.find(trimmed)!!
                    "https://api.music.yandex.net/albums/${m.groupValues[1]}/with-tracks"
                }
                else -> error("Неверная ссылка Яндекс Музыки (поддерживаются плейлисты, альбомы, треки и «likes»).")
            }

            val reqBuilder = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/json")
                .header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
                .header("User-Agent", "Yandex-Music-API")
            if (oauthToken.isNotBlank()) {
                reqBuilder.header("Authorization", "OAuth $oauthToken")
            }

            val body = apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("Яндекс Музыка ответила HTTP ${resp.code}. Проверьте, что плейлист публичный или добавьте токен.")
                }
                resp.body?.string().orEmpty()
            }

            val parsedBody = normalizeTrackOrAlbumEnvelope(body)
            val (name, tracks) = PlaylistParsers.parseYandexPlaylistJson(playlistId, parsedBody)
            require(tracks.isNotEmpty()) { "В плейлисте Яндекс Музыки не найдено ни одного трека." }

            val entry = PlaylistEntry(
                id = playlistId,
                name = name,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                sourceUrl = trimmed
            )
            entry to tracks
        }
    }

    suspend fun hydrateTrackIds(
        playlistId: String,
        trackIds: List<String>,
        playlistName: String = "Яндекс Музыка"
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        val cleanIds = trackIds.map { it.trim().substringBefore(':') }
            .filter { it.isNotBlank() && it.all { ch -> ch.isDigit() } }
            .distinct()
            .take(2500)
        if (cleanIds.isEmpty()) return@withContext emptyList()
        val out = mutableListOf<TrackItem>()
        for (chunk in cleanIds.chunked(100)) {
            currentCoroutineContext().ensureActive()
            val bodyForm = FormBody.Builder()
                .add("track-ids", chunk.joinToString(","))
                .build()
            val req = Request.Builder()
                .url("https://api.music.yandex.net/tracks")
                .post(bodyForm)
                .header("Accept", "application/json")
                .header("X-Yandex-Music-Client", "YandexMusicWebNext/1.0.0")
                .header("Origin", "https://music.yandex.ru")
                .build()
            val parsed = try {
                val raw = apiClient.newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.string() else null }
                    ?: continue
                val normalized = normalizeTrackOrAlbumEnvelope(raw)
                PlaylistParsers.parseYandexPlaylistJson(playlistId, normalized).second
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            out += parsed
        }
        out.distinctBy { it.ymTrackId ?: it.id }
    }

    private fun fetchAccountUid(oauthToken: String): String {
        val req = Request.Builder()
            .url("https://api.music.yandex.net/account/status")
            .header("Authorization", "OAuth $oauthToken")
            .header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
            .build()
        val body = apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Не удалось проверить токен ЯМ (HTTP ${resp.code})")
            resp.body?.string().orEmpty()
        }
        val uid = json.parseToJsonElement(body).jsonObject["result"]
            ?.asObjOrNull()?.get("account")
            ?.asObjOrNull()?.get("uid")
            ?.asLongOrNull() ?: 0L
        require(uid > 0L) { "Не удалось определить uid аккаунта ЯМ." }
        return uid.toString()
    }

    private fun normalizeTrackOrAlbumEnvelope(rawBody: String): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return rawBody
        val res = root["result"] ?: return rawBody
        if (res is JsonArray) {
            val firstTitle = res.firstOrNull()?.asObjOrNull()?.get("title")?.asStrOrNull()?.takeIf { it.isNotBlank() }
                ?: "Яндекс Музыка"
            return JsonObject(mapOf("result" to JsonObject(mapOf("title" to JsonPrimitive(firstTitle), "tracks" to res)))).toString()
        }
        val resObj = res.asObjOrNull() ?: return rawBody
        val volumes = resObj["volumes"]?.asArrOrNull() ?: return rawBody
        val flattened = volumes.flatMap { it.asArrOrNull().orEmpty() }
        val albumTitle = resObj["title"]?.asStrOrNull()?.takeIf { it.isNotBlank() } ?: "Яндекс Альбом"
        return JsonObject(
            mapOf("result" to JsonObject(mapOf("title" to JsonPrimitive(albumTitle), "tracks" to JsonArray(flattened))))
        ).toString()
    }

    suspend fun resolveDirectStream(
        ymTrackId: String,
        oauthToken: String,
        cookieHeader: String,
        qualityMode: AudioQualityMode
    ): YmDirectStream? = withContext(Dispatchers.IO) {
        val cleanId = ymTrackId.trim().substringBefore(':')
        if (cleanId.isBlank() || !cleanId.all { it.isDigit() }) return@withContext null
        currentCoroutineContext().ensureActive()

        if (oauthToken.isNotBlank()) {
            if (qualityMode == AudioQualityMode.MAX_QUALITY) {
                fetchGetFileInfo(cleanId, oauthToken)?.let { return@withContext it }
            }
            fetchLegacyDownloadInfo(cleanId, oauthToken, qualityMode)?.let { return@withContext it }
        }
        if (cookieHeader.isNotBlank()) {
            fetchWebSessionStream(cleanId, cookieHeader, qualityMode)?.let { return@withContext it }
        }
        null
    }

    private fun fetchGetFileInfo(trackId: String, oauthToken: String): YmDirectStream? {
        val ts = System.currentTimeMillis() / 1000L
        val quality = "lossless"
        val codecs = "flac,aac,he-aac,mp3"
        val transports = "raw"
        val sign = signGetFileInfo(ts, trackId, quality, codecs, transports) ?: return null
        val url = "https://api.music.yandex.net/get-file-info".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("ts", ts.toString())
            .addQueryParameter("trackId", trackId)
            .addQueryParameter("quality", quality)
            .addQueryParameter("codecs", codecs)
            .addQueryParameter("transports", transports)
            .addQueryParameter("sign", sign)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "OAuth $oauthToken")
            .header("X-Yandex-Music-Client", "YandexMusicDesktopAppWindows/5.13.2")
            .build()
        val body = runCatching {
            apiClient.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.string()
                else {
                    DiagnosticsLog.record("YM_STREAM", "get-file-info track=$trackId HTTP ${r.code}")
                    null
                }
            }
        }.onFailure { err ->
            DiagnosticsLog.record("YM_STREAM", "get-file-info track=$trackId fail: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrNull() ?: return null
        val info = runCatching {
            json.parseToJsonElement(body).jsonObject["result"]?.asObjOrNull()?.get("downloadInfo")?.asObjOrNull()
        }.getOrNull() ?: return null
        val directUrl = info["url"]?.asStrOrNull()
            ?: info["urls"]?.asArrOrNull()?.firstOrNull()?.asStrOrNull()
            ?: return null
        if (!UrlSafety.isSafePublicHttpsUrl(directUrl, vkHostsOnly = false)) return null
        val codec = info["codec"]?.asStrOrNull()?.lowercase().orEmpty()
        val ext = when {
            codec.contains("flac") -> "flac"
            codec.contains("aac") -> "m4a"
            else -> "mp3"
        }
        val bitrate = (info["bitrate"]?.asLongOrNull() ?: info["bitrateInKbps"]?.asLongOrNull() ?: 320L).toInt()
        return YmDirectStream(directUrl, ext, bitrate)
    }

    private fun fetchLegacyDownloadInfo(trackId: String, oauthToken: String, qualityMode: AudioQualityMode): YmDirectStream? {
        val req = Request.Builder()
            .url("https://api.music.yandex.net/tracks/$trackId/download-info")
            .header("Authorization", "OAuth $oauthToken")
            .header("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
            .build()
        val body = runCatching {
            apiClient.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.string()
                else {
                    DiagnosticsLog.record("YM_STREAM", "download-info track=$trackId HTTP ${r.code}")
                    null
                }
            }
        }.onFailure { err ->
            DiagnosticsLog.record("YM_STREAM", "download-info track=$trackId fail: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrNull() ?: return null
        val arr = runCatching { json.parseToJsonElement(body).jsonObject["result"]?.asArrOrNull() }.getOrNull()
            ?: return null
        val picked = arr.mapNotNull { it.asObjOrNull() }
            .filter { !(it["preview"]?.asBoolOrNull() ?: false) }
            .sortedWith(
                compareByDescending<JsonObject> { obj ->
                    val kbps = obj["bitrateInKbps"]?.asLongOrNull() ?: 0L
                    val codec = obj["codec"]?.asStrOrNull()?.lowercase().orEmpty()
                    when (qualityMode) {
                        AudioQualityMode.DATA_SAVER -> if (kbps <= 128L) 1000L + kbps else -kbps
                        AudioQualityMode.COMPATIBLE -> (if (codec == "mp3") 1000L else 500L) + kbps
                        AudioQualityMode.MAX_QUALITY -> kbps * 10L + if (codec == "aac") 5L else 0L
                    }
                }
            )
            .firstOrNull() ?: return null
        val infoUrl = picked["downloadInfoUrl"]?.asStrOrNull() ?: return null
        if (!UrlSafety.isSafePublicHttpsUrl(infoUrl, vkHostsOnly = false)) return null
        val resolvedUrl = resolveDownloadInfoJsonOrXml(infoUrl, headers = emptyMap()) ?: return null
        val codec = picked["codec"]?.asStrOrNull()?.lowercase().orEmpty()
        val ext = if (codec.contains("aac")) "m4a" else "mp3"
        val kbps = (picked["bitrateInKbps"]?.asLongOrNull() ?: 192L).toInt()
        return YmDirectStream(resolvedUrl, ext, kbps)
    }

    private fun fetchWebSessionStream(trackId: String, cookieHeader: String, qualityMode: AudioQualityMode): YmDirectStream? {
        val hq = if (qualityMode == AudioQualityMode.DATA_SAVER) "0" else "1"
        val req = Request.Builder()
            .url("https://music.yandex.ru/api/v2.1/handlers/track/$trackId/track/download/m?hq=$hq")
            .header("Cookie", cookieHeader)
            .header("X-Retpath-Y", "https://music.yandex.ru/")
            .header("Referer", "https://music.yandex.ru/")
            .build()
        val body = runCatching {
            apiClient.newCall(req).execute().use { r ->
                if (r.isSuccessful) r.body?.string()
                else {
                    DiagnosticsLog.record("YM_STREAM", "web-download track=$trackId HTTP ${r.code}")
                    null
                }
            }
        }.onFailure { err ->
            DiagnosticsLog.record("YM_STREAM", "web-download track=$trackId fail: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrNull() ?: return null
        val src = runCatching { json.parseToJsonElement(body).jsonObject["src"]?.asStrOrNull() }.getOrNull() ?: return null
        val fullSrc = if (src.startsWith("//")) "https:$src" else src
        if (!UrlSafety.isSafePublicHttpsUrl(fullSrc, vkHostsOnly = false)) return null
        val resolved = resolveDownloadInfoJsonOrXml(fullSrc, mapOf("Cookie" to cookieHeader)) ?: return null
        val codec = runCatching { json.parseToJsonElement(body).jsonObject["codec"]?.asStrOrNull()?.lowercase() }.getOrNull().orEmpty()
        val ext = if (codec.contains("aac")) "m4a" else "mp3"
        val kbps = if (hq == "1") 320 else 192
        return YmDirectStream(resolved, ext, kbps)
    }

    private fun resolveDownloadInfoJsonOrXml(infoUrl: String, headers: Map<String, String>): String? {
        val target = if (infoUrl.contains("format=")) infoUrl else if (infoUrl.contains("?")) "$infoUrl&format=json" else "$infoUrl?format=json"
        val rb = Request.Builder().url(target)
        headers.forEach { (k, v) -> rb.header(k, v) }
        val raw = runCatching {
            apiClient.newCall(rb.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull() ?: return null
        val trimmed = raw.trim()
        val (host, path, ts, s) = if (trimmed.startsWith("{")) {
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
            listOf(
                obj["host"]?.asStrOrNull().orEmpty(),
                obj["path"]?.asStrOrNull().orEmpty(),
                obj["ts"]?.asStrOrNull().orEmpty(),
                obj["s"]?.asStrOrNull().orEmpty()
            )
        } else {
            listOf(xmlTag(trimmed, "host"), xmlTag(trimmed, "path"), xmlTag(trimmed, "ts"), xmlTag(trimmed, "s"))
        }
        val built = buildLegacyDownloadUrl(host, path, ts, s) ?: return null
        return built.takeIf { UrlSafety.isSafePublicHttpsUrl(it, vkHostsOnly = false) }
    }

    private fun xmlTag(xml: String, tag: String): String =
        Regex("""<$tag>([^<]+)</$tag>""").find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    companion object {
        const val LOGIN_ENTRY_URL = "https://passport.yandex.ru/auth?retpath=https%3A%2F%2Fmusic.yandex.ru%2Fcollection"
        const val LIBRARY_URL = "https://music.yandex.ru/collection"
        val YM_COOKIE_HOSTS = listOf("https://music.yandex.ru", "https://yandex.ru", "https://passport.yandex.ru", "https://music.yandex.com", "https://yandex.com")
        private val ALLOWED_DOMAINS = listOf("yandex.ru", "yandex.com", "yandex.by", "yandex.kz", "yastatic.net", "yandex.net")

        fun isAllowedYmHost(host: String?): Boolean {
            val h = host?.lowercase()?.trimEnd('.') ?: return false
            return ALLOWED_DOMAINS.any { h == it || h.endsWith(".$it") }
        }

        fun hasYmAuthCookie(cookieHeader: String?): Boolean {
            if (cookieHeader.isNullOrBlank()) return false
            var hasLogin = false
            var hasL = false
            for (part in cookieHeader.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (value.isBlank() || value.equals("deleted", ignoreCase = true)) continue
                if (key == "Session_id" || key == "sessionid2") return true
                if (key == "yandex_login") hasLogin = true
                if (key == "L") hasL = true
            }
            return hasLogin && hasL
        }

        const val WEBVIEW_YM_HOOK_JS = """(function(){
          if (window.__swYmFetchHooked) return;
          window.__swYmFetchHooked = true;
          window.__swYmTrackCache = window.__swYmTrackCache || { items: [], ids: [], order: {} };
          const pushCache = (data) => {
            try {
              const res = data && data.result ? data.result : data;
              if (!res || typeof res !== 'object') return;
              const lists = [res.tracks, res.library && res.library.tracks, res.playlist && res.playlist.tracks, res.tracks && res.tracks.results];
              lists.forEach((arr) => {
                if (!Array.isArray(arr)) return;
                arr.forEach((raw) => {
                  if (!raw || typeof raw !== 'object') return;
                  const tr = (raw.track && typeof raw.track === 'object') ? raw.track : raw;
                  const tid = tr.id || raw.id || raw.trackId;
                  if (tid && /^\d+$/.test(String(tid).split(':')[0])) {
                    const idStr = String(tid).split(':')[0];
                    if (window.__swYmTrackCache.ids.length < 3000 && !window.__swYmTrackCache.order['id:' + idStr]) {
                      window.__swYmTrackCache.order['id:' + idStr] = 1;
                      window.__swYmTrackCache.ids.push(idStr);
                    }
                  }
                  if (tr.title && Array.isArray(tr.artists) && window.__swYmTrackCache.items.length < 3000) {
                    window.__swYmTrackCache.items.push(tr);
                  }
                });
              });
            } catch (_) {}
          };
          const origFetch = window.fetch;
          if (typeof origFetch === 'function') {
            window.fetch = function(input, init) {
              const urlStr = typeof input === 'string' ? input : (input && input.url ? String(input.url) : '');
              const p = origFetch.apply(this, arguments);
              if (urlStr.indexOf('api.music.yandex.') !== -1) {
                p.then((resp) => {
                  try { if (resp && resp.ok) resp.clone().json().then(pushCache).catch(() => {}); } catch (_) {}
                }).catch(() => {});
              }
              return p;
            };
          }
        })();"""

        const val WEBVIEW_YM_EXTRACT_JS = """(function(){
          if (!/(?:^|\.)yandex\.(?:ru|com|by|kz)$/i.test(location.hostname)) {
            window.__swYmState = {done:true, error:'Откройте страницу Яндекс Музыки', json:null};
            return 'bad_host';
          }
          const runId = String(Date.now()) + '_' + String(Math.random());
          window.__swYmRunId = runId;
          window.__swYmState = {done:false, error:null, json:null};
          const normCover = (u) => {
            if (!u) return null;
            let s = String(u).trim();
            if (s.startsWith('//')) s = 'https:' + s;
            if (!s.startsWith('http://') && !s.startsWith('https://')) s = 'https://' + s.replace(/^\/+/, '');
            return s.replace(/^http:\/\//i, 'https://').replace(/%%/g, '400x400');
          };
          const mapTr = (raw) => {
            const t = (raw && raw.track && typeof raw.track === 'object') ? raw.track : raw;
            if (!t || !t.title) return null;
            const arts = Array.isArray(t.artists) ? t.artists.map(a => a && a.name).filter(Boolean).join(', ') : '';
            const cover = normCover(t.coverUri || t.ogImage || (t.albums && t.albums[0] && t.albums[0].coverUri));
            const albumName = (t.albums && t.albums[0] && t.albums[0].title) ? String(t.albums[0].title) : null;
            const tid = t.id ? String(t.id).split(':')[0] : null;
            return {id: tid, title: String(t.title), artist: arts || 'Неизвестный исполнитель', albumName, durationMs: Number(t.durationMs || 0) || null, coverUrl: cover};
          };
          (async function(){
            try {
              const collected = new Map();
              const pendingSet = new Set();
              let plName = 'Яндекс Музыка';
              const push = (t) => {
                if (!t || !t.title) return;
                const k = t.id ? ('id:' + String(t.id)) : ('meta:' + (t.artist || '') + '::' + t.title);
                if (!collected.has(k)) collected.set(k, t);
              };
              const ingestRawList = (arr) => {
                if (!Array.isArray(arr)) return;
                arr.forEach((raw) => {
                  if (!raw || typeof raw !== 'object') return;
                  const mapped = mapTr(raw);
                  if (mapped) {
                    push(mapped);
                  } else {
                    const tr = (raw.track && typeof raw.track === 'object') ? raw.track : raw;
                    const tid = tr.id || raw.trackId || raw.id;
                    if (tid && /^\d+$/.test(String(tid).split(':')[0])) {
                      pendingSet.add(String(tid).split(':')[0]);
                    }
                  }
                });
              };
              const apiBase = location.hostname.endsWith('.com') ? 'https://api.music.yandex.com' : 'https://api.music.yandex.net';
              const apiGet = async (path) => {
                const runOnce = async (withClientHdr) => {
                  const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
                  const timer = ctrl ? setTimeout(() => ctrl.abort(), 7000) : null;
                  try {
                    const opts = withClientHdr
                      ? {credentials:'include', signal: ctrl ? ctrl.signal : undefined, headers:{'X-Yandex-Music-Client':'YandexMusicWebNext/1.0.0'}}
                      : {credentials:'include', signal: ctrl ? ctrl.signal : undefined};
                    const r = await fetch(apiBase + path, opts);
                    return (r && r.ok) ? await r.json() : null;
                  } catch (_) { return null; } finally { if (timer) clearTimeout(timer); }
                };
                return (await runOnce(true)) || (await runOnce(false));
              };
              const mUuid = location.pathname.match(/^\/playlists\/([A-Za-z0-9._-]+)$/);
              const mUserPl = location.pathname.match(/^\/users\/([^\/]+)\/playlists\/([^\/]+)/);
              if (mUuid && mUuid[1] !== 'liked' && mUuid[1] !== 'created') {
                const pj = await apiGet('/playlist/' + encodeURIComponent(mUuid[1]) + '?rich-tracks=true');
                const pl = pj && (pj.result || pj.playlist || pj);
                if (pl && pl.title) plName = String(pl.title);
                if (pl && Array.isArray(pl.tracks)) ingestRawList(pl.tracks);
              } else if (mUserPl) {
                const pj = await apiGet('/users/' + encodeURIComponent(mUserPl[1]) + '/playlists/' + encodeURIComponent(mUserPl[2]) + '?rich-tracks=true');
                const pl = pj && (pj.result || pj.playlist || pj);
                if (pl && pl.title) plName = String(pl.title);
                if (pl && Array.isArray(pl.tracks)) ingestRawList(pl.tracks);
              } else {
                const acc = await apiGet('/account/status');
                const uid = acc && acc.result && acc.result.account && acc.result.account.uid ? String(acc.result.account.uid) : null;
                if (uid) {
                  const pj = await apiGet('/users/' + encodeURIComponent(uid) + '/playlists/3?rich-tracks=true');
                  const pl = pj && (pj.result || pj.playlist || pj);
                  if (pl && pl.title) plName = String(pl.title);
                  if (pl && Array.isArray(pl.tracks)) ingestRawList(pl.tracks);
                  if (collected.size === 0 && pendingSet.size === 0) {
                    const lj = await apiGet('/users/' + encodeURIComponent(uid) + '/likes/tracks');
                    const lib = lj && lj.result && lj.result.library ? lj.result.library : null;
                    if (lib && Array.isArray(lib.tracks)) { plName = 'Мне нравится'; ingestRawList(lib.tracks); }
                  }
                }
              }
              if (collected.size === 0 && pendingSet.size === 0 && window.__swYmTrackCache) {
                ingestRawList(window.__swYmTrackCache.items);
                (window.__swYmTrackCache.ids || []).forEach((id) => pendingSet.add(String(id)));
              }
              if (collected.size < 15 && pendingSet.size < 15) {
                const findScroller = () => {
                  let best = null, bestH = 0;
                  document.querySelectorAll('*').forEach((node) => {
                    const sh = node.scrollHeight || 0, ch = node.clientHeight || 0;
                    if (sh > ch + 80 && ch > 160) {
                      const ov = getComputedStyle(node).overflowY;
                      if ((ov === 'auto' || ov === 'scroll') && sh > bestH) { best = node; bestH = sh; }
                    }
                  });
                  return best || document.scrollingElement || document.documentElement;
                };
                const scanDom = () => {
                  document.querySelectorAll('[data-intersection-property-id], [data-b], .d-track, [class*="Track_root"], [class*="CommonTrack_"], [class*="Meta_container"]').forEach(el => {
                    const row = el.closest('[class*="Track_"], [class*="CommonTrack_"], [data-intersection-property-id], .d-track') || el.parentElement || el;
                    const tEl = row.querySelector('.d-track__name, [class*="Meta_title"], [class*="Track_title"], a[href*="/track/"]');
                    const aEl = row.querySelector('.d-track__artists, [class*="Meta_artists"], [class*="Track_artists"], a[href*="/artist/"]');
                    const hrefEl = row.querySelector('a[href*="/track/"]') || el.closest('a[href*="/track/"]');
                    const idMatch = hrefEl ? String(hrefEl.getAttribute('href') || '').match(/\/track\/(\d+)/) : null;
                    const img = row.querySelector('img');
                    const title = tEl ? tEl.textContent.trim() : '';
                    const artist = aEl ? aEl.textContent.trim() : '';
                    if (title) push({id: idMatch ? idMatch[1] : null, title, artist: artist || 'Неизвестный исполнитель', durationMs: null, coverUrl: normCover(img && img.src)});
                  });
                };
                const scroller = findScroller();
                const deadline = Date.now() + 20000;
                let stagnant = 0, lastTotal = collected.size;
                for (let step = 0; step < 50 && Date.now() < deadline && window.__swYmRunId === runId; step++) {
                  scanDom();
                  const prevTop = scroller ? scroller.scrollTop : window.scrollY;
                  const stepPx = Math.max(window.innerHeight * 0.75, 500);
                  window.scrollBy(0, stepPx);
                  if (scroller && scroller !== document.documentElement && scroller !== document.body) scroller.scrollTop += stepPx;
                  await new Promise(r => setTimeout(r, 260));
                  scanDom();
                  const newTop = scroller ? scroller.scrollTop : window.scrollY;
                  if (collected.size === lastTotal && Math.abs(newTop - prevTop) < 8) {
                    stagnant++;
                    if (stagnant >= 4) break;
                  } else { stagnant = 0; }
                  lastTotal = collected.size;
                }
              }
              if (window.__swYmRunId !== runId) return;
              const outTracks = Array.from(collected.values()).slice(0, 2500);
              const outIds = Array.from(pendingSet).slice(0, 2500);
              if (outTracks.length === 0 && outIds.length === 0) {
                window.__swYmState = {done:true, error:'Треки на странице не найдены. Откройте «Мне нравится» или нужный плейлист и повторите.', json:null};
              } else {
                window.__swYmState = {done:true, error:null, json:JSON.stringify({name: plName, tracks: outTracks, pendingTrackIds: outIds})};
              }
            } catch (e) {
              if (window.__swYmRunId === runId) window.__swYmState = {done:true, error: String(e && e.message ? e.message : e), json:null};
            }
          })();
          return 'started';
        })()"""

        const val WEBVIEW_YM_POLL_JS = "(function(){ return JSON.stringify(window.__swYmState || {done:false}); })()"
        private const val YM_GET_FILE_INFO_SECRET = "kzqU4XhfCaY6B6JTHODeq5"
        private const val YM_LEGACY_SALT = "XGRlBW9FXlekgbPrRHuSiA"

        fun signGetFileInfo(
            ts: Long,
            trackId: String,
            quality: String = "lossless",
            codecs: String = "flac,aac,he-aac,mp3",
            transports: String = "raw",
            secret: String = YM_GET_FILE_INFO_SECRET
        ): String? = runCatching {
            val payload = "$ts$trackId$quality${codecs.replace(",", "")}$transports"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val b64 = Base64.getEncoder().encodeToString(mac.doFinal(payload.toByteArray(Charsets.UTF_8)))
            if (b64.endsWith("=")) b64.dropLast(1) else b64
        }.getOrNull()

        fun buildLegacyDownloadUrl(host: String, path: String, ts: String, s: String): String? {
            if (host.isBlank() || path.isBlank() || ts.isBlank() || s.isBlank()) return null
            val normPath = if (path.startsWith("/")) path else "/$path"
            val raw = "$YM_LEGACY_SALT${normPath.removePrefix("/")}$s"
            val md5Hex = MessageDigest.getInstance("MD5")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            return "https://$host/get-mp3/$md5Hex/$ts$normPath"
        }
    }
}
