package com.savewave.app.importer

import com.savewave.app.model.SourcePlatform
import java.net.URI
import java.net.URLDecoder

sealed class ResolvedLink {
    abstract val platform: SourcePlatform
    abstract val canonicalUrl: String

    data class VkPlaylist(override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.VK
    }

    data class YandexMusic(override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.YANDEX_MUSIC
    }

    data class Spotify(val kind: String, val id: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.SPOTIFY
    }

    data class Deezer(val kind: String, val id: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.DEEZER
    }

    data class YouTubePlaylist(val listId: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.YOUTUBE
    }

    data class YouTubeTrack(val videoId: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.YOUTUBE
    }

    data class SoundCloudSet(override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.SOUNDCLOUD
    }

    data class SoundCloudTrack(override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.SOUNDCLOUD
    }

    data class AppleMusic(val kind: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.APPLE_MUSIC
    }

    data class Bandcamp(val kind: String, override val canonicalUrl: String) : ResolvedLink() {
        override val platform = SourcePlatform.BANDCAMP
    }
}

object LinkResolver {

    private val SPOTIFY_PATH_RE = Regex("""^/(?:intl-[a-z-]+/)?(playlist|album|track)/([A-Za-z0-9]+)/?$""")
    private val DEEZER_PATH_RE = Regex("""^/(?:[a-z]{2}/)?(playlist|album|track)/(\d+)/?$""")
    private val APPLE_PATH_RE = Regex("""^/([a-z]{2})/(playlist|album|song)/[^/]+/([a-zA-Z0-9.\-]+)/?$""")
    private val SC_SET_PATH_RE = Regex("""^/[^/]+/sets/[^/]+/?$""")
    private val SC_TRACK_PATH_RE = Regex("""^/[^/]+/[^/]+/?$""")
    private val BANDCAMP_PATH_RE = Regex("""^/(track|album)/[^/]+/?$""")
    private val YM_HOSTS = setOf("music.yandex.ru", "music.yandex.com", "music.yandex.by", "music.yandex.kz")

    val SHORTENER_HOSTS = setOf("spoti.fi", "spotify.link", "deezer.page.link")

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = mutableMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        }
        return out
    }

    fun resolve(rawInput: String): Result<ResolvedLink> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotBlank()) { "Вставьте ссылку на плейлист или «likes» для ЯМ." }
        if (trimmed.equals("likes", ignoreCase = true)) {
            return@runCatching ResolvedLink.YandexMusic("likes")
        }

        val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "https://$trimmed"
        }

        val uri = URI(withScheme)
        val rawHost = (uri.host ?: "").lowercase()
        val host = rawHost.removePrefix("www.").removePrefix("m.")
        val path = uri.path.orEmpty()

        when {
            host == "vk.com" || host == "vk.ru" || host.endsWith(".vk.com") || host.endsWith(".vk.ru") -> {
                ResolvedLink.VkPlaylist(withScheme)
            }
            rawHost in YM_HOSTS -> {
                ResolvedLink.YandexMusic(withScheme)
            }
            host == "open.spotify.com" -> {
                val m = SPOTIFY_PATH_RE.matchEntire(path)
                    ?: error("Поддерживаются ссылки Spotify на трек, альбом или плейлист.")
                val kind = m.groupValues[1]
                val id = m.groupValues[2]
                ResolvedLink.Spotify(kind, id, "https://open.spotify.com/$kind/$id")
            }
            host == "deezer.com" -> {
                val m = DEEZER_PATH_RE.matchEntire(path)
                    ?: error("Поддерживаются ссылки Deezer на трек, альбом или плейлист.")
                ResolvedLink.Deezer(m.groupValues[1], m.groupValues[2], withScheme)
            }
            host == "youtube.com" || host == "music.youtube.com" || host == "youtu.be" -> {
                val params = parseQueryParams(uri.rawQuery)
                val listId = params["list"].orEmpty()
                if (listId.isNotBlank()) {
                    require(listId.matches(Regex("""[A-Za-z0-9_-]+"""))) {
                        "Некорректный ID плейлиста YouTube."
                    }
                    if (listId.startsWith("RD", ignoreCase = true)) {
                        error("Бесконечные радио-миксы YouTube (list=RD...) нельзя выгрузить целиком — откройте обычный плейлист.")
                    }
                    if (listId.equals("LL", ignoreCase = true)) {
                        error("Плейлист «Понравившиеся» (list=LL) приватный — сделайте его доступным по ссылке.")
                    }
                    ResolvedLink.YouTubePlaylist(listId, "https://www.youtube.com/playlist?list=$listId")
                } else {
                    val videoId = if (host == "youtu.be") {
                        path.trim('/').substringBefore('/')
                    } else {
                        params["v"].orEmpty().ifBlank {
                            if (path.startsWith("/shorts/")) path.removePrefix("/shorts/").substringBefore('/') else ""
                        }
                    }
                    require(videoId.matches(Regex("""[A-Za-z0-9_-]{6,20}"""))) {
                        "Вставьте ссылку на трек/видео или плейлист YouTube / YT Music."
                    }
                    ResolvedLink.YouTubeTrack(videoId, "https://www.youtube.com/watch?v=$videoId")
                }
            }
            host == "soundcloud.com" || host == "on.soundcloud.com" -> {
                when {
                    SC_SET_PATH_RE.matches(path) -> ResolvedLink.SoundCloudSet(withScheme)
                    SC_TRACK_PATH_RE.matches(path) -> ResolvedLink.SoundCloudTrack(withScheme)
                    else -> error("Вставьте ссылку SoundCloud на трек или сет (soundcloud.com/артист/трек).")
                }
            }
            host == "music.apple.com" -> {
                val m = APPLE_PATH_RE.matchEntire(path)
                    ?: error("Поддерживаются публичные ссылки Apple Music на плейлист, альбом или трек.")
                ResolvedLink.AppleMusic(m.groupValues[2], withScheme)
            }
            host.endsWith(".bandcamp.com") -> {
                val m = BANDCAMP_PATH_RE.matchEntire(path)
                    ?: error("Для Bandcamp вставьте ссылку вида artist.bandcamp.com/track/... или /album/...")
                ResolvedLink.Bandcamp(m.groupValues[1], withScheme)
            }
            else -> error("Площадка «$host» пока не поддерживается. Поддерживаются: ВК, Яндекс Музыка, Spotify, YouTube / YT Music, SoundCloud, Deezer, Apple Music, Bandcamp.")
        }
    }
}
