package com.savewave.app.importer

import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URI
import java.util.UUID

class MultiPlatformImporter(private val client: OkHttpClient) {

    private val json = Json { ignoreUnknownKeys = true }
    private val nextDataRe = Regex("""<script\s+id="__NEXT_DATA__"[^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ldJsonRe = Regex("""<script\s+type="application/ld\+json"[^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    suspend fun unwrapShortLinkIfNeeded(rawUrl: String): String = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        val initial = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) trimmed else "https://$trimmed"
        val initialHost = runCatching { URI(initial).host }.getOrNull()
        if (!LinkResolver.isShortenerHost(initialHost)) return@withContext trimmed

        val noRedirect = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        var current = initial
        repeat(5) {
            if (!com.savewave.app.healer.AudioHealer.isSafePublicHttpsUrl(current, vkHostsOnly = false)) {
                return@withContext trimmed
            }
            val nextLoc = runCatching {
                val headReq = Request.Builder().url(current).head().build()
                val headLoc = noRedirect.newCall(headReq).execute().use { resp ->
                    if (resp.code in 300..399) resp.header("Location") else null
                }
                if (!headLoc.isNullOrBlank()) {
                    headLoc
                } else {
                    val getReq = Request.Builder()
                        .url(current)
                        .header("Range", "bytes=0-0")
                        .get()
                        .build()
                    noRedirect.newCall(getReq).execute().use { resp ->
                        if (resp.code in 300..399) resp.header("Location") else null
                    }
                }
            }.getOrNull() ?: return@withContext current

            val resolved = runCatching { URI(current).resolve(nextLoc.trim()).toString() }.getOrNull()
                ?: return@withContext current
            if (!com.savewave.app.healer.AudioHealer.isSafePublicHttpsUrl(resolved, vkHostsOnly = false)) {
                return@withContext current
            }
            current = resolved
            val curHost = runCatching { URI(current).host }.getOrNull()
            if (!LinkResolver.isShortenerHost(curHost)) return@withContext current
        }
        current
    }

