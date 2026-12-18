package com.savewave.app.importer

import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.network.UrlSafety
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

class VkPlaylistImporter(private val client: OkHttpClient) {

    private val playlistUrlRe = Regex("""vk\.(?:com|ru)/music/(?:playlist|album)/(-?\d+)_(\d+)(?:_([A-Za-z0-9]+))?""")
    private val zPlaylistRe = Regex("""audio_playlist(-?\d+)_(\d+)(?:_([A-Za-z0-9]+))?""")

    suspend fun importPublicUrl(rawUrl: String): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawUrl.trim()
            val match = playlistUrlRe.find(trimmed) ?: zPlaylistRe.find(trimmed)
                ?: error("Вставьте ссылку на плейлист ВК (например vk.com/music/playlist/...). Для закрытых плейлистов используйте «Войти в ВК».")

            val owner = match.groupValues[1]
            val id = match.groupValues[2]
            val hash = match.groupValues[3]
            val mobileUrl = if (hash.isNotBlank()) {
                "https://m.vk.com/audio?act=audio_playlist${owner}_${id}_${hash}"
            } else {
                "https://m.vk.com/audio?act=audio_playlist${owner}_${id}"
            }

            val req = Request.Builder()
                .url(mobileUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept-Language", "ru-RU,ru;q=0.9")
                .build()

            val html = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("ВК ответил HTTP ${resp.code}. Возможно, плейлист закрыт — используйте «Войти в ВК».")
                resp.body?.string().orEmpty()
            }

