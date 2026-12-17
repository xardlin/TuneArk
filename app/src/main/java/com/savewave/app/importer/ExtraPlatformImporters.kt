package com.savewave.app.importer

import com.savewave.app.healer.AudioHealer
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.network.SafeHttpTransfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID

/**
 * Metadata-first importers for Zvuk, PromoDJ, public Telegram channel previews (t.me/s/...),
 * and TikTok (official oEmbed + OG fallback). Always degrades gracefully without brittle DOM scraping.
 */
class ExtraPlatformImporters(private val client: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val ldJsonRe = Regex("""<script\s+type="application/ld\+json"[^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val metaTagRe = Regex("""<meta\s+[^>]*?(?:property|name)=["']([^"']+)["'][^>]*?content=["']([^"']*)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val metaTagRevRe = Regex("""<meta\s+[^>]*?content=["']([^"']*)["'][^>]*?(?:property|name)=["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val titleTagRe = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val tgDocTitleRe = Regex("""class="[^"]*tgme_widget_message_document_title[^"]*"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val tgTextRe = Regex("""class="[^"]*tgme_widget_message_text[^"]*"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val htmlTagRe = Regex("""<[^>]+>""")

    suspend fun importZvuk(link: ResolvedLink.Zvuk): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val html = httpGet(link.canonicalUrl)
            val pid = "zv_" + UUID.randomUUID().toString().take(8)
            val (name, tracks) = parseZvukHtml(pid, html)
            require(tracks.isNotEmpty()) { "Не удалось прочитать метаданные Звук (проверьте публичность ссылки)." }
            PlaylistEntry(pid, name, SourcePlatform.ZVUK, link.canonicalUrl) to tracks
        }
    }

    fun parseZvukHtml(playlistId: String, html: String): Pair<String, List<TrackItem>> {
        val tracks = mutableListOf<TrackItem>()
        var plName = "Звук"
        val og = extractMetaMap(html)
        val ogCover = og["og:image"]?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }

        for (m in ldJsonRe.findAll(html)) {
            runCatching {
                val obj = json.parseToJsonElement(m.groupValues[1].trim()).asObjOrNull() ?: return@runCatching
                val name = obj["name"]?.asStrOrNull()?.trim().orEmpty()
                if (name.isNotBlank()) plName = name
                val rawTrackArr = obj["track"]?.asArrOrNull()
                if (rawTrackArr != null) {
                    rawTrackArr.forEachIndexed { idx, el ->
                        val tr = el.asObjOrNull() ?: return@forEachIndexed
                        val tTitle = tr["name"]?.asStrOrNull()?.trim().orEmpty()
                        val by = extractArtistNames(tr["byArtist"])
                            ?: extractArtistNames(obj["byArtist"])
                            ?: ""
                        if (tTitle.isNotBlank()) {
                            val artist = by.trim().ifBlank { "Звук" }
                            tracks += TrackItem(
                                id = PlaylistParsers.stableTrackId(playlistId, artist, tTitle, idx),
                                playlistId = playlistId,
                                artist = artist,
                                title = tTitle,
                                albumName = plName,
                                sourcePlatform = SourcePlatform.ZVUK,
                                originalAvailable = true,
                                coverUrl = ogCover,
                                status = TrackStatus.AVAILABLE_ORIGINAL
                            )
                        }
                    }
                } else if (name.isNotBlank()) {
                    val artist = extractArtistNames(obj["byArtist"]).orEmpty().ifBlank { "" }
                    if (artist.isNotBlank()) {
                        tracks += TrackItem(
                            id = PlaylistParsers.stableTrackId(playlistId, artist, name, 0),
                            playlistId = playlistId,
                            artist = artist,
                            title = name,
                            sourcePlatform = SourcePlatform.ZVUK,
                            originalAvailable = true,
                            coverUrl = ogCover,
                            status = TrackStatus.AVAILABLE_ORIGINAL
                        )
                    }
                }
            }
            if (tracks.isNotEmpty()) break
        }

        if (tracks.isEmpty()) {
            val rawTitle = og["og:title"].orEmpty().ifBlank { extractPageTitle(html) }
                .replace(Regex("""\s*[—–|-]\s*Звук.*$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""^Слушать\s+""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (rawTitle.isNotBlank()) {
                val (artist, title) = PlaylistParsers.splitArtistTitle(rawTitle)
                if (title.isNotBlank()) {
                    plName = rawTitle
                    tracks += TrackItem(
                        id = PlaylistParsers.stableTrackId(playlistId, artist, title, 0),
                        playlistId = playlistId,
                        artist = artist,
                        title = title,
                        sourcePlatform = SourcePlatform.ZVUK,
                        originalAvailable = true,
                        coverUrl = ogCover,
                        status = TrackStatus.AVAILABLE_ORIGINAL
                    )
                }
            }
        }
        return plName to tracks
    }

    suspend fun importPromoDj(link: ResolvedLink.PromoDj): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val html = httpGet(link.canonicalUrl)
            val pid = "pdj_" + UUID.randomUUID().toString().take(8)
            val (name, tracks) = parsePromoDjHtml(pid, html)
            require(tracks.isNotEmpty()) { "На странице PromoDJ не найдено аудио-метаданных." }
            PlaylistEntry(pid, name, SourcePlatform.PROMODJ, link.canonicalUrl) to tracks
        }
    }

    fun parsePromoDjHtml(playlistId: String, html: String): Pair<String, List<TrackItem>> {
        val og = extractMetaMap(html)
        val rawTitle = og["og:title"].orEmpty().ifBlank { extractPageTitle(html) }
            .replace(Regex("""\s*[—–|-]\s*PROMODJ.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (rawTitle.isBlank()) return "PromoDJ" to emptyList()
        val (artist, title) = PlaylistParsers.splitArtistTitle(rawTitle)
        val cover = og["og:image"]?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
        val audioUrl = og["og:audio"]?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
        val item = TrackItem(
            id = PlaylistParsers.stableTrackId(playlistId, artist, title, 0),
            playlistId = playlistId,
            artist = artist,
            title = title,
            sourcePlatform = SourcePlatform.PROMODJ,
            originalAvailable = true,
            directStreamUrl = audioUrl,
            coverUrl = cover,
            status = TrackStatus.AVAILABLE_ORIGINAL
        )
        return rawTitle to listOf(item)
    }

    suspend fun importTelegramChannel(link: ResolvedLink.TelegramChannel): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val html = httpGet(link.canonicalUrl)
            val pid = "tg_" + UUID.randomUUID().toString().take(8)
            val (name, tracks) = parseTelegramChannelHtml(pid, link.channel, html)
            require(tracks.isNotEmpty()) { "В публичных постах @${link.channel} не найдено названий треков." }
            PlaylistEntry(pid, name, SourcePlatform.TELEGRAM, link.canonicalUrl) to tracks
        }
    }

    fun parseTelegramChannelHtml(playlistId: String, channel: String, html: String): Pair<String, List<TrackItem>> {
        val og = extractMetaMap(html)
        val title = og["og:title"]?.trim()?.takeIf { it.isNotBlank() } ?: "Telegram @$channel"
        val found = LinkedHashMap<String, Pair<String, String>>()

        fun tryAddCandidate(raw: String) {
            val cleaned = cleanHtmlText(raw)
                .replace(Regex("""\.(mp3|flac|m4a|ogg|wav|opus)$""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (cleaned.length !in 4..140) return
            if (!cleaned.contains(" - ") && !cleaned.contains(" — ") && !cleaned.contains(" – ")) return
            if (cleaned.startsWith("http", ignoreCase = true)) return
            val (artist, trackTitle) = PlaylistParsers.splitArtistTitle(cleaned)
            if (artist != "Неизвестный исполнитель" && trackTitle.isNotBlank() && artist.length <= 60 && trackTitle.length <= 80) {
                val key = "${artist.lowercase()}|${trackTitle.lowercase()}"
                found.putIfAbsent(key, artist to trackTitle)
            }
        }

        tgDocTitleRe.findAll(html).forEach { m -> tryAddCandidate(m.groupValues[1]) }
        tgTextRe.findAll(html).forEach { m ->
            val block = m.groupValues[1].replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            block.lines().forEach { line -> tryAddCandidate(line) }
        }

        val tracks = found.values.take(100).mapIndexed { idx, (artist, trackTitle) ->
            TrackItem(
                id = PlaylistParsers.stableTrackId(playlistId, artist, trackTitle, idx),
                playlistId = playlistId,
                artist = artist,
                title = trackTitle,
                sourcePlatform = SourcePlatform.TELEGRAM,
                originalAvailable = true,
                status = TrackStatus.AVAILABLE_ORIGINAL
            )
        }
        return title to tracks
    }

    suspend fun importTikTok(link: ResolvedLink.TikTok): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val oembedUrl = "https://www.tiktok.com/oembed".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("url", link.canonicalUrl)
                .build()
                .toString()
            val body = runCatching { httpGet(oembedUrl) }.getOrNull()
            val pid = "tt_" + UUID.randomUUID().toString().take(8)
            val tracks = if (!body.isNullOrBlank()) {
                parseTikTokOembedJson(pid, body)
            } else emptyList()
            require(tracks.isNotEmpty()) { "Не удалось получить название трека из TikTok — попробуйте поиск вручную." }
            val first = tracks.first()
            PlaylistEntry(pid, "TikTok: ${first.title}", SourcePlatform.TIKTOK, link.canonicalUrl) to tracks
        }
    }

    fun parseTikTokOembedJson(playlistId: String, rawJson: String): List<TrackItem> {
        val obj = runCatching { json.parseToJsonElement(rawJson).asObjOrNull() }.getOrNull() ?: return emptyList()
        val rawTitle = obj["title"]?.asStrOrNull()?.trim().orEmpty()
            .replace(Regex("""#\S+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val author = obj["author_name"]?.asStrOrNull()?.trim().orEmpty()
        val cover = obj["thumbnail_url"]?.asStrOrNull()?.takeIf { AudioHealer.isSafePublicHttpsUrl(it, false) }
        val (artist, title) = if (rawTitle.contains(" - ") || rawTitle.contains(" — ")) {
            PlaylistParsers.splitArtistTitle(rawTitle)
        } else {
            (author.ifBlank { "TikTok" }) to rawTitle.ifBlank { author }
        }
        if (title.isBlank()) return emptyList()
        return listOf(
            TrackItem(
                id = PlaylistParsers.stableTrackId(playlistId, artist, title, 0),
                playlistId = playlistId,
                artist = artist,
                title = title,
                sourcePlatform = SourcePlatform.TIKTOK,
                originalAvailable = true,
                coverUrl = cover,
                status = TrackStatus.AVAILABLE_ORIGINAL
            )
        )
    }

    private fun extractMetaMap(html: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        metaTagRe.findAll(html).forEach { m ->
            val k = m.groupValues[1].lowercase().trim()
            val v = unescapeHtml(m.groupValues[2].trim())
            if (k.isNotBlank() && v.isNotBlank()) map.putIfAbsent(k, v)
        }
        metaTagRevRe.findAll(html).forEach { m ->
            val v = unescapeHtml(m.groupValues[1].trim())
            val k = m.groupValues[2].lowercase().trim()
            if (k.isNotBlank() && v.isNotBlank()) map.putIfAbsent(k, v)
        }
        return map
    }

    private fun extractPageTitle(html: String): String =
        titleTagRe.find(html)?.groupValues?.getOrNull(1)?.let { cleanHtmlText(it) }.orEmpty()

    private fun cleanHtmlText(raw: String): String =
        unescapeHtml(htmlTagRe.replace(raw, "")).replace(Regex("""\s+"""), " ").trim()

    private fun extractArtistNames(el: JsonElement?): String? {
        if (el == null) return null
        el.asObjOrNull()?.get("name")?.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        el.asArrOrNull()?.let { arr ->
            val joined = arr.mapNotNull { item ->
                item.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }
                    ?: item.asObjOrNull()?.get("name")?.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }
            }.joinToString(", ")
            if (joined.isNotBlank()) return joined
        }
        return el.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun unescapeHtml(raw: String): String {
        val basic = raw
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
        val dec = Regex("""&#(\d{2,6});""").replace(basic) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
        return Regex("""&#x([0-9a-fA-F]{2,6});""").replace(dec) { m ->
            m.groupValues[1].toIntOrNull(16)?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
    }

    private fun httpGet(url: String): String {
        var current = url
        for (hop in 0..5) {
            require(AudioHealer.isSafePublicHttpsUrl(current, vkHostsOnly = false)) { "Небезопасный адрес" }
            val safeClient = SafeHttpTransfer.buildClientForUrl(client, current, 8L, 12L, 15L)
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
                .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                .build()
            var nextRedirect: String? = null
            safeClient.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location") ?: error("Редирект без Location")
                    nextRedirect = resp.request.url.resolve(loc)?.toString() ?: error("Некорректный редирект")
                    return@use
                }
                if (!resp.isSuccessful) error("Сервис ответил HTTP ${resp.code}")
                val body = resp.body ?: return ""
                if (body.contentLength() > 2 * 1024 * 1024L) error("Страница слишком большая")
                val bytes = body.byteStream().use { inp ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        total += r
                        if (total > 2 * 1024 * 1024) error("Страница слишком большая")
                        out.write(buf, 0, r)
                    }
                    out.toByteArray()
                }
                return String(bytes, Charsets.UTF_8)
            }
            if (nextRedirect != null) current = nextRedirect!!
        }
        error("Превышен лимит редиректов")
    }
}
