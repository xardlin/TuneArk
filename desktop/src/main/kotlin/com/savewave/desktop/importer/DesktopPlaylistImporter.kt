package com.savewave.desktop.importer

import com.savewave.app.healer.TrackMatcher
import com.savewave.app.importer.CueSheetParser
import com.savewave.app.importer.LinkResolver
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.importer.ResolvedLink
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.network.OkHttpDownloader
import com.savewave.app.network.UrlSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Desktop link & M3U/CUE playlist importer reusing :core parsers/importers.
 * Lazily initializes NewPipe once off the UI thread.
 */
class DesktopPlaylistImporter(
    private val httpClient: OkHttpClient = defaultClient()
) {
    private val ymImporter = YandexMusicImporter(httpClient)
    private val vkImporter = VkPlaylistImporter(httpClient)
    private val multiImporter = MultiPlatformImporter(httpClient)

    private fun ensureNewPipe() {
        if (newPipeInitialized) return
        synchronized(initLock) {
            if (!newPipeInitialized) {
                NewPipe.init(OkHttpDownloader(httpClient))
                newPipeInitialized = true
            }
        }
    }

    suspend fun importUrl(
        rawUrl: String,
        ymOAuthToken: String = ""
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        try {
            val trimmed = rawUrl.trim()
            if (trimmed.equals("likes", ignoreCase = true)) {
                val (pl, rawTracks) = ymImporter.importFromUrlOrLikes("likes", ymOAuthToken.trim()).getOrThrow()
                val deduped = dedupeTracks(rawTracks)
                require(deduped.isNotEmpty()) { "В «Мне нравится» не найдено треков" }
                return@withContext Result.success(pl to deduped)
            }
            require(trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
                "Укажите HTTPS-ссылку на плейлист или трек (или «likes» с токеном ЯМ)"
            }
            require(UrlSafety.isSafePublicHttpsUrl(trimmed, vkHostsOnly = false)) {
                "Разрешены только публичные HTTPS-ссылки"
            }
            val unwrapped = multiImporter.unwrapShortLinkIfNeeded(trimmed)
            require(UrlSafety.isSafePublicHttpsUrl(unwrapped, vkHostsOnly = false)) {
                "Разрешены только публичные HTTPS-ссылки"
            }
            val resolved: ResolvedLink = LinkResolver.resolve(unwrapped).getOrThrow()

            val res: Result<Pair<PlaylistEntry, List<TrackItem>>> = when (resolved) {
                is ResolvedLink.VkPlaylist -> vkImporter.importPublicUrl(resolved.canonicalUrl)
                is ResolvedLink.YandexMusic -> ymImporter.importFromUrlOrLikes(resolved.canonicalUrl, ymOAuthToken.trim())
                is ResolvedLink.Spotify -> multiImporter.importSpotify(resolved)
                is ResolvedLink.Deezer -> multiImporter.importDeezer(resolved)
                is ResolvedLink.AppleMusic -> multiImporter.importAppleMusic(resolved)
                is ResolvedLink.Bandcamp -> multiImporter.importBandcamp(resolved)
                is ResolvedLink.YouTubePlaylist -> {
                    ensureNewPipe()
                    multiImporter.importNewPipePlaylist(resolved.canonicalUrl, SourcePlatform.YOUTUBE)
                }
                is ResolvedLink.YouTubeTrack -> {
                    ensureNewPipe()
                    multiImporter.importNewPipeSingleTrack(resolved.canonicalUrl, SourcePlatform.YOUTUBE)
                }
                is ResolvedLink.SoundCloudSet -> {
                    ensureNewPipe()
                    multiImporter.importNewPipePlaylist(resolved.canonicalUrl, SourcePlatform.SOUNDCLOUD)
                }
                is ResolvedLink.SoundCloudTrack -> {
                    ensureNewPipe()
                    multiImporter.importNewPipeSingleTrack(resolved.canonicalUrl, SourcePlatform.SOUNDCLOUD)
                }
                else -> Result.failure(IllegalArgumentException("Платформа ${resolved.platform.name} на Desktop пока не поддерживается"))
            }
            val (pl, rawTracks) = res.getOrThrow()
            val deduped = dedupeTracks(rawTracks)
            require(deduped.isNotEmpty()) { "В плейлисте не найдено треков" }
            Result.success(pl to deduped)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun importPlaylistFile(file: File): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        try {
            require(file.isFile && file.length() in 1..MAX_PLAYLIST_FILE_BYTES) { "Файл плейлиста пуст или слишком велик" }
            val ext = file.extension.lowercase()
            if (ext == "cue") {
                val decoded = CueSheetParser.decodeCueBytes(file.readBytes())
                val parsed = CueSheetParser.parse(decoded, fallbackName = file.nameWithoutExtension)
                val tracks = dedupeTracks(parsed.tracks)
                require(tracks.isNotEmpty()) { "CUE не содержит треков" }
                return@withContext Result.success(parsed.playlist to tracks)
            }
            val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            val pid = "m3u_" + UUID.randomUUID().toString().take(8)
            val tracks = dedupeTracks(resolveM3uLocalPaths(file.parentFile, text, pid))
            require(tracks.isNotEmpty()) { "Файл не содержит распознанных треков" }
            val entry = PlaylistEntry(id = pid, name = file.nameWithoutExtension.ifBlank { "M3U Плейлист" }, sourcePlatform = SourcePlatform.M3U)
            Result.success(entry to tracks)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun importTextList(
        playlistName: String,
        rawText: String
    ): Result<Pair<PlaylistEntry, List<TrackItem>>> = withContext(Dispatchers.IO) {
        try {
            val pid = "txt_" + UUID.randomUUID().toString().take(8)
            val parsed = PlaylistParsers.parseM3uOrText(pid, rawText, SourcePlatform.MANUAL)
            val tracks = dedupeTracks(parsed)
            require(tracks.isNotEmpty()) { "В списке не распознано ни одного трека (формат: Исполнитель - Название)" }
            val cleanName = playlistName.trim().ifBlank { "Импортированный список" }.take(80)
            val entry = PlaylistEntry(id = pid, name = cleanName, sourcePlatform = SourcePlatform.MANUAL)
            Result.success(entry to tracks)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun parseVkExtractedJson(rawJson: String): Result<Pair<PlaylistEntry, List<TrackItem>>> = runCatching {
        val pid = "vk_" + UUID.randomUUID().toString().take(8)
        val (name, parsedTracks) = PlaylistParsers.parseVkScrapedJson(pid, rawJson)
        val deduped = dedupeTracks(parsedTracks)
        require(deduped.isNotEmpty()) { "В аккаунте ВК не найдено аудиозаписей" }
        val entry = PlaylistEntry(id = pid, name = name.ifBlank { "Аудиозаписи ВК" }, sourcePlatform = SourcePlatform.VK, sourceUrl = "desktop-cdp")
        entry to deduped
    }

    private fun resolveM3uLocalPaths(baseDir: File?, rawText: String, playlistId: String): List<TrackItem> {
        val items = mutableListOf<TrackItem>()
        var pendingDuration = 0L
        var pendingLabel: String? = null
        var idx = 0

        fun emitEntry(label: String, duration: Long, localFile: File?): TrackItem {
            val (artist, title) = PlaylistParsers.splitArtistTitle(label)
            val safeTitle = title.ifBlank { localFile?.nameWithoutExtension ?: "Без названия" }
            val ready = localFile != null && localFile.isFile
            return TrackItem(
                id = PlaylistParsers.stableTrackId(playlistId, artist, safeTitle, idx++),
                playlistId = playlistId,
                artist = artist,
                title = safeTitle,
                durationSec = duration.coerceAtLeast(0L),
                sourcePlatform = SourcePlatform.M3U,
                originalAvailable = ready,
                localPath = localFile?.takeIf { ready }?.absolutePath,
                localExt = localFile?.takeIf { ready }?.extension?.lowercase(),
                status = if (ready) TrackStatus.READY_OFFLINE else TrackStatus.BLOCKED_NEEDS_HEAL
            )
        }

        for (rawLine in rawText.lines()) {
            val line = rawLine.trim()
            if (line.isBlank() || line.startsWith("#EXTM3U", ignoreCase = true)) continue
            val extMatch = EXTINF_RE.matchEntire(line)
            if (extMatch != null) {
                pendingLabel?.let { prev -> items += emitEntry(prev, pendingDuration, null) }
                pendingDuration = extMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                pendingLabel = extMatch.groupValues[2].trim().takeIf { it.isNotBlank() }
                continue
            }
            if (line.startsWith("#")) continue

            val isHttp = line.startsWith("http://", ignoreCase = true) || line.startsWith("https://", ignoreCase = true)
            if (isHttp) {
                pendingLabel?.let { label -> items += emitEntry(label, pendingDuration, null) }
                pendingLabel = null
                pendingDuration = 0L
                continue
            }

            val localFile = runCatching {
                when {
                    line.startsWith("file://", ignoreCase = true) -> File(URI(line))
                    File(line).isAbsolute -> File(line)
                    baseDir != null -> File(baseDir, line)
                    else -> File(line)
                }
            }.getOrNull()?.takeIf { it.isFile }

            when {
                localFile != null -> {
                    val label = pendingLabel ?: localFile.nameWithoutExtension
                    items += emitEntry(label, pendingDuration, localFile)
                }
                pendingLabel != null -> items += emitEntry(pendingLabel!!, pendingDuration, null)
                MEDIA_EXTS.none { line.endsWith(it, ignoreCase = true) } -> items += emitEntry(line, pendingDuration, null)
            }
            pendingLabel = null
            pendingDuration = 0L
        }
        pendingLabel?.let { last -> items += emitEntry(last, pendingDuration, null) }
        return items
    }

    private fun dedupeTracks(tracks: List<TrackItem>): List<TrackItem> =
        tracks.distinctBy {
            val key = "${TrackMatcher.normalize(it.artist)}|${TrackMatcher.normalize(it.title)}"
            if (key == "|") it.id else key
        }

    companion object {
        const val YANDEX_OAUTH_URL =
            "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d"
        const val VK_MUSIC_URL = "https://vk.com/music"
        private const val MAX_PLAYLIST_FILE_BYTES = 5 * 1024 * 1024L
        private val EXTINF_RE = Regex("""^#EXTINF:(-?\d+)\s*,(.*)$""")
        private val ACCESS_TOKEN_RE = Regex("""(?:^|[#?&])access_token=([^&#\s]+)""")
        private val MEDIA_EXTS = listOf(".mp3", ".m4a", ".opus", ".flac", ".ogg", ".wav", ".aac", ".webm", ".m4b", ".m3u", ".m3u8")
        private val initLock = Any()
        @Volatile private var newPipeInitialized = false

        /**
         * Extracts a Yandex OAuth token from either a pasted browser redirect URL
         * (`https://music.yandex.ru/#access_token=...`) or a raw token string.
         */
        fun extractYandexOAuthToken(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return null
            val m = ACCESS_TOKEN_RE.find(trimmed)
            if (m != null) {
                val decoded = runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }
                    .getOrDefault(m.groupValues[1]).trim()
                return decoded.takeIf { it.length >= 16 }
            }
            val looksLikeUrl = trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.contains("://")
            if (looksLikeUrl || trimmed.any { it.isWhitespace() }) return null
            return trimmed.takeIf { it.length >= 16 }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                    .build()
                chain.proceed(req)
            }
            .build()
    }
}