            val playlistId = "vk_" + UUID.randomUUID().toString().take(8)
            val parsed = parseMobilePlaylistHtml(playlistId, html)
            require(parsed.second.isNotEmpty()) {
                "Не удалось извлечь треки по публичной ссылке (возможно, плейлист приватный или ВК требует авторизацию). Нажмите «Войти в ВК»."
            }
            val entry = PlaylistEntry(
                id = playlistId,
                name = parsed.first,
                sourcePlatform = SourcePlatform.VK,
                sourceUrl = trimmed
            )
            entry to parsed.second
        }
    }

    suspend fun fetchMyVkAudio(
        playlistId: String,
        accessToken: String,
        clientId: String,
        cookieHeader: String,
        limit: Int = 200
    ): Result<List<TrackItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val sc = client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
            if (accessToken.isNotBlank() && clientId.isNotBlank()) {
                val apiTracks = try {
                    val form = FormBody.Builder()
                        .add("access_token", accessToken)
                        .add("count", limit.coerceIn(20, 500).toString())
                        .add("offset", "0")
                        .add("v", "5.291")
                        .build()
                    val req = Request.Builder()
                        .url("https://web.api.vk.ru/method/audio.get?v=5.291&client_id=${URLEncoder.encode(clientId, "UTF-8")}&vk_platform=mvk")
                        .post(form)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                        .build()
                    val body = sc.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                    val items = body?.let {
                        json.parseToJsonElement(it).asObjOrNull()?.get("response")?.asObjOrNull()?.get("items")?.asArrOrNull()
                    }
                    items.orEmpty().mapIndexedNotNull { idx, el ->
                        val o = el.asObjOrNull() ?: return@mapIndexedNotNull null
                        val restricted = (o["content_restricted"]?.asLongOrNull() ?: 0L) != 0L
                        val title = o["title"]?.asStrOrNull()?.trim().orEmpty()
                        val artist = o["artist"]?.asStrOrNull()?.trim().orEmpty()
                        if (title.isBlank()) return@mapIndexedNotNull null
                        val dur = (o["duration"]?.asLongOrNull() ?: 0L).coerceAtLeast(0L)
                        val rawUrl = o["url"]?.asStrOrNull()?.trim()
                        val directUrl = rawUrl?.takeIf { !restricted && UrlSafety.isAllowedVkStreamUrl(it) }
                        val avail = !restricted && !directUrl.isNullOrBlank()
                        val thumb = o["album"]?.asObjOrNull()?.get("thumb")?.asObjOrNull()
                        val cover = (thumb?.get("photo_600")?.asStrOrNull() ?: thumb?.get("photo_300")?.asStrOrNull())
                            ?.takeIf { UrlSafety.isSafePublicHttpsUrl(it, false) }
                        val albumTitle = o["album"]?.asObjOrNull()?.get("title")?.asStrOrNull()
                        TrackItem(
                            id = PlaylistParsers.stableTrackId(playlistId, artist.ifBlank { "ВК Музыка" }, title, idx),
                            playlistId = playlistId,
                            artist = artist.ifBlank { "ВК Музыка" },
                            title = title,
                            albumName = albumTitle,
                            durationSec = dur,
                            sourcePlatform = SourcePlatform.VK,
                            originalAvailable = avail,
                            directStreamUrl = directUrl,
                            coverUrl = cover,
                            status = if (avail) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
                        )
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
                if (apiTracks.isNotEmpty()) return@runCatching apiTracks
            }
            if (cookieHeader.isNotBlank()) {
                val req = Request.Builder()
                    .url("https://m.vk.ru/audio")
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                    .build()
                val html = sc.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                if (!html.isNullOrBlank()) {
                    val (_, parsed) = parseMobilePlaylistHtml(playlistId, html)
                    if (parsed.isNotEmpty()) return@runCatching parsed
                }
            }
            emptyList()
        }
    }

    suspend fun searchVkAudio(
        query: String,
        accessToken: String,
        clientId: String,
        cookieHeader: String,
        probeQuality: Boolean = true
    ): List<CrossSearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isBlank()) return@withContext emptyList()
        val sc = client.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

        if (accessToken.isNotBlank() && clientId.isNotBlank()) {
            val apiItems = runCatching {
                val form = FormBody.Builder()
                    .add("access_token", accessToken)
                    .add("q", clean)
                    .add("count", "10")
                    .add("v", "5.291")
                    .build()
                val req = Request.Builder()
                    .url("https://web.api.vk.ru/method/audio.search?v=5.291&client_id=${URLEncoder.encode(clientId, "UTF-8")}&vk_platform=mvk")
                    .post(form)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                    .build()
                val body = sc.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return@runCatching emptyList()
                val items = json.parseToJsonElement(body).asObjOrNull()?.get("response")?.asObjOrNull()?.get("items")?.asArrOrNull()
                    ?: return@runCatching emptyList()
                items.mapNotNull { el ->
                    val o = el.asObjOrNull() ?: return@mapNotNull null
                    val restricted = (o["content_restricted"]?.asLongOrNull() ?: 0L) != 0L
                    val title = o["title"]?.asStrOrNull()?.trim().orEmpty()
                    val artist = o["artist"]?.asStrOrNull()?.trim().orEmpty()
                    val dur = (o["duration"]?.asLongOrNull() ?: 0L).coerceAtLeast(0L)
                    val ownerId = o["owner_id"]?.asStrOrNull().orEmpty()
                    val aid = o["id"]?.asStrOrNull().orEmpty()
                    val rawUrl = o["url"]?.asStrOrNull()?.trim()
                    val directUrl = rawUrl?.takeIf { !restricted && UrlSafety.isAllowedVkStreamUrl(it) }
                    if (title.isBlank() || directUrl == null) return@mapNotNull null
                    val thumb = o["album"]?.asObjOrNull()?.get("thumb")?.asObjOrNull()
                    val cover = (thumb?.get("photo_600")?.asStrOrNull() ?: thumb?.get("photo_300")?.asStrOrNull())
                        ?.takeIf { UrlSafety.isSafePublicHttpsUrl(it, false) }
                    val albumTitle = o["album"]?.asObjOrNull()?.get("title")?.asStrOrNull()
                    CrossSearchResult(
                        title = title,
                        artist = artist.ifBlank { "ВК Музыка" },
                        source = "ВК",
                        url = "https://vk.com/audio${ownerId}_$aid",
                        durationSec = dur,
                        coverUrl = cover,
                        albumName = albumTitle,
                        directStreamUrl = directUrl,
                        qualityBadge = "MP3 (ВК)"
                    )
                }
            }.getOrDefault(emptyList())
            if (apiItems.isNotEmpty()) {
                return@withContext if (probeQuality) enrichVkQuality(apiItems) else apiItems
            }
        }

        if (cookieHeader.isNotBlank()) {
            val htmlItems = runCatching {
                val url = "https://m.vk.ru/audio?act=search&q=${URLEncoder.encode(clean, "UTF-8")}"
                val req = Request.Builder()
                    .url(url)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                    .build()
                val html = sc.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return@runCatching emptyList()
                val (_, parsed) = parseMobilePlaylistHtml("vk_search", html)
                parsed.filter { !it.directStreamUrl.isNullOrBlank() && it.originalAvailable }.take(8).map { t ->
                    CrossSearchResult(
                        title = t.title,
                        artist = t.artist,
                        source = "ВК",
                        url = "https://m.vk.ru/audio#${t.id}",
                        durationSec = t.durationSec,
                        coverUrl = t.coverUrl,
                        directStreamUrl = t.directStreamUrl,
                        qualityBadge = "MP3 (ВК)"
                    )
                }
            }.getOrDefault(emptyList())
            if (htmlItems.isNotEmpty()) {
                return@withContext if (probeQuality) enrichVkQuality(htmlItems) else htmlItems
            }
        }
        emptyList()
    }

    private suspend fun enrichVkQuality(items: List<CrossSearchResult>): List<CrossSearchResult> = coroutineScope {
        val probeClient = client.newBuilder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val sem = Semaphore(4)
        items.map { item ->
            async {
                val streamUrl = item.directStreamUrl ?: return@async item
                val label = withTimeoutOrNull(2600L) {
                    sem.withPermit {
                        runCatching {
                            val req = Request.Builder()
                                .url(streamUrl)
                                .header("Range", "bytes=0-0")
                                .header("Accept-Encoding", "identity")
                                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                                .build()
                            probeClient.newCall(req).execute().use { r ->
                                val cr = r.header("Content-Range")
                                val totalBytes = cr?.substringAfterLast('/')?.toLongOrNull()
                                    ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { r.code == 200 }
                                    ?: return@use null
                                formatVkQualityLabel(totalBytes, item.durationSec)
                            }
                        }.getOrNull()
                    }
                }
                if (label != null) item.copy(qualityBadge = label) else item
            }
        }.awaitAll()
    }

    private fun formatVkQualityLabel(totalBytes: Long, durationSec: Long): String {
        if (totalBytes <= 0L) return "MP3 (ВК)"
        val mb = "%.1f".format(totalBytes / (1024.0 * 1024.0))
        if (durationSec <= 0L) return "MP3 · $mb МБ"
        val rawKbps = (totalBytes * 8.0) / (durationSec * 1000.0)
        val nearestBucket = listOf(320, 256, 192, 160, 128, 96).firstOrNull { b ->
            kotlin.math.abs(rawKbps - b) <= b * 0.10
        }
        return if (nearestBucket != null) "MP3 ~${nearestBucket}k · $mb МБ" else "MP3 · $mb МБ"
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        const val LOGIN_ENTRY_URL = "https://m.vk.com/login"
        const val AUDIO_LIBRARY_URL = "https://m.vk.ru/audio?section=my_audios"

        private val ALLOWED_BASE_DOMAINS = setOf("vk.com", "vk.ru", "vk.me", "userapi.com")

        fun isAllowedVkHost(host: String?): Boolean {
            val h = host?.lowercase()?.trim().orEmpty()
            if (h.isBlank()) return false
            return ALLOWED_BASE_DOMAINS.any { base -> h == base || h.endsWith(".$base") }
        }

        fun parseCookieMap(cookieHeader: String?): Map<String, String> {
            if (cookieHeader.isNullOrBlank()) return emptyMap()
            val out = mutableMapOf<String, String>()
            for (part in cookieHeader.split(";")) {
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = part.substring(0, eq).trim()
                    val v = part.substring(eq + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) out[k] = v
                }
            }
            return out
        }

        fun hasVkAuthCookie(cookieHeader: String?): Boolean {
            val cookies = parseCookieMap(cookieHeader)
            return !cookies["remixsid"].isNullOrBlank() ||
                !cookies["remixnsid"].isNullOrBlank()
        }

        // Probe-gated fallback for Android WebView / ColorOS when html collapses to 0px while window.innerHeight > 0
        const val WEBVIEW_VIEWPORT_HEIGHT_GUARD_JS = """
            (function() {
              try {
                function applyIfZero() {
                  var de = document.documentElement;
                  if (!de) return;
                  if (de.getBoundingClientRect().height === 0 && window.innerHeight > 0) {
                    de.style.setProperty('height', window.innerHeight + 'px', 'important');
                  }
                }
                applyIfZero();
                if (!window.__swVhHooked) {
                  window.__swVhHooked = true;
                  var scheduled = false;
                  var schedule = function() {
                    if (scheduled) return;
                    scheduled = true;
                    requestAnimationFrame(function() {
                      scheduled = false;
                      applyIfZero();
                    });
                  };
                  if (window.visualViewport) {
                    window.visualViewport.addEventListener('resize', function() {
                      var de = document.documentElement;
                      if (de && de.style.getPropertyValue('height')) {
                        de.style.removeProperty('height');
                      }
                      schedule();
                    });
                  }
                  if (document.body && typeof MutationObserver !== 'undefined') {
                    new MutationObserver(schedule).observe(document.body, { childList: true, subtree: true });
                  }
                }
              } catch (_) {}
            })();
        """

        // Dismisses VK's "Вход без пароля и кода" OneTap sheet if shown so user sees phone/password login immediately
        const val WEBVIEW_DISMISS_ONETAP_JS = """
            (function() {
              try {
                const txt = document.body ? document.body.innerText : '';
                if (!txt || txt.indexOf('Вход без пароля и кода') === -1) return;
                const btns = document.querySelectorAll('button, [role="button"], a');
                for (const b of btns) {
                  const lbl = (b.getAttribute('aria-label') || '').toLowerCase();
                  const cls = (b.className || '').toString().toLowerCase();
                  if (lbl.includes('закрыть') || lbl.includes('close') || cls.includes('close') || cls.includes('dismiss')) {
                    b.click();
                    return;
                  }
                }
              } catch (_) {}
            })();
        """

        // Async extractor: supports current m.vk.ru VKUI React SPA (fiber + DOM fallback),
        // virtualized/lazy auto-scroll, and legacy al_audio.php / data-audio markup.
        const val WEBVIEW_START_EXTRACT_JS = """
            (function() {
              window.__swExtractState = { done: false, data: null };
              const sleep = (ms) => new Promise(r => setTimeout(r, ms));
              const trackMap = new Map();

              function upsertTrack(item) {
                if (!item || (!item.title && !item.artist)) return;
                const key = String(item.id || '').trim();
                if (!key) return;
                const prev = trackMap.get(key);
                if (!prev || (!prev.directStreamUrl && item.directStreamUrl) || (!prev.coverUrl && item.coverUrl)) {
                  trackMap.set(key, {
                    id: key,
                    artist: String(item.artist || '').trim(),
                    title: String(item.title || '').trim(),
                    duration: Math.max(0, Math.round(Number(item.duration || 0) || 0)),
                    isBlocked: Boolean(item.isBlocked),
                    directStreamUrl: item.directStreamUrl || (prev ? prev.directStreamUrl : null),
                    coverUrl: item.coverUrl || (prev ? prev.coverUrl : null)
                  });
                }
              }

              function parseDurationText(raw) {
                const s = String(raw || '').trim();
                if (!s) return 0;
                const parts = s.split(':').map(p => parseInt(p, 10));
                if (parts.some(Number.isNaN)) return 0;
                if (parts.length === 2) return parts[0] * 60 + parts[1];
                if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
                return 0;
              }

              function pickProgressiveStreamUrl(sources) {
                if (!Array.isArray(sources)) return null;
                let fallback = null;
                for (const s of sources) {
                  if (!s || typeof s.url !== 'string') continue;
                  const u = s.url.trim();
                  if (!u.startsWith('https://')) continue;
                  const fmt = String(s.format || '').toLowerCase();
                  const infra = String(s.infrastructure || '').toLowerCase();
                  const lowU = u.toLowerCase();
                  if (fmt === 'hls' || fmt === 'dash' || lowU.includes('.m3u8') || lowU.includes('.mpd')) continue;
                  if (infra === 'audio' || fmt === 'mp3' || fmt === 'm4a') return u;
                  if (!fallback && fmt === 'unknown') fallback = u;
                }
                return fallback;
              }

              function addTuple(arr, claimedFlag) {
                if (!Array.isArray(arr) || arr.length < 5) return;
                const aid = String(arr[1] || '') + '_' + String(arr[0] || '');
                if (!aid || aid === '_') return;
                const title = String(arr[3] || '').trim();
                const artist = String(arr[4] || '').trim();
                const dur = Number(arr[5] || 0) || 0;
                const streamUrl = String(arr[2] || '').trim();
                const directUrl = (streamUrl.startsWith('https://') && !streamUrl.toLowerCase().includes('.m3u8')) ? streamUrl : null;
                const isBlocked = Boolean(claimedFlag) || streamUrl === '';
                upsertTrack({ id: aid, artist, title, duration: dur, isBlocked, directStreamUrl: directUrl });
              }

              function collectVkuiCells() {
                const cells = document.querySelectorAll('[data-testid="AudioCatalog_BlockMusicTracksListCell"]');
                cells.forEach((cell) => {
                  let extracted = false;
                  try {
                    const fKey = Object.keys(cell).find(k => k.startsWith('__reactFiber$') || k.startsWith('__reactProps$'));
                    let f = fKey ? cell[fKey] : null;
                    for (let hop = 0; hop < 16 && f; hop++) {
                      const p = f.memoizedProps || f;
                      const ent = (p && p.track && p.track.entity) ? p.track.entity : (p && p.entity ? p.entity : null);
                      if (ent && (ent.title || ent.apiAudio || ent.data)) {
                        const ident = ent.data && ent.data.identity;
                        const apiA = ent.apiAudio;
                        const oid = ident ? ident.ownerId : (apiA ? apiA.owner_id : '');
                        const tid = ident ? ident.id : (apiA ? apiA.id : '');
                        const title = String(ent.title || (apiA && apiA.title) || '').trim();
                        const mainAuthors = ent.authors && Array.isArray(ent.authors.main)
                          ? ent.authors.main.map(a => a && a.name).filter(Boolean).join(', ')
                          : '';
                        const artist = String((ent.authors && ent.authors.raw) || mainAuthors || (apiA && apiA.artist) || '').trim();
                        const dur = Number(ent.duration || (apiA && apiA.duration) || 0) || 0;
                        const isBlocked = Boolean(ent.isBlocked === true || (apiA && Boolean(apiA.content_restricted)));
                        const directStreamUrl = pickProgressiveStreamUrl(ent.streamSources);
                        let coverUrl = null;
                        try {
                          const sizes = ent.cover && ent.cover.sizes;
                          if (Array.isArray(sizes) && sizes.length > 0) {
                            const pref = sizes.find(s => s && s.width >= 270 && s.width <= 600) || sizes[sizes.length - 1];
                            if (pref && typeof pref.src === 'string' && pref.src.startsWith('https://')) coverUrl = pref.src;
                          }
                        } catch (_) {}
                        const id = (oid && tid)
                          ? (String(oid) + '_' + String(tid))
                          : ('vkui_' + artist.toLowerCase() + '|' + title.toLowerCase() + '|' + dur);
                        upsertTrack({ id, artist, title, duration: dur, isBlocked, directStreamUrl, coverUrl });
                        extracted = true;
                        break;
                      }
                      f = f.return;
                    }
                  } catch (_) {}

                  if (!extracted) {
                    const info = cell.querySelector('[data-testid="MusicTrackCell_Info"]');
                    const titleEl = info ? info.querySelector('.vkuiHeadline__level1, span') : null;
                    const artistEl = info ? info.querySelector('.vkuiFootnote__host') : null;
                    const durEl = cell.querySelector('[data-testid="MusicTrackCell_Duration"]');
                    const title = titleEl ? titleEl.textContent.trim() : '';
                    const artist = artistEl ? artistEl.textContent.trim() : '';
                    const dur = parseDurationText(durEl ? durEl.textContent : '');
                    if (title || artist) {
                      const synId = 'vkui_' + artist.toLowerCase() + '|' + title.toLowerCase() + '|' + dur;
                      upsertTrack({ id: synId, artist, title, duration: dur, isBlocked: false, directStreamUrl: null });
                    }
                  }
                });
                return cells.length;
              }

              function collectLegacyDom() {
                const nodes = document.querySelectorAll('[data-audio], [data-audio-id], .audio_row, .AudioRow');
                nodes.forEach((node) => {
                  if (node.dataset && node.dataset.swSeen === '1') return;
                  if (node.dataset) node.dataset.swSeen = '1';
                  const rawJson = node.getAttribute('data-audio');
                  if (rawJson) {
                    try {
                      const arr = JSON.parse(rawJson);
                      const claimed = node.classList.contains('audio_claimed') || node.classList.contains('audio_row__deleted');
                      addTuple(arr, claimed);
                      return;
                    } catch (_) {}
                  }
                  const rawId = node.getAttribute('data-audio-id') || node.getAttribute('data-id') || '';
                  const titleEl = node.querySelector('.ai_title, .audio_row__title_inner, [data-testid="audio-title"]');
                  const artistEl = node.querySelector('.ai_artist, .audio_row__performers, [data-testid="audio-artist"]');
                  const title = titleEl ? titleEl.textContent.trim() : '';
                  const artist = artistEl ? artistEl.textContent.trim() : '';
                  if (title || artist) {
                    const fullId = rawId || ('dom_' + artist.toLowerCase() + '|' + title.toLowerCase());
                    const isBlocked = node.classList.contains('ai_claimed') || node.classList.contains('audio_claimed') || node.hasAttribute('data-claimed');
                    upsertTrack({ id: fullId, artist, title, duration: 0, isBlocked, directStreamUrl: null });
                  }
                });
              }

              function collectAll() {
                const vkuiCount = collectVkuiCells();
                collectLegacyDom();
                return vkuiCount;
              }

              function resolveHeading() {
                const el = document.querySelector('[data-testid="mvk-header-title"], h1, .AudioPlaylistSnippet__title, .audio_pl_title');
                const elTxt = el ? el.textContent.replace(/^Назад\s*/i, '').trim() : '';
                if (elTxt) return elTxt;
                const docTitle = (document.title || '')
                  .replace(/\s*\|\s*(ВКонтакте|VK)\s*$/i, '')
                  .trim();
                return docTitle || 'Мои треки';
              }

              function findScrollTarget() {
                let cur = document.querySelector('[data-testid="AudioCatalog_BlockMusicTracksList"]') ||
                          document.querySelector('[data-testid="AudioCatalogPageContent"]');
                while (cur && cur !== document.body && cur !== document.documentElement) {
                  const ov = getComputedStyle(cur).overflowY;
                  if ((ov === 'auto' || ov === 'scroll') && cur.scrollHeight > cur.clientHeight + 40) {
                    return cur;
                  }
                  cur = cur.parentElement;
                }
                return document.scrollingElement || document.documentElement || document.body;
              }

              (async function() {
                const startedAt = Date.now();
                const deadline = startedAt + 24000;
                let apiIncomplete = false;
                try {
                  // 1. Primary fast path for m.vk.ru SPA: web.api.vk.ru/method/audio.get using in-session web_token
                  const plMatch = location.href.match(/(?:music\/playlist\/|audio_playlist)(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?/);
                  const audiosMatch = location.pathname.match(/^\/audios(-?\d+)/);
                  const isMyLibrary = !plMatch && (
                    Boolean(audiosMatch) ||
                    (location.pathname === '/audio' && (!location.search || location.search.includes('section=my_audios') || location.search.includes('section=all')))
                  );

                  let webApiOk = false;
                  if (plMatch || isMyLibrary) {
                    const tokKey = Object.keys(localStorage).find(k => /^\d+:web_token:login:auth$/.test(k));
                    const wtRaw = tokKey ? localStorage.getItem(tokKey) : null;
                    let accessToken = '';
                    let clientId = tokKey ? tokKey.split(':')[0] : '';
                    try { accessToken = wtRaw ? (JSON.parse(wtRaw).access_token || '') : ''; } catch (_) {}

                    if (accessToken && clientId) {
                      apiIncomplete = true;
                      let totalCount = -1;
                      for (let offset = 0; offset < 10000 && Date.now() < deadline - 3000; offset += 500) {
                        const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
                        const timer = ctrl ? setTimeout(() => ctrl.abort(), 7000) : null;
                        try {
                          const params = new URLSearchParams({
                            access_token: accessToken,
                            count: '500',
                            offset: String(offset),
                            v: '5.291'
                          });
                          if (plMatch) {
                            params.set('owner_id', plMatch[1]);
                            params.set('playlist_id', plMatch[2]);
                            if (plMatch[3]) params.set('access_key', plMatch[3]);
                          } else if (audiosMatch) {
                            params.set('owner_id', audiosMatch[1]);
                          }
                          const r = await fetch('https://web.api.vk.ru/method/audio.get?v=5.291&client_id=' + encodeURIComponent(clientId) + '&vk_platform=mvk', {
                            method: 'POST',
                            signal: ctrl ? ctrl.signal : undefined,
                            headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                            body: params.toString()
                          });
                          const j = await r.json();
                          const resp = j && j.response;
                          if (!resp || !Array.isArray(resp.items)) {
                            apiIncomplete = true;
                            break;
                          }
                          if (typeof resp.count === 'number') totalCount = resp.count;
                          if (resp.items.length === 0) {
                            apiIncomplete = false;
                            break;
                          }
                          resp.items.forEach((it) => {
                            if (!it) return;
                            const aid = String(it.owner_id || '') + '_' + String(it.id || '');
                            const rawU = typeof it.url === 'string' ? it.url.trim() : '';
                            const lowU = rawU.toLowerCase();
                            const directUrl = (rawU.startsWith('https://') && !lowU.includes('.m3u8') && !lowU.includes('.mpd')) ? rawU : null;
                            const isBlocked = Boolean(it.content_restricted) || rawU === '';
                            const thumb = it.album && it.album.thumb;
                            const rawCov = thumb ? (thumb.photo_600 || thumb.photo_300 || thumb.photo_270 || thumb.photo_135 || '') : '';
                            const coverUrl = (typeof rawCov === 'string' && rawCov.startsWith('https://')) ? rawCov : null;
                            upsertTrack({
                              id: aid,
                              artist: String(it.artist || '').trim(),
                              title: String(it.title || '').trim(),
                              duration: Number(it.duration || 0) || 0,
                              isBlocked,
                              directStreamUrl: directUrl,
                              coverUrl
                            });
                          });
                          webApiOk = true;
                          if ((totalCount >= 0 && trackMap.size >= totalCount) || resp.items.length < 500) {
                            apiIncomplete = false;
                            break;
                          }
                        } catch (_) {
                          apiIncomplete = true;
                          break;
                        } finally {
                          if (timer) clearTimeout(timer);
                        }
                      }
                    }
                  }

                  const vkuiInitial = webApiOk ? trackMap.size : collectAll();

                  // 2. Legacy al_audio.php only when modern VKUI cells and web.api yielded nothing
                  if (!webApiOk && vkuiInitial === 0) {
                    let nextOffset = '';
                    let ownerId = (window.vk && window.vk.id) ? String(window.vk.id) : '';
                    const legMatch = location.href.match(/audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?/);
                    const section = legMatch ? 'playlist' : 'all';
                    const plId = legMatch ? legMatch[2] : '-1';
                    const plOwner = legMatch ? legMatch[1] : ownerId;
                    const accessHash = legMatch && legMatch[3] ? legMatch[3] : '';
                    apiIncomplete = !plOwner;

                    if (plOwner) {
                      for (let page = 0; page < 25 && Date.now() < deadline - 4000; page++) {
                        const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
                        const timer = ctrl ? setTimeout(() => ctrl.abort(), 6000) : null;
                        try {
                          const params = new URLSearchParams({
                            act: 'load_section',
                            al: '1',
                            claim: '0',
                            is_loading_all: '1',
                            owner_id: plOwner,
                            playlist_id: plId,
                            type: section,
                            offset: String(nextOffset || (page * 100))
                          });
                          if (accessHash) params.set('access_hash', accessHash);
                          const resp = await fetch('/al_audio.php?act=load_section', {
                            method: 'POST',
                            credentials: 'include',
                            signal: ctrl ? ctrl.signal : undefined,
                            headers: {
                              'Content-Type': 'application/x-www-form-urlencoded',
                              'X-Requested-With': 'XMLHttpRequest'
                            },
                            body: params.toString()
                          });
                          let txt = await resp.text();
                          if (!resp.ok) { apiIncomplete = true; break; }
                          txt = txt.replace(/^\s*<!--/, '').replace(/-->\s*$/, '');
                          let parsed = null;
                          try { parsed = JSON.parse(txt); } catch (_) { apiIncomplete = true; break; }
                          const payload = parsed && parsed.payload && parsed.payload[1] && parsed.payload[1][0];
                          if (!payload || !Array.isArray(payload.list)) { apiIncomplete = true; break; }
                          if (payload.list.length === 0) {
                            if (payload.hasMore && payload.nextOffset) {
                              nextOffset = String(payload.nextOffset);
                              continue;
                            }
                            if (payload.hasMore) apiIncomplete = true;
                            break;
                          }
                          payload.list.forEach((arr) => addTuple(arr, false));
                          if (!payload.hasMore) break;
                          if (!payload.nextOffset || page === 24) { apiIncomplete = true; break; }
                          nextOffset = String(payload.nextOffset);
                          await sleep(250);
                        } catch (_) {
                          apiIncomplete = true;
                          break;
                        } finally {
                          if (timer) clearTimeout(timer);
                        }
                      }
                    }
                  }

                  // 3. Incremental auto-scroll for SPA views when web.api did not cover the whole list
                  if (!webApiOk && (vkuiInitial > 0 || apiIncomplete || trackMap.size < 15)) {
                    const scroller = findScrollTarget();
                    let stagnant = 0;
                    let lastSize = trackMap.size;
                    let lastScrollTop = scroller ? scroller.scrollTop : window.scrollY;
                    for (let step = 0; step < 20 && Date.now() < deadline - 1500; step++) {
                      const delta = Math.max(window.innerHeight * 0.85, 600);
                      window.scrollBy(0, delta);
                      if (scroller && scroller !== document.documentElement && scroller !== document.body) {
                        scroller.scrollTop += delta;
                      }
                      await sleep(420);
                      collectAll();
                      const curScrollTop = scroller ? scroller.scrollTop : window.scrollY;
                      const grew = trackMap.size > lastSize;
                      const moved = Math.abs(curScrollTop - lastScrollTop) > 10;
                      if (!grew && !moved) {
                        stagnant++;
                        if (stagnant >= 2) break;
                      } else {
                        stagnant = 0;
                      }
                      lastSize = trackMap.size;
                      lastScrollTop = curScrollTop;
                    }
                  }

                  const tokKeyFound = Object.keys(localStorage).find(k => /^\d+:web_token:login:auth$/.test(k));
                  let savedTok = '';
                  let savedCid = tokKeyFound ? tokKeyFound.split(':')[0] : '';
                  try {
                    const wt = tokKeyFound ? localStorage.getItem(tokKeyFound) : null;
                    savedTok = wt ? (JSON.parse(wt).access_token || '') : '';
                  } catch (_) {}

                  window.__swExtractState = {
                    done: true,
                    data: JSON.stringify({
                      name: resolveHeading(),
                      partial: Boolean(apiIncomplete),
                      vkAccessToken: savedTok,
                      vkClientId: savedCid,
                      tracks: Array.from(trackMap.values())
                    })
                  };
                } catch (e) {
                  collectAll();
                  window.__swExtractState = {
                    done: true,
                    data: JSON.stringify({
                      name: resolveHeading(),
                      tracks: Array.from(trackMap.values()),
                      error: String(e)
                    })
                  };
                }
              })();
            })();
        """

        const val WEBVIEW_POLL_EXTRACT_JS = "(function(){ const st = window.__swExtractState; if (!st || !st.done) return JSON.stringify({done:false}); return JSON.stringify({done:true, json: st.data || null}); })();"

        fun parseMobilePlaylistHtml(playlistId: String, html: String): Pair<String, List<TrackItem>> {
            val titleMatch = Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE).find(html)
            val title = titleMatch?.groupValues?.getOrNull(1)
                ?.replace("| ВКонтакте", "")
                ?.replace("| VK", "")
                ?.trim()
                ?.ifBlank { "ВК Плейлист" } ?: "ВК Плейлист"

            val dataAudioRe = Regex("""data-audio="(\[[^\"]+\])"""")
            val entries = mutableListOf<JsonObject>()
            for (m in dataAudioRe.findAll(html)) {
                val decoded = m.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("&amp;", "&")
                    .replace("&#39;", "'")
                runCatching {
                    val tuple = json.parseToJsonElement(decoded).asArrOrNull() ?: return@runCatching
                    if (tuple.size >= 5) {
                        val id = "${tuple[1].asStrOrNull().orEmpty()}_${tuple[0].asStrOrNull().orEmpty()}"
                        val trTitle = tuple[3].asStrOrNull().orEmpty()
                        val trArtist = tuple[4].asStrOrNull().orEmpty()
                        val dur = if (tuple.size > 5) (tuple[5].asLongOrNull() ?: 0L) else 0L
                        val rawStream = tuple[2].asStrOrNull().orEmpty().trim()
                        val blocked = rawStream.isBlank()
                        entries += JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(id),
                                "title" to JsonPrimitive(trTitle),
                                "artist" to JsonPrimitive(trArtist),
                                "duration" to JsonPrimitive(dur),
                                "isBlocked" to JsonPrimitive(blocked),
                                "directStreamUrl" to JsonPrimitive(rawStream)
                            )
                        )
                    }
                }
            }
            if (entries.isNotEmpty()) {
                val wrapper = JsonObject(
                    mapOf(
                        "name" to JsonPrimitive(title),
                        "tracks" to JsonArray(entries)
                    )
                )
                return PlaylistParsers.parseVkScrapedJson(playlistId, wrapper.toString(), title)
            }
            return title to emptyList()
        }
    }
}