    suspend fun importSpotify(link: ResolvedLink.Spotify): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val embedUrl = "https://open.spotify.com/embed/${link.kind}/${link.id}"
            val html = httpGet(embedUrl, desktopUa = true)
            val scriptMatch = nextDataRe.find(html)
                ?: error("Не удалось прочитать публичный плейлист Spotify (возможно, он приватный или изменилась разметка).")
            val playlistId = "sp_" + UUID.randomUUID().toString().take(8)
            val (name, tracks) = parseSpotifyEmbedJson(playlistId, scriptMatch.groupValues[1])
            require(tracks.isNotEmpty()) { "В плейлисте Spotify не найдено треков." }
            PlaylistEntry(playlistId, name, SourcePlatform.SPOTIFY, link.canonicalUrl) to tracks
        }
    }

    suspend fun importDeezer(link: ResolvedLink.Deezer): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val playlistId = "dz_" + UUID.randomUUID().toString().take(8)
            val metaBody = httpGet("https://api.deezer.com/${link.kind}/${link.id}")
            val metaObj = json.parseToJsonElement(metaBody).asObjOrNull()
                ?: error("Пустой ответ от Deezer API")
            if (metaObj["error"] != null) {
                val msg = metaObj["error"]?.asObjOrNull()?.get("message")?.asStrOrNull() ?: "Ошибка Deezer API"
                error(msg)
            }
            val title = metaObj["title"]?.asStrOrNull()?.takeIf { it.isNotBlank() } ?: "Deezer"
            val artistFallback = metaObj["artist"]?.asObjOrNull()?.get("name")?.asStrOrNull().orEmpty()
            val singleCover = metaObj["album"]?.asObjOrNull()?.get("cover_big")?.asStrOrNull()
                ?: metaObj["cover_big"]?.asStrOrNull()

            if (link.kind == "track") {
                val dur = (metaObj["duration"]?.asLongOrNull() ?: 0L).coerceAtLeast(0L)
                val album = metaObj["album"]?.asObjOrNull()?.get("title")?.asStrOrNull()
                val single = TrackItem(
                    id = "${playlistId}_dz_${link.id}",
                    playlistId = playlistId,
                    artist = artistFallback.ifBlank { "Unknown" },
                    title = title,
                    albumName = album,
                    durationSec = dur,
                    sourcePlatform = SourcePlatform.DEEZER,
                    originalAvailable = true,
                    coverUrl = singleCover,
                    status = TrackStatus.AVAILABLE_ORIGINAL
                )
                return@runCatching PlaylistEntry(playlistId, "$artistFallback - $title", SourcePlatform.DEEZER, link.canonicalUrl) to listOf(single)
            }

            val tracks = mutableListOf<TrackItem>()
            var nextUrl: String? = "https://api.deezer.com/${link.kind}/${link.id}/tracks?limit=100"
            var page = 0
            while (!nextUrl.isNullOrBlank() && page < 10) {
                if (!com.savewave.app.healer.AudioHealer.isSafePublicHttpsUrl(nextUrl, vkHostsOnly = false)) break
                val body = httpGet(nextUrl)
                val pageObj = json.parseToJsonElement(body).asObjOrNull() ?: break
                if (pageObj["error"] != null) break
                val dataArr = pageObj["data"]?.asArrOrNull() ?: break
                dataArr.forEach { el ->
                    val tr = el.asObjOrNull() ?: return@forEach
                    val trTitle = tr["title"]?.asStrOrNull()?.trim().orEmpty()
                    val trArtist = tr["artist"]?.asObjOrNull()?.get("name")?.asStrOrNull()?.trim()
                        ?.takeIf { it.isNotBlank() } ?: artistFallback.ifBlank { "Unknown" }
                    val dur = (tr["duration"]?.asLongOrNull() ?: 0L).coerceAtLeast(0L)
                    val trId = tr["id"]?.asStrOrNull().orEmpty()
                    val trCover = tr["album"]?.asObjOrNull()?.get("cover_big")?.asStrOrNull() ?: singleCover
                    val album = tr["album"]?.asObjOrNull()?.get("title")?.asStrOrNull()
                    if (trTitle.isNotBlank()) {
                        tracks += TrackItem(
                            id = if (trId.isNotBlank()) "${playlistId}_dz_$trId" else PlaylistParsers.stableTrackId(playlistId, trArtist, trTitle, tracks.size),
                            playlistId = playlistId,
                            artist = trArtist,
                            title = trTitle,
                            albumName = album,
                            durationSec = dur,
                            sourcePlatform = SourcePlatform.DEEZER,
                            originalAvailable = true,
                            coverUrl = trCover,
                            status = TrackStatus.AVAILABLE_ORIGINAL
                        )
                    }
                }
                nextUrl = pageObj["next"]?.asStrOrNull()
                page++
            }
            require(tracks.isNotEmpty()) { "В плейлисте Deezer не найдено треков." }
            PlaylistEntry(playlistId, title, SourcePlatform.DEEZER, link.canonicalUrl) to tracks
        }
    }

    suspend fun importNewPipeSingleTrack(
        url: String,
        platform: SourcePlatform
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val info = StreamInfo.getInfo(url)
            val rawTitle = info.name.orEmpty().trim()
            val uploader = info.uploaderName.orEmpty().replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
            val (artist, title) = if (rawTitle.contains(" - ") || rawTitle.contains(" — ")) {
                PlaylistParsers.splitArtistTitle(rawTitle)
            } else {
                uploader.ifBlank { "Unknown" } to rawTitle
            }
            require(title.isNotBlank()) { "Не удалось определить название трека." }
            val playlistId = (if (platform == SourcePlatform.YOUTUBE) "yt_" else "sc_") + UUID.randomUUID().toString().take(8)
            val cover = info.thumbnails.maxByOrNull { it.width }?.url?.takeIf { it.startsWith("https://") }
            val tr = TrackItem(
                id = PlaylistParsers.stableTrackId(playlistId, artist, title, 0),
                playlistId = playlistId,
                artist = artist,
                title = title,
                durationSec = info.duration.coerceAtLeast(0L),
                sourcePlatform = platform,
                originalAvailable = true,
                coverUrl = cover,
                status = TrackStatus.AVAILABLE_ORIGINAL,
                healedSource = if (platform == SourcePlatform.YOUTUBE) "YouTube" else "SoundCloud",
                healedUrl = url,
                matchConfidence = 1.0
            )
            PlaylistEntry(playlistId, "$artist - $title", platform, url) to listOf(tr)
        }
    }

    suspend fun importBandcamp(link: ResolvedLink.Bandcamp): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val html = httpGet(link.canonicalUrl, desktopUa = true)
            val playlistId = "bc_" + UUID.randomUUID().toString().take(8)
            val (name, tracks) = parseBandcampHtml(playlistId, html)
            require(tracks.isNotEmpty()) { "Треки Bandcamp не найдены (возможно, релиз доступен только по предзаказу)." }
            PlaylistEntry(playlistId, name, SourcePlatform.BANDCAMP, link.canonicalUrl) to tracks
        }
    }

    fun parseBandcampHtml(playlistId: String, html: String): Pair<String, List<TrackItem>> {
        val m = Regex("""data-tralbum="([^"]+)"""").find(html) ?: return "Bandcamp" to emptyList()
        val unescaped = m.groupValues[1]
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        val obj = runCatching { json.parseToJsonElement(unescaped).asObjOrNull() }.getOrNull()
            ?: return "Bandcamp" to emptyList()
        val artist = obj["artist"]?.asStrOrNull()?.trim().orEmpty().ifBlank { "Bandcamp Artist" }
        val albumTitle = obj["current"]?.asObjOrNull()?.get("title")?.asStrOrNull()?.trim().orEmpty().ifBlank { "Bandcamp" }
        val artId = obj["art_id"]?.asStrOrNull()?.trim()
        val coverUrl = artId?.takeIf { it.all { ch -> ch.isDigit() } }?.let { "https://f4.bcbits.com/img/a${it}_10.jpg" }
        val trackInfo = obj["trackinfo"]?.asArrOrNull() ?: return albumTitle to emptyList()
        val tracks = mutableListOf<TrackItem>()
        trackInfo.forEachIndexed { idx, el ->
            val t = el.asObjOrNull() ?: return@forEachIndexed
            val title = t["title"]?.asStrOrNull()?.trim().orEmpty()
            if (title.isBlank()) return@forEachIndexed
            val durSec = (t["duration"]?.asStrOrNull()?.toDoubleOrNull() ?: 0.0).toLong().coerceAtLeast(0L)
            val fileObj = t["file"]?.asObjOrNull()
            val rawMp3 = fileObj?.get("mp3-v0")?.asStrOrNull()
                ?: fileObj?.get("mp3-128")?.asStrOrNull()
            val mp3Url = rawMp3?.let { if (it.startsWith("//")) "https:$it" else it }
                ?.takeIf { it.startsWith("https://") }
            tracks += TrackItem(
                id = PlaylistParsers.stableTrackId(playlistId, artist, title, idx),
                playlistId = playlistId,
                artist = artist,
                title = title,
                albumName = albumTitle,
                durationSec = durSec,
                sourcePlatform = SourcePlatform.BANDCAMP,
                originalAvailable = mp3Url != null,
                directStreamUrl = mp3Url,
                coverUrl = coverUrl,
                status = if (mp3Url != null) TrackStatus.AVAILABLE_ORIGINAL else TrackStatus.BLOCKED_NEEDS_HEAL
            )
        }
        return "$artist — $albumTitle" to tracks
    }

    suspend fun importNewPipePlaylist(
        url: String,
        platform: SourcePlatform
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val service: StreamingService = when (platform) {
                SourcePlatform.YOUTUBE -> ServiceList.YouTube
                SourcePlatform.SOUNDCLOUD -> ServiceList.SoundCloud
                else -> error("Неподдерживаемый экстрактор для $platform")
            }
            val extractor = service.getPlaylistExtractor(url)
            extractor.fetchPage()
            val playlistName = extractor.name.orEmpty().trim().ifBlank {
                if (platform == SourcePlatform.YOUTUBE) "YouTube Плейлист" else "SoundCloud Плейлист"
            }
            val playlistId = (if (platform == SourcePlatform.YOUTUBE) "yt_" else "sc_") + UUID.randomUUID().toString().take(8)
            val tracks = mutableListOf<TrackItem>()

            var page = extractor.initialPage
            var hops = 0
            while (hops < 10 && tracks.size < 1000) {
                for (item in page.items.filterIsInstance<StreamInfoItem>()) {
                    val rawTitle = item.name.orEmpty().trim()
                    val uploader = item.uploaderName.orEmpty().replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
                    val (artist, title) = if (rawTitle.contains(" - ") || rawTitle.contains(" — ")) {
                        PlaylistParsers.splitArtistTitle(rawTitle)
                    } else {
                        uploader.ifBlank { "Unknown" } to rawTitle
                    }
                    if (title.isBlank()) continue
                    val itemUrl = item.url.orEmpty()
                    tracks += TrackItem(
                        id = PlaylistParsers.stableTrackId(playlistId, artist, title, tracks.size),
                        playlistId = playlistId,
                        artist = artist,
                        title = title,
                        durationSec = item.duration.coerceAtLeast(0L),
                        sourcePlatform = platform,
                        originalAvailable = true,
                        status = TrackStatus.AVAILABLE_ORIGINAL,
                        healedSource = if (platform == SourcePlatform.YOUTUBE) "YouTube" else "SoundCloud",
                        healedUrl = itemUrl.takeIf { it.startsWith("https://") },
                        matchConfidence = 1.0
                    )
                }
                if (!page.hasNextPage() || page.nextPage == null) break
                page = extractor.getPage(page.nextPage)
                hops++
            }
            require(tracks.isNotEmpty()) { "В плейлисте не найдено треков." }
            PlaylistEntry(playlistId, playlistName, platform, url) to tracks
        }
    }

    suspend fun importAppleMusic(link: ResolvedLink.AppleMusic): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        runCatching {
            val html = httpGet(link.canonicalUrl, desktopUa = true)
            val playlistId = "am_" + UUID.randomUUID().toString().take(8)
            val tracks = mutableListOf<TrackItem>()
            var playlistName = "Apple Music"

            for (m in ldJsonRe.findAll(html)) {
                runCatching {
                    val el = json.parseToJsonElement(m.groupValues[1].trim())
                    val parsed = parseAppleLdJson(playlistId, el, link.songId)
                    if (parsed.second.isNotEmpty()) {
                        playlistName = parsed.first
                        tracks += parsed.second
                    }
                }
                if (tracks.isNotEmpty()) break
            }
            require(tracks.isNotEmpty()) {
                "Не удалось извлечь треки из Apple Music (Apple часто закрывает публичный HTML от парсинга). Попробуйте скопировать список текстом или через TuneMyMusic/CSV."
            }
            PlaylistEntry(playlistId, playlistName, SourcePlatform.APPLE_MUSIC, link.canonicalUrl) to tracks
        }
    }

    fun parseSpotifyEmbedJson(playlistId: String, jsonText: String): Pair<String, List<TrackItem>> {
        val root = json.parseToJsonElement(jsonText).asObjOrNull() ?: return "Spotify" to emptyList()
        val entity = root["props"]?.asObjOrNull()
            ?.get("pageProps")?.asObjOrNull()
            ?.get("state")?.asObjOrNull()
            ?.get("data")?.asObjOrNull()
            ?.get("entity")?.asObjOrNull()
            ?: return "Spotify" to emptyList()

        val name = entity["name"]?.asStrOrNull()
            ?: entity["title"]?.asStrOrNull()
            ?: "Spotify"
        val cover = entity["coverArt"]?.asObjOrNull()?.get("sources")?.asArrOrNull()
            ?.firstOrNull()?.asObjOrNull()?.get("url")?.asStrOrNull()
        val trackList = entity["trackList"]?.asArrOrNull()
        if (trackList == null) {
            val singleTitle = entity["title"]?.asStrOrNull()?.trim() ?: entity["name"]?.asStrOrNull()?.trim()
            val singleArtists = entity["artists"]?.asArrOrNull()
                ?.mapNotNull { it.asObjOrNull()?.get("name")?.asStrOrNull() }
                ?.joinToString(", ")
                ?.takeIf { it.isNotBlank() }
                ?: entity["subtitle"]?.asStrOrNull()?.trim().orEmpty().ifBlank { "Unknown" }
            val durSec = ((entity["duration"]?.asLongOrNull() ?: 0L) / 1000L).coerceAtLeast(0L)
            if (!singleTitle.isNullOrBlank()) {
                return name to listOf(
                    TrackItem(
                        id = PlaylistParsers.stableTrackId(playlistId, singleArtists, singleTitle, 0),
                        playlistId = playlistId,
                        artist = singleArtists,
                        title = singleTitle,
                        durationSec = durSec,
                        sourcePlatform = SourcePlatform.SPOTIFY,
                        originalAvailable = true,
                        coverUrl = cover,
                        status = TrackStatus.AVAILABLE_ORIGINAL
                    )
                )
            }
            return name to emptyList()
        }
        val tracks = mutableListOf<TrackItem>()

        trackList.forEachIndexed { idx, el ->
            val obj = el.asObjOrNull() ?: return@forEachIndexed
            val title = obj["title"]?.asStrOrNull()?.trim().orEmpty()
            val artist = obj["subtitle"]?.asStrOrNull()?.trim().orEmpty().ifBlank { "Unknown" }
            val durSec = ((obj["duration"]?.asLongOrNull() ?: 0L) / 1000L).coerceAtLeast(0L)
            if (title.isNotBlank()) {
                tracks += TrackItem(
                    id = PlaylistParsers.stableTrackId(playlistId, artist, title, idx),
                    playlistId = playlistId,
                    artist = artist,
                    title = title,
                    durationSec = durSec,
                    sourcePlatform = SourcePlatform.SPOTIFY,
                    originalAvailable = true,
                    coverUrl = cover,
                    status = TrackStatus.AVAILABLE_ORIGINAL
                )
            }
        }
        return name to tracks
    }

    fun parseAppleLdJson(playlistId: String, element: JsonElement, targetSongId: String? = null): Pair<String, List<TrackItem>> {
        val obj = element.asObjOrNull() ?: return "Apple Music" to emptyList()
        val name = obj["name"]?.asStrOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: "Apple Music"
        val rawTracks = obj["track"]?.asArrOrNull() ?: return name to emptyList()
        val allTracks = mutableListOf<TrackItem>()
        var matchedTrack: TrackItem? = null
        rawTracks.forEachIndexed { idx, el ->
            val tr = el.asObjOrNull() ?: return@forEachIndexed
            val title = tr["name"]?.asStrOrNull()?.trim().orEmpty()
            val byArtist = tr["byArtist"]
            val artist = when {
                byArtist?.asObjOrNull() != null -> byArtist.asObjOrNull()?.get("name")?.asStrOrNull().orEmpty()
                byArtist?.asArrOrNull() != null -> byArtist.asArrOrNull()!!
                    .mapNotNull { it.asObjOrNull()?.get("name")?.asStrOrNull() }
                    .joinToString(", ")
                else -> ""
            }.trim().ifBlank { "Unknown" }
            if (title.isNotBlank()) {
                val item = TrackItem(
                    id = PlaylistParsers.stableTrackId(playlistId, artist, title, idx),
                    playlistId = playlistId,
                    artist = artist,
                    title = title,
                    durationSec = 0L,
                    sourcePlatform = SourcePlatform.APPLE_MUSIC,
                    originalAvailable = true,
                    status = TrackStatus.AVAILABLE_ORIGINAL
                )
                allTracks += item
                if (!targetSongId.isNullOrBlank() && matchedTrack == null) {
                    val trUrl = (tr["url"]?.asStrOrNull() ?: tr["@id"]?.asStrOrNull()).orEmpty()
                    if (trUrl.contains("i=$targetSongId") || trUrl.trimEnd('/').endsWith("/$targetSongId")) {
                        matchedTrack = item
                    }
                }
            }
        }
        val selected = matchedTrack?.let { listOf(it) } ?: allTracks
        return name to selected
    }

    private fun httpGet(url: String, desktopUa: Boolean = false): String {
        val ua = if (desktopUa) {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
        } else {
            "TuneArk/1.0"
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Сервис ответил HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }
}
