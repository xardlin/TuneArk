package com.savewave.app

import com.savewave.app.data.AtomicFiles
import com.savewave.app.data.TrackStore
import com.savewave.app.export.ExportManager
import com.savewave.app.healer.AudioHealer
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.healer.YoutubeMediaDownloader
import com.savewave.app.importer.LinkResolver
import com.savewave.app.importer.LocalAudioImporter
import com.savewave.app.importer.MultiPlatformImporter
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.importer.ResolvedLink
import com.savewave.app.importer.VkPlaylistImporter
import com.savewave.app.importer.YandexMusicImporter
import com.savewave.app.media.ArtworkAndLyricsRepository
import com.savewave.app.media.CustomBackgroundStorage
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.AudioQualityMode
import com.savewave.app.model.BackupTrackDto
import com.savewave.app.model.CustomThemeBase
import com.savewave.app.model.CustomThemeConfig
import com.savewave.app.model.DailyMixState
import com.savewave.app.model.ExportFolderTemplate
import com.savewave.app.model.LibrarySort
import com.savewave.app.model.PlaybackSnapshot
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.ui.LiquidGlassPalettes
import com.savewave.app.ui.trackAlphabetBucket
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackFeedbackEvent
import com.savewave.app.model.TrackFeedbackEventType
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.model.TuneArkBackupDto
import com.savewave.app.network.AppUpdater
import com.savewave.app.network.DiagnosticsLog
import com.savewave.app.player.ReplayGainAudioProcessor
import com.savewave.app.player.SaveWaveMediaService
import com.savewave.app.recognize.ShazamRecognizer
import com.savewave.app.station.HttpRangeSpec
import com.savewave.app.station.StationLocalHttpServer
import com.savewave.app.station.StationProtocol
import com.savewave.app.vpn.BuiltInVpnManager
import com.savewave.app.vpn.XrayConfigSanitizer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

class SaveWaveCoreTest {

    private val testJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Test
    fun `matcher handles cyrillic yo and rejects unwanted covers`() {
        val studio = TrackMatcher.scoreCandidate(
            source = "YouTube",
            candidateTitle = "Ёлка - Прованс (Official Audio)",
            candidateUploader = "Ёлка - Topic",
            candidateUrl = "https://youtube.com/watch?v=1",
            candidateDurationSec = 204L,
            targetArtist = "Елка",
            targetTitle = "Прованс",
            targetDurationSec = 205L
        )
        assertTrue("Expected high confidence for Topic match, got ${studio.confidence}", studio.confidence >= TrackMatcher.AUTO_ACCEPT_CONFIDENCE)

        val cover = TrackMatcher.scoreCandidate(
            source = "YouTube",
            candidateTitle = "Елка - Прованс (Acoustic Cover)",
            candidateUploader = "Random Channel",
            candidateUrl = "https://youtube.com/watch?v=2",
            candidateDurationSec = 205L,
            targetArtist = "Елка",
            targetTitle = "Прованс",
            targetDurationSec = 205L
        )
        assertEquals(0.0, cover.confidence, 0.001)
    }

    @Test
    fun `matcher keeps remix when original track is a remix`() {
        val remix = TrackMatcher.scoreCandidate(
            source = "SoundCloud",
            candidateTitle = "Summertime Sadness (Cedric Gervais Remix)",
            candidateUploader = "Lana Del Rey",
            candidateUrl = "https://soundcloud.com/x",
            candidateDurationSec = 215L,
            targetArtist = "Lana Del Rey",
            targetTitle = "Summertime Sadness (Remix)",
            targetDurationSec = 215L
        )
        assertTrue(remix.confidence >= TrackMatcher.CONFIRM_MIN_CONFIDENCE)
    }

    @Test
    fun `yandex playlist parser flags unavailable censored tracks`() {
        val payload = """
            {
              "result": {
                "title": "Любимое",
                "tracks": [
                  {
                    "track": {
                      "id": 101,
                      "title": "King For A Day",
                      "available": false,
                      "durationMs": 236000,
                      "artists": [{"name": "Pierce The Veil"}]
                    }
                  },
                  {
                    "track": {
                      "id": 102,
                      "title": "Смерч",
                      "available": true,
                      "durationMs": 210000,
                      "artists": [{"name": "Lumen"}]
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val (name, tracks) = PlaylistParsers.parseYandexPlaylistJson("pl1", payload)
        assertEquals("Любимое", name)
        assertEquals(2, tracks.size)
        assertFalse(tracks[0].originalAvailable)
        assertEquals(TrackStatus.BLOCKED_NEEDS_HEAL, tracks[0].status)
        assertTrue(tracks[1].originalAvailable)
        assertEquals(TrackStatus.AVAILABLE_ORIGINAL, tracks[1].status)
    }

    @Test
    fun `vk mobile html parser extracts blocked and available tracks`() {
        val html = """
            <html><head><title>Дорожный микс | ВКонтакте</title></head>
            <body>
              <div data-audio="[456,123,&quot;&quot;,&quot;Blocked Song&quot;,&quot;Band A&quot;,190]"></div>
              <div data-audio="[789,123,&quot;https://example.com/a.mp3&quot;,&quot;Playable Song&quot;,&quot;Band B&quot;,200]"></div>
            </body></html>
        """.trimIndent()
        val (name, tracks) = VkPlaylistImporter.parseMobilePlaylistHtml("vk1", html)
        assertEquals("Дорожный микс", name)
        assertEquals(2, tracks.size)
        assertEquals(SourcePlatform.VK, tracks[0].sourcePlatform)
        assertEquals(TrackStatus.BLOCKED_NEEDS_HEAL, tracks[0].status)
        assertEquals(TrackStatus.AVAILABLE_ORIGINAL, tracks[1].status)
    }

    @Test
    fun `m3u parser reads extinf and plain text lines`() {
        val m3u = """
            #EXTM3U
            #EXTINF:350,L.O.S.A.I.G! - Digressio
            ../VK/L.O.S.A.I.G! - Digressio.mp3
            Pierce The Veil - Bulls In The Bronx
        """.trimIndent()
        val tracks = PlaylistParsers.parseM3uOrText("m1", m3u)
        assertEquals(2, tracks.size)
        assertEquals("L.O.S.A.I.G!", tracks[0].artist)
        assertEquals("Digressio", tracks[0].title)
        assertEquals(350L, tracks[0].durationSec)
        assertEquals("Pierce The Veil", tracks[1].artist)
    }

    @Test
    fun `vk host allowlist and cookie parser validate safely`() {
        assertTrue(VkPlaylistImporter.isAllowedVkHost("id.vk.com"))
        assertTrue(VkPlaylistImporter.isAllowedVkHost("login.vk.ru"))
        assertTrue(VkPlaylistImporter.isAllowedVkHost("sun9-12.userapi.com"))
        assertFalse(VkPlaylistImporter.isAllowedVkHost("evil-vk.com"))
        assertFalse(VkPlaylistImporter.isAllowedVkHost("vk.com.attacker.io"))

        assertFalse(VkPlaylistImporter.hasVkAuthCookie("remixsidc=fake; foo=bar"))
        assertFalse(VkPlaylistImporter.hasVkAuthCookie("remixlhk=preauth_only; remixlang=0"))
        assertTrue(VkPlaylistImporter.hasVkAuthCookie("foo=1; remixsid=abc123; bar=2"))
        assertTrue(VkPlaylistImporter.hasVkAuthCookie("remixnsid=mobile_sess_123"))
    }

    @Test
    fun `link resolver routes platforms and rejects infinite youtube mixes`() {
        assertTrue(LinkResolver.resolve("https://open.spotify.com/intl-ru/playlist/37i9dQZF1DXcBWIGoYBM5M").getOrThrow() is ResolvedLink.Spotify)
        assertTrue(LinkResolver.resolve("https://www.deezer.com/ru/playlist/123456").getOrThrow() is ResolvedLink.Deezer)
        assertTrue(LinkResolver.resolve("https://music.youtube.com/playlist?list=PL12345").getOrThrow() is ResolvedLink.YouTubePlaylist)
        assertTrue(LinkResolver.resolve("https://soundcloud.com/artist/sets/my-set").getOrThrow() is ResolvedLink.SoundCloudSet)
        assertTrue(LinkResolver.resolve("https://music.apple.com/us/playlist/top-100/pl.123").getOrThrow() is ResolvedLink.AppleMusic)
        assertTrue(LinkResolver.resolve("https://music.yandex.ru/users/u1/playlists/1000").getOrThrow() is ResolvedLink.YandexMusic)
        assertTrue(LinkResolver.resolve("https://vk.com/music/playlist/1_2").getOrThrow() is ResolvedLink.VkPlaylist)

        assertTrue(LinkResolver.resolve("https://music.youtube.com/playlist?list=RDAMVMxyz").isFailure)
        assertTrue(LinkResolver.resolve("https://www.youtube.com/playlist?list=LL").isFailure)
        assertTrue(LinkResolver.resolve("https://music.yandex.example.org/users/u1/playlists/1").isFailure)
        assertTrue(LinkResolver.resolve("https://www.youtube.com/watch?v=abc#?list=PL12345").isFailure)
        assertTrue(LinkResolver.resolve("https://open.spotify.com/artist/123?next=/playlist/abc").isFailure)
        assertEquals("123", (LinkResolver.resolve("https://open.spotify.com/track/123?next=/playlist/abc").getOrThrow() as ResolvedLink.Spotify).id)
    }

    @Test
    fun `spotify embed and apple ld-json parsers extract tracks`() {
        val imp = MultiPlatformImporter(OkHttpClient())
        val spJson = """
            {
              "props": {
                "pageProps": {
                  "state": {
                    "data": {
                      "entity": {
                        "name": "Road Trip",
                        "trackList": [
                          {"title": "Everlong", "subtitle": "Foo Fighters", "duration": 250000}
                        ]
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val (spName, spTracks) = imp.parseSpotifyEmbedJson("sp1", spJson)
        assertEquals("Road Trip", spName)
        assertEquals(1, spTracks.size)
        assertEquals("Foo Fighters", spTracks[0].artist)
        assertEquals(250L, spTracks[0].durationSec)

        val amJson = """
            {
              "name": "Alt Mix",
              "track": [
                {"name": "King For A Day", "byArtist": [{"name": "Pierce The Veil"}]}
              ]
            }
        """.trimIndent()
        val (amName, amTracks) = imp.parseAppleLdJson("am1", Json.parseToJsonElement(amJson))
        assertEquals("Alt Mix", amName)
        assertEquals(1, amTracks.size)
        assertEquals("Pierce The Veil", amTracks[0].artist)
    }

    @Test
    fun `vk direct stream validator blocks SSRF and allows VK CDN`() {
        assertTrue(AudioHealer.isAllowedVkStreamUrl("https://psv4.vkuseraudio.ru/s/v1/amp2/test.mp3?siren=1"))
        assertTrue(AudioHealer.isAllowedVkStreamUrl("https://vd604.okcdn.ru/track.mp3"))
        assertFalse(AudioHealer.isAllowedVkStreamUrl("http://psv4.vkuseraudio.ru/test.mp3"))
        assertFalse(AudioHealer.isAllowedVkStreamUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(AudioHealer.isAllowedVkStreamUrl("https://127.0.0.1/audio.mp3"))
        assertFalse(AudioHealer.isAllowedVkStreamUrl("https://vk.com@evil.example/audio.mp3"))
        assertFalse(AudioHealer.isAllowedVkStreamUrl("https://psv4.vkuseraudio.ru:8443/test.mp3"))

        assertFalse(AudioHealer.isPublicRoutableAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(AudioHealer.isPublicRoutableAddress(InetAddress.getByName("169.254.169.254")))
        assertFalse(AudioHealer.isPublicRoutableAddress(InetAddress.getByName("10.0.0.5")))
        assertFalse(AudioHealer.isPublicRoutableAddress(InetAddress.getByName("100.64.1.1")))
        assertTrue(AudioHealer.isPublicRoutableAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun `vk scraped json parser stores safe directStreamUrl and dedupes ids`() {
        val raw = """
            {
              "name": "Мои треки",
              "tracks": [
                {"id": "8035985_1", "artist": "EVO", "title": "Я уже скучаю", "duration": 214.0, "isBlocked": false, "directStreamUrl": "https://psv4.vkuseraudio.ru/s/v1/a.mp3"},
                {"id": "8035985_1", "artist": "EVO", "title": "Дубликат", "duration": 214, "isBlocked": false},
                {"id": "8035985_2", "artist": "Evil", "title": "SSRF", "duration": 180, "isBlocked": false, "directStreamUrl": "https://127.0.0.1/x.mp3"}
              ]
            }
        """.trimIndent()
        val (name, tracks) = PlaylistParsers.parseVkScrapedJson("pl_vk", raw)
        assertEquals("Мои треки", name)
        assertEquals(2, tracks.size)
        assertEquals(214L, tracks[0].durationSec)
        assertEquals("https://psv4.vkuseraudio.ru/s/v1/a.mp3", tracks[0].directStreamUrl)
        assertNull(tracks[1].directStreamUrl)

        val staleLocal = TrackItem(
            id = "t1",
            playlistId = "pl_vk",
            artist = "A",
            title = "B",
            sourcePlatform = SourcePlatform.VK,
            status = TrackStatus.UNRESOLVED,
            localPath = "/tmp/stale.mp3"
        )
        assertFalse(staleLocal.isPlayableOffline)
    }

    @Test
    fun `search query cleaner strips vk spam tags and site suffixes`() {
        assertEquals(
            "Issues Made to Last",
            TrackMatcher.buildSearchQuery("Issues", "Made to Last (Post-Hardcore.COM)")
        )
        assertEquals(
            "Dwayne Johnson You're Welcome",
            TrackMatcher.buildSearchQuery("Dwayne Johnson", "You're Welcome (Моана [2016] \\ Moana)[vk.com/amazingmovies_music]")
        )
        assertEquals(
            "Sawano Hiroyuki So ist es immer",
            TrackMatcher.buildSearchQuery("Sawano Hiroyuki - Topic", "So ist es immer (OVA 5 Attack on Titan)")
        )
    }

    @Test
    fun `lrc parser handles multi timestamps and offset safely`() {
        val lrc = """
            [offset:500]
            [00:00.20]Intro line
            [00:10.50][00:30.00]Chorus line
            [01:02.125]Outro
        """.trimIndent()
        val parsed = ArtworkAndLyricsRepository.parseLrc(lrc)
        assertEquals(4, parsed.size)
        assertEquals(700L, parsed[0].timeMs)
        assertEquals("Intro line", parsed[0].text)
        assertEquals(11000L, parsed[1].timeMs)
        assertEquals("Chorus line", parsed[1].text)
        assertEquals(30500L, parsed[2].timeMs)
        assertEquals(62625L, parsed[3].timeMs)

        val negOffset = ArtworkAndLyricsRepository.parseLrc("[offset:-5000]\n[00:02.00]Clamped")
        assertEquals(1, negOffset.size)
        assertEquals(0L, negOffset[0].timeMs)
    }

    @Test
    fun `ym webview parser and cookie allowlist validate covers and auth`() {
        assertTrue(YandexMusicImporter.isAllowedYmHost("passport.yandex.ru"))
        assertTrue(YandexMusicImporter.isAllowedYmHost("music.yandex.ru"))
        assertFalse(YandexMusicImporter.isAllowedYmHost("yandex.ru.evil.com"))

        assertTrue(YandexMusicImporter.hasYmAuthCookie("Session_id=3:abc; foo=1"))
        assertTrue(YandexMusicImporter.hasYmAuthCookie("yandex_login=ivan; L=xyz"))
        assertFalse(YandexMusicImporter.hasYmAuthCookie("yandex_login=ivan; Session_id=deleted"))
        assertFalse(YandexMusicImporter.hasYmAuthCookie("yandex_login=ivan"))

        assertEquals(
            "https://avatars.yandex.net/get-music-content/123/400x400",
            PlaylistParsers.normalizeYmCoverUrl("avatars.yandex.net/get-music-content/123/%%")
        )
        assertNull(PlaylistParsers.normalizeYmCoverUrl("https://127.0.0.1/%%"))

        val raw = """
            {
              "name": "Мне нравится",
              "tracks": [
                {"title": "Digressio", "artist": "L.O.S.A.I.G!", "durationMs": 212000, "coverUrl": "https://avatars.yandex.net/get-music-content/1/%%"},
                {"title": "Hidden", "artist": "X", "coverUrl": "https://192.168.1.5/a.jpg"}
              ]
            }
        """.trimIndent()
        val (name, tracks) = PlaylistParsers.parseYmWebViewJson("ym1", raw)
        assertEquals("Мне нравится", name)
        assertEquals(2, tracks.size)
        assertEquals(SourcePlatform.YANDEX_MUSIC, tracks[0].sourcePlatform)
        assertEquals("https://avatars.yandex.net/get-music-content/1/400x400", tracks[0].coverUrl)
        assertNull(tracks[1].coverUrl)
    }

    @Test
    fun `link resolver supports single tracks and bandcamp`() {
        assertTrue(LinkResolver.resolve("https://youtu.be/dQw4w9WgXcQ").getOrThrow() is ResolvedLink.YouTubeTrack)
        assertTrue(LinkResolver.resolve("https://music.youtube.com/watch?v=abc12345").getOrThrow() is ResolvedLink.YouTubeTrack)
        assertTrue(LinkResolver.resolve("https://soundcloud.com/losaig/digressio").getOrThrow() is ResolvedLink.SoundCloudTrack)
        assertTrue(LinkResolver.resolve("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC").getOrThrow() is ResolvedLink.Spotify)
        assertTrue(LinkResolver.resolve("https://deezer.com/track/3135556").getOrThrow() is ResolvedLink.Deezer)
        assertTrue(LinkResolver.resolve("https://artist.bandcamp.com/album/demo").getOrThrow() is ResolvedLink.Bandcamp)
    }

    @Test
    fun `bandcamp parser extracts mp3 stream and cover art`() {
        val imp = MultiPlatformImporter(OkHttpClient())
        val html = """
            <div data-tralbum="{&quot;artist&quot;:&quot;LOSAIG&quot;,&quot;art_id&quot;:12345678,&quot;current&quot;:{&quot;title&quot;:&quot;Digressio&quot;},&quot;trackinfo&quot;:[{&quot;title&quot;:&quot;Digressio&quot;,&quot;duration&quot;:210.5,&quot;file&quot;:{&quot;mp3-128&quot;:&quot;//t4.bcbits.com/stream/abc/mp3-128/123&quot;}}]}"></div>
        """.trimIndent()
        val (name, tracks) = imp.parseBandcampHtml("bc1", html)
        assertEquals("LOSAIG — Digressio", name)
        assertEquals(1, tracks.size)
        assertEquals("https://t4.bcbits.com/stream/abc/mp3-128/123", tracks[0].directStreamUrl)
        assertEquals("https://f4.bcbits.com/img/a12345678_10.jpg", tracks[0].coverUrl)
        assertEquals(210L, tracks[0].durationSec)
    }

    @Test
    fun `audio quality scoring honors MAX COMPATIBLE and DATA_SAVER modes`() {
        val opus160 = AudioHealer.scoreAudioStreamFormat("opus", 160, AudioQualityMode.MAX_QUALITY)
        val aac128 = AudioHealer.scoreAudioStreamFormat("m4a", 128, AudioQualityMode.MAX_QUALITY)
        val opus128 = AudioHealer.scoreAudioStreamFormat("opus", 128, AudioQualityMode.MAX_QUALITY)
        val flac900 = AudioHealer.scoreAudioStreamFormat("flac", 900, AudioQualityMode.MAX_QUALITY)
        assertTrue(aac128 > opus128)
        assertTrue(opus160 > aac128)
        assertTrue(flac900 > opus160)

        val compatM4a = AudioHealer.scoreAudioStreamFormat("m4a", 128, AudioQualityMode.COMPATIBLE)
        val compatOpus = AudioHealer.scoreAudioStreamFormat("opus", 160, AudioQualityMode.COMPATIBLE)
        assertTrue(compatM4a > compatOpus)

        val saver128 = AudioHealer.scoreAudioStreamFormat("m4a", 128, AudioQualityMode.DATA_SAVER)
        val saver320 = AudioHealer.scoreAudioStreamFormat("mp3", 320, AudioQualityMode.DATA_SAVER)
        assertTrue(saver128 > saver320)
    }

    @Test
    fun `ym signer builds deterministic hmac and md5 download urls`() {
        val hmac = YandexMusicImporter.signGetFileInfo(1700000000L, "117708948")
        assertTrue(!hmac.isNullOrBlank() && !hmac.endsWith("="))

        val url = YandexMusicImporter.buildLegacyDownloadUrl("s123vla.storage.yandex.net", "/get-mp3/file.mp3", "170000", "abc")
        assertTrue(url != null && url.startsWith("https://s123vla.storage.yandex.net/get-mp3/"))
    }

    @Test
    fun `hls parser extracts init map relative segments and blocks encrypted streams`() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="init.mp4?token=1"
            #EXTINF:10.0,
            data000.m4s?token=1
            #EXTINF:10.0,
            https://cdn.example.com/seg1.m4s
        """.trimIndent()
        val parsed = AudioHealer.parseHlsMediaPlaylist("https://playback.example.com/aac_160k/playlist.m3u8", m3u8)
        assertFalse(parsed.encrypted)
        assertEquals("https://playback.example.com/aac_160k/init.mp4?token=1", parsed.mapUrl)
        assertEquals(2, parsed.segmentUrls.size)
        assertEquals("https://playback.example.com/aac_160k/data000.m4s?token=1", parsed.segmentUrls[0])
        assertEquals("https://cdn.example.com/seg1.m4s", parsed.segmentUrls[1])

        val encM3u8 = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key"
            seg0.ts
        """.trimIndent()
        assertTrue(AudioHealer.parseHlsMediaPlaylist("https://cdn.example.com/p.m3u8", encM3u8).encrypted)
    }

    @Test
    fun `vk mobile html parser preserves direct stream url when present`() {
        val html = """
            <div data-audio="[999,123,&quot;https://psv4.vkuseraudio.ru/s/v1/amp2/test.mp3&quot;,&quot;Test Song&quot;,&quot;Artist X&quot;,180]"></div>
        """.trimIndent()
        val (_, tracks) = VkPlaylistImporter.parseMobilePlaylistHtml("vk_s", html)
        assertEquals(1, tracks.size)
        assertEquals("https://psv4.vkuseraudio.ru/s/v1/amp2/test.mp3", tracks[0].directStreamUrl)
        assertTrue(tracks[0].originalAvailable)
    }

    @Test
    fun `xray config sanitizer strips geo rules and binds dynamic loopback socks port`() {
        val raw = """
            [
              {
                "remarks": "Auto-1",
                "dns": {"servers": ["geosite:cn", "1.1.1.1"]},
                "inbounds": [{"tag": "socks", "port": 10808, "listen": "0.0.0.0", "protocol": "socks"}],
                "routing": {
                  "domainStrategy": "IPIfNonMatch",
                  "rules": [
                    {"type": "field", "domain": ["geosite:category-ads"], "outboundTag": "block"},
                    {"type": "field", "ip": ["geoip:private"], "outboundTag": "direct"}
                  ]
                },
                "outbounds": [{"tag": "proxy", "protocol": "vless", "settings": {}}]
              }
            ]
        """.trimIndent()
        val parsed = XrayConfigSanitizer.parseSubscriptionProfiles(raw)
        assertEquals(1, parsed.size)
        assertEquals("Auto-1", parsed[0].remarks)
        val rendered = XrayConfigSanitizer.renderConfigForPort(parsed[0], 21432)
        assertFalse(rendered.contains("geosite:"))
        assertFalse(rendered.contains("geoip:"))
        assertFalse(rendered.contains("10808"))
        assertTrue(rendered.contains("21432"))
        assertTrue(rendered.contains("127.0.0.0/8"))
        assertTrue(BuiltInVpnManager.isNetworkOrBlockError(java.net.SocketTimeoutException("connect timed out")))
    }

    @Test
    fun `shazam parser and youtube url detector handle valid and invalid inputs`() {
        val rec = ShazamRecognizer(OkHttpClient())
        val matchJson = """
            {"track":{"title":"Digressio","subtitle":"losaig","images":{"coverarthq":"https://is1-ssl.mzstatic.com/art.jpg"}}}
        """.trimIndent()
        val match = rec.parseResponse(matchJson)
        assertEquals("Digressio", match?.title)
        assertEquals("losaig", match?.artist)
        assertEquals("https://is1-ssl.mzstatic.com/art.jpg", match?.coverUrl)
        assertNull(rec.parseResponse("{}"))

        assertTrue(YoutubeMediaDownloader.isYoutubeVideoUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(YoutubeMediaDownloader.isYoutubeVideoUrl("https://music.youtube.com/watch?v=abc"))
        assertFalse(YoutubeMediaDownloader.isYoutubeVideoUrl("https://vk.com/audio123"))
        assertTrue(YandexMusicImporter.hasYmAuthCookie("yandexuid=1; sessionid2=abc"))
        val (_, ymTracks) = PlaylistParsers.parseYmWebViewJson(
            "ym_t",
            """{"name":"Мне нравится","tracks":[{"id":987654,"title":"Track A","artist":"Artist B"}]}"""
        )
        assertEquals("987654", ymTracks.single().ymTrackId)
    }

    @Test
    fun `content range parser updater version compare and backup secret isolation hold`() {
        val valid = AudioHealer.parseContentRange("bytes 1024-2047/4096")
        assertEquals(1024L, valid?.start)
        assertEquals(4096L, valid?.total)
        assertNull(AudioHealer.parseContentRange("bytes */4096"))
        assertNull(AudioHealer.parseContentRange("bytes 500-200/1000"))

        assertTrue(AppUpdater.isVersionNewer("0.2.0", "0.1.0"))
        assertTrue(AppUpdater.isVersionNewer("0.1.10", "0.1.2"))
        assertFalse(AppUpdater.isVersionNewer("0.1.0", "0.1.0"))

        DiagnosticsLog.clear()
        DiagnosticsLog.record("TEST", "https://api.example/x?oauth_token=secret123&ok=1")
        val logged = DiagnosticsLog.logs.value.firstOrNull().orEmpty()
        assertFalse(logged.contains("secret123"))
        assertTrue(logged.contains("oauth_token=***"))

        val dto = TuneArkBackupDto(
            playlists = listOf(PlaylistEntry("p1", "Test", SourcePlatform.VK)),
            tracks = listOf(BackupTrackDto("t1", "p1", "Artist", "Title", sourcePlatform = SourcePlatform.VK, lyricsOffsetMs = -500))
        )
        val raw = Json.encodeToString(dto)
        assertFalse(raw.contains("subscriptionUrl"))
        assertFalse(raw.contains("password"))
        assertFalse(raw.contains("cookie"))
        assertTrue(raw.contains("\"lyricsOffsetMs\":-500"))
    }

    @Test
    fun `station protocol glagol protobuf utf8 and range parser behave strictly`() {
        val pb = StationProtocol.encodeExternalCommandProtobuf("audio_play", """{"title":"Привет"}""")
        // tag 1 + len(10) + "audio_play"(10) + tag 2 + len(24 UTF-8 bytes) + 24 bytes = 38 bytes
        assertEquals(38, pb.size)

        assertTrue(StationProtocol.isStationNativeFormat("mp3"))
        assertTrue(StationProtocol.isStationNativeFormat("flac"))
        assertFalse(StationProtocol.isStationNativeFormat("webm"))
        assertFalse(StationProtocol.supportsClassicBluetooth("yandexmicro"))
        assertTrue(StationProtocol.supportsClassicBluetooth("yandexstation_2"))

        val env = StationProtocol.buildEnvelope(
            conversationToken = "tok1",
            requestId = "req1",
            sentTimeMs = StationProtocol.monotonicSentTime(1000L, 1000L),
            payloadJsonObj = StationProtocol.buildAudioPlayPayload("http://192.168.1.5:1234/t/sec/a.mp3", "mp3", "id1", "Привет", "Исполнитель")
        )
        assertTrue(env.contains("\"conversationToken\":\"tok1\""))
        assertTrue(env.contains("\"sentTime\":1001"))
        assertTrue(env.contains("\"command\":\"externalCommandBypass\""))

        val (ps, invalid) = StationProtocol.parseStationStateMessage(
            """{"state":{"aliceState":"IDLE","volume":0.6,"playerState":{"status":"playing","progress":12.5,"duration":200.0,"title":"Track"}}}"""
        )
        assertFalse(invalid)
        assertEquals("playing", ps?.status)
        assertEquals(12.5, ps?.progressSec ?: 0.0, 0.01)
        assertEquals(200.0, ps?.durationSec ?: 0.0, 0.01)

        val (_, tokenBad) = StationProtocol.parseStationStateMessage("""{"status":"AUTH_TOKEN_INVALID"}""")
        assertTrue(tokenBad)

        assertEquals(HttpRangeSpec.Full, StationLocalHttpServer.parseHttpRange(null, 1000L))
        assertEquals(HttpRangeSpec.Full, StationLocalHttpServer.parseHttpRange("items=0-5", 1000L))
        assertEquals(HttpRangeSpec.Partial(100L, 999L), StationLocalHttpServer.parseHttpRange("bytes=100-", 1000L))
        assertEquals(HttpRangeSpec.Partial(800L, 999L), StationLocalHttpServer.parseHttpRange("bytes=-200", 1000L))
        assertEquals(HttpRangeSpec.Partial(0L, 999L), StationLocalHttpServer.parseHttpRange("bytes=0-5000", 1000L))
        assertEquals(HttpRangeSpec.Unsatisfiable, StationLocalHttpServer.parseHttpRange("bytes=0-10,20-30", 1000L))
        assertEquals(HttpRangeSpec.Unsatisfiable, StationLocalHttpServer.parseHttpRange("bytes=1000-1100", 1000L))
    }

    @Test
    fun `local audio importer parses unknown artists excludes noise and sortTracks orders cleanly`() {
        val (a1, t1) = LocalAudioImporter.parseArtistAndTitle(
            rawArtist = "<unknown>",
            rawTitle = "I Am Abomination – Dirty Diana (Cover)",
            displayName = "01. I Am Abomination - Dirty Diana.mp3"
        )
        assertEquals("I Am Abomination", a1)
        assertEquals("Dirty Diana (Cover)", t1)

        val (a2, t2) = LocalAudioImporter.parseArtistAndTitle(
            rawArtist = "",
            rawTitle = "",
            displayName = "05 - Wildways - Мрак.flac"
        )
        assertEquals("Wildways", a2)
        assertEquals("Мрак", t2)

        assertTrue(LocalAudioImporter.isExcludedFolder("Music/TuneArk/Rock/", "TuneArk"))
        assertTrue(LocalAudioImporter.isExcludedFolder("Recordings/Voice Notes/", "Voice Notes"))
        assertTrue(LocalAudioImporter.isExcludedFolder("WhatsApp/Media/WhatsApp Audio/", "WhatsApp Audio"))
        assertFalse(LocalAudioImporter.isExcludedFolder("Music/Rock/", "Rock"))
        assertFalse(LocalAudioImporter.isExcludedFolder("Music/Callum/", "Callum"))
        assertEquals("Rock", LocalAudioImporter.extractFolderName("Music/Rock/", "Music"))

        val tracks = listOf(
            TrackItem("1", "p", "Zebra", "Beta", durationSec = 120, sourcePlatform = SourcePlatform.LOCAL_FILE, addedAtEpochMs = 100L),
            TrackItem("2", "p", "Alpha", "Zulu", durationSec = 240, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = "/tmp/2.mp3", addedAtEpochMs = 300L),
            TrackItem("3", "p", "Middle", "Alpha", durationSec = 180, sourcePlatform = SourcePlatform.LOCAL_FILE, addedAtEpochMs = 200L)
        )
        assertEquals(listOf("3", "1", "2"), TrackStore.sortTracks(tracks, LibrarySort.TITLE, ascending = true).map { it.id })
        assertEquals(listOf("2", "3", "1"), TrackStore.sortTracks(tracks, LibrarySort.ARTIST, ascending = true).map { it.id })
        assertEquals(listOf("2", "3", "1"), TrackStore.sortTracks(tracks, LibrarySort.RECENT, ascending = false).map { it.id })
        assertEquals(listOf("2", "3", "1"), TrackStore.sortTracks(tracks, LibrarySort.DURATION, ascending = false).map { it.id })
        assertEquals("2", TrackStore.sortTracks(tracks, LibrarySort.OFFLINE_FIRST, ascending = false).first().id)
    }

    @Test
    fun `theme id migrates legacy amoled flag cleanly and palettes define distinct styles`() {
        val json = Json { ignoreUnknownKeys = true }
        val legacyAmoled = json.decodeFromString<AppDatabaseState>("""{"amoledTheme":true}""")
        assertEquals(AppThemeId.AMOLED, legacyAmoled.effectiveTheme)

        val legacyDefault = json.decodeFromString<AppDatabaseState>("""{"amoledTheme":false}""")
        assertEquals(AppThemeId.AURORA, legacyDefault.effectiveTheme)

        val explicit = json.decodeFromString<AppDatabaseState>("""{"amoledTheme":true,"themeId":"EMERALD"}""")
        assertEquals(AppThemeId.EMERALD, explicit.effectiveTheme)

        val palettes = AppThemeId.entries.map { LiquidGlassPalettes.of(it) }
        assertEquals(7, palettes.size)
        assertTrue(palettes.single { it.id == AppThemeId.DAYLIGHT }.isLight)
        assertEquals(6, palettes.count { !it.isLight })

        val badCustom = CustomThemeConfig(
            base = CustomThemeBase.LIGHT,
            cardOpacity = Float.NaN,
            glowIntensity = 99f
        ).sanitized()
        assertEquals(0.54f, badCustom.cardOpacity, 0.001f)
        assertEquals(1.5f, badCustom.glowIntensity, 0.001f)
        assertTrue(LiquidGlassPalettes.of(AppThemeId.CUSTOM, badCustom).isLight)
        assertTrue(LiquidGlassPalettes.ColorMath.contrast(0xFF777777.toInt(), LiquidGlassPalettes.ColorMath.readableOn(0xFF777777.toInt())) >= 4.5f)

        val (preservedTheme, preservedAmoled) = TrackStore.resolveThemeSettings(legacyAmoled, null, null)
        assertEquals(AppThemeId.AMOLED, preservedTheme)
        assertTrue(preservedAmoled)

        val (switchedTheme, switchedAmoled) = TrackStore.resolveThemeSettings(legacyAmoled, null, AppThemeId.SUNSET)
        assertEquals(AppThemeId.SUNSET, switchedTheme)
        assertFalse(switchedAmoled)
    }

    @Test
    fun `daily mix ranks liked and offline seeds excludes disliked and parses deezer tracks safely`() {
        val now = 1_797_520_000_000L
        val state = AppDatabaseState(
            tracks = listOf(
                TrackItem("t1", "p1", "Wildways, Ghost", "Мрак", status = TrackStatus.READY_OFFLINE, localPath = "/tmp/1.mp3", sourcePlatform = SourcePlatform.VK),
                TrackItem("t2", "p1", "Aimer", "Kataomoi", status = TrackStatus.READY_OFFLINE, localPath = "/tmp/2.mp3", sourcePlatform = SourcePlatform.LOCAL_FILE),
                TrackItem("t3", "p1", "BadBand", "Noise", status = TrackStatus.READY_OFFLINE, localPath = "/tmp/3.mp3", sourcePlatform = SourcePlatform.LOCAL_FILE)
            ),
            feedbackEvents = listOf(
                TrackFeedbackEvent("t1", "Wildways", "Мрак", TrackFeedbackEventType.LIKE, now - 1000L),
                TrackFeedbackEvent("t2", "Aimer", "Kataomoi", TrackFeedbackEventType.COMPLETE, now - 2000L),
                TrackFeedbackEvent("t3", "BadBand", "Noise", TrackFeedbackEventType.DISLIKE, now - 1000L)
            ),
            likedTrackKeys = setOf(DailyMixEngine.trackKey("Wildways", "Мрак")),
            dailyMix = DailyMixState(dislikedArtists = listOf("BadBand"))
        )
        val analysis = DailyMixEngine.rankSeedArtists(state, now)
        assertEquals("Wildways", analysis.seedArtists.first())
        assertTrue("Aimer" in analysis.seedArtists)
        assertFalse("BadBand" in analysis.seedArtists)

        val deezerPayload = """
            {
              "data": [
                {
                  "title": "Hana",
                  "duration": 215,
                  "link": "https://www.deezer.com/track/123",
                  "preview": "http://insecure.example/prev.mp3",
                  "artist": {"name": "Fujii Kaze"},
                  "album": {"title": "Love All", "cover_big": "https://cdn.example/cover.jpg"}
                }
              ]
            }
        """.trimIndent()
        val parsed = DailyMixEngine.parseDeezerTrackListJson(deezerPayload, "Похоже на Aimer")
        assertEquals(1, parsed.size)
        assertEquals("Fujii Kaze", parsed[0].artist)
        assertEquals("https://www.deezer.com/track/123", parsed[0].sourceUrl)
        assertNull(parsed[0].previewUrl)

        assertEquals("Daft Punk", DailyMixEngine.primaryArtist("Daft Punk feat. Pharrell Williams"))
        assertEquals("Leftfield", DailyMixEngine.primaryArtist("Leftfield"))
        assertEquals("AC/DC", DailyMixEngine.primaryArtist("AC/DC"))

        val largeLibrary = (1..40).map { i ->
            TrackItem("big_$i", "p1", "Artist$i", "Song$i", status = TrackStatus.READY_OFFLINE, localPath = "/tmp/$i.mp3", sourcePlatform = SourcePlatform.LOCAL_FILE)
        }
        val builtOffline = kotlinx.coroutines.runBlocking {
            DailyMixEngine.buildDailyMix(
                client = OkHttpClient(),
                state = AppDatabaseState(tracks = largeLibrary),
                dateKey = "2026-12-17",
                allowNetwork = false
            )
        }
        assertEquals(20, builtOffline.items.size)
    }

    @Test
    fun `atomic files preserve content media skip guard bounds repeatAll and vpn cache preserves remarks`() {
        val dir = java.nio.file.Files.createTempDirectory("tuneark_atomic_test").toFile()
        try {
            val state = java.io.File(dir, "state.json")
            val bak = java.io.File(dir, "state.json.bak")
            AtomicFiles.writeTextAtomic(state, """{"v":1}""", sync = false)
            assertEquals("""{"v":1}""", state.readText())
            AtomicFiles.copyAtomic(state, bak, sync = false)
            AtomicFiles.writeTextAtomic(state, """{"v":2}""", sync = false)
            assertEquals("""{"v":1}""", bak.readText())
            assertEquals("""{"v":2}""", state.readText())
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".tmp") } == true)
        } finally {
            dir.deleteRecursively()
        }

        assertFalse(SaveWaveMediaService.shouldSkipAfterPlaybackError(1, 3, hasNext = false))
        assertTrue(SaveWaveMediaService.shouldSkipAfterPlaybackError(1, 3, hasNext = true))
        assertTrue(SaveWaveMediaService.shouldSkipAfterPlaybackError(2, 3, hasNext = true))
        assertFalse(SaveWaveMediaService.shouldSkipAfterPlaybackError(3, 3, hasNext = true))
        assertTrue(SaveWaveMediaService.shouldSkipAfterPlaybackError(24, 100, hasNext = true))
        assertFalse(SaveWaveMediaService.shouldSkipAfterPlaybackError(25, 100, hasNext = true))

        val rawSub = """
            [
              {"remarks":"Только Direct","outbounds":[{"protocol":"freedom"}]},
              {"remarks":"Нидерланды-1","outbounds":[{"protocol":"vless","tag":"proxy"}]},
              {"remarks":"Германия-2","outbounds":[{"protocol":"trojan","tag":"proxy"}]}
            ]
        """.trimIndent()
        val parsed = XrayConfigSanitizer.parseSubscriptionProfiles(rawSub)
        assertEquals(2, parsed.size)
        assertEquals(listOf(0, 1), parsed.map { it.index })
        assertEquals(listOf("Нидерланды-1", "Германия-2"), parsed.map { it.remarks })

        val cached = XrayConfigSanitizer.serializeCache(parsed)
        val reloaded = XrayConfigSanitizer.parseSubscriptionProfiles(cached)
        assertEquals(2, reloaded.size)
        assertEquals(listOf("Нидерланды-1", "Германия-2"), reloaded.map { it.remarks })

        val directClient = com.savewave.app.network.SafeHttpTransfer.buildClientForUrl(
            baseClient = OkHttpClient(),
            url = "https://example.com/test.mp3",
            connectTimeoutSec = 5L,
            readTimeoutSec = 10L,
            callTimeoutSec = 15L
        )
        assertFalse(directClient.followRedirects)
        assertFalse(directClient.followSslRedirects)
        assertEquals(java.net.Proxy.NO_PROXY, directClient.proxy)
    }

    @Test
    fun `track store handles likes mergeDuplicates across playlists backup roundtrip and fast index buckets`() {
        val root = java.nio.file.Files.createTempDirectory("tuneark_store_test").toFile()
        try {
            val filesDir = java.io.File(root, "files").apply { mkdirs() }
            val cacheDir = java.io.File(root, "cache").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)

            val tinyFile = java.io.File(cacheDir, "tiny.m4a").apply { writeBytes(ByteArray(512)) }
            val goodCache = java.io.File(cacheDir, "good.m4a").apply { writeBytes(ByteArray(8192) { 7 }) }

            val firstTiny = store.likeTrackToLibrary(
                artist = "Aimer",
                title = "Ref:rain",
                durationSec = 285L,
                cachedAudioFile = tinyFile
            )
            assertFalse(firstTiny.alreadyLiked)
            assertTrue(firstTiny.addedNewEntry)
            assertTrue(firstTiny.needsDownload)
            assertEquals(TrackStatus.AVAILABLE_ORIGINAL, firstTiny.savedTrack.status)

            val upgraded = store.likeTrackToLibrary(
                artist = "Aimer",
                title = "Ref:rain",
                durationSec = 285L,
                cachedAudioFile = goodCache
            )
            assertTrue(upgraded.alreadyLiked)
            assertFalse(upgraded.addedNewEntry)
            assertFalse(upgraded.needsDownload)
            assertEquals(TrackStatus.READY_OFFLINE, upgraded.savedTrack.status)
            val savedAudio = java.io.File(upgraded.savedTrack.localPath!!)
            assertTrue(savedAudio.isFile && savedAudio.length() >= 4096L)

            val barrier = java.util.concurrent.CyclicBarrier(2)
            val cachedConcurrent = java.io.File(cacheDir, "conc.mp3").apply { writeBytes(ByteArray(6000) { 9 }) }
            val threads = (0 until 2).map {
                Thread {
                    barrier.await()
                    store.likeTrackToLibrary("Порнофильмы", "Прости", durationSec = 210L, cachedAudioFile = cachedConcurrent)
                }
            }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            val pornoRows = store.state.value.tracks.filter { it.artist == "Порнофильмы" && it.title == "Прости" }
            assertEquals(1, pornoRows.size)
            assertTrue(java.io.File(pornoRows.first().localPath!!).isFile)

            val sharedFile = java.io.File(store.audioDir, "shared_winner.m4a").apply { writeBytes(ByteArray(5000) { 1 }) }
            val loserFile = java.io.File(store.audioDir, "loser_only.m4a").apply { writeBytes(ByteArray(5000) { 2 }) }
            store.upsertPlaylistAndTracks(
                playlist = PlaylistEntry("p_main", "Main", SourcePlatform.MANUAL),
                incomingTracks = listOf(
                    TrackItem("t_loser", "p_main", "Band", "Song", durationSec = 180L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.AVAILABLE_ORIGINAL, localPath = loserFile.absolutePath),
                    TrackItem("t_win", "p_main", "Band", "Song", durationSec = 181L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.READY_OFFLINE, originalAvailable = true, localPath = sharedFile.absolutePath)
                )
            )
            store.upsertPlaylistAndTracks(
                playlist = PlaylistEntry("p_other", "Other", SourcePlatform.MANUAL),
                incomingTracks = listOf(
                    TrackItem("t_other", "p_other", "Other", "Keep", durationSec = 150L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.READY_OFFLINE, localPath = sharedFile.absolutePath)
                )
            )
            store.setHealQueue(listOf("t_loser", "t_other"))
            store.updatePlayback { it.copy(currentTrackId = "t_loser") }
            store.recordFeedbackEvent("t_loser", "Band", "Song", TrackFeedbackEventType.PLAY)

            val dedupe = store.mergeDuplicates("p_main")
            assertEquals(1, dedupe.removedCount)
            assertFalse(loserFile.exists())
            assertTrue(sharedFile.exists())
            assertEquals("t_win", store.state.value.playback.currentTrackId)
            assertTrue("t_win" in store.state.value.healQueueIds)
            assertFalse("t_loser" in store.state.value.healQueueIds)
            assertTrue(store.state.value.feedbackEvents.any { it.trackId == "t_win" })

            val crossShared = java.io.File(store.audioDir, "cross_shared.m4a").apply { writeBytes(ByteArray(5000) { 3 }) }
            store.upsertPlaylistAndTracks(
                playlist = PlaylistEntry("p_a", "A", SourcePlatform.MANUAL),
                incomingTracks = listOf(
                    TrackItem("ca_low", "p_a", "Duo", "Track", durationSec = 200L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.AVAILABLE_ORIGINAL, localPath = crossShared.absolutePath),
                    TrackItem("ca_high", "p_a", "Duo", "Track", durationSec = 200L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.READY_OFFLINE, originalAvailable = true, localPath = savedAudio.absolutePath)
                )
            )
            store.upsertPlaylistAndTracks(
                playlist = PlaylistEntry("p_b", "B", SourcePlatform.MANUAL),
                incomingTracks = listOf(
                    TrackItem("cb_ref", "p_b", "Duo", "Track", durationSec = 200L, sourcePlatform = SourcePlatform.MANUAL, status = TrackStatus.READY_OFFLINE, localPath = crossShared.absolutePath)
                )
            )
            store.mergeDuplicates("p_a")
            assertTrue("File referenced by p_b must not be deleted", crossShared.exists())

            val snapshotTracks = store.state.value.tracks.size
            assertTrue(store.importBackupJson("{not valid json").isFailure)
            assertEquals(snapshotTracks, store.state.value.tracks.size)
            val exported = store.exportBackupJson()
            val freshStore = TrackStore(java.io.File(root, "fresh_files").apply { mkdirs() }, java.io.File(root, "fresh_cache").apply { mkdirs() })
            val restored = freshStore.importBackupJson(exported).getOrThrow()
            assertTrue(restored.added > 0)
            assertEquals(store.state.value.playlists.size, freshStore.state.value.playlists.size)

            assertEquals("etc", ExportManager.sanitizeSegment("../etc"))
            assertEquals("", ExportManager.sanitizeSegment(".."))
            assertEquals("", ExportManager.sanitizeSegment("..."))
            assertEquals("a b c", ExportManager.sanitizeSegment("a/b\\c"))
            assertEquals(80, ExportManager.sanitizeSegment("x".repeat(120)).length)
            val seen = mutableSetOf<String>()
            val dupTrack = TrackItem("e1", "p", "AC/DC", "Thunder", sourcePlatform = SourcePlatform.MANUAL)
            val firstTarget = ExportManager.resolveExportTarget(dupTrack, "mp3", "Rock", ExportFolderTemplate.BY_PLAYLIST, seen)
            val secondTarget = ExportManager.resolveExportTarget(dupTrack, "mp3", "Rock", ExportFolderTemplate.BY_PLAYLIST, seen)
            assertEquals("Music/TuneArk/Rock", firstTarget.first)
            assertEquals("AC DC - Thunder.mp3", firstTarget.second)
            assertEquals("AC DC - Thunder (2).mp3", secondTarget.second)

            assertEquals("Е", trackAlphabetBucket(TrackItem("b1", "p", "Ёлка", "Прованс", sourcePlatform = SourcePlatform.MANUAL), LibrarySort.ARTIST))
            assertEquals("К", trackAlphabetBucket(TrackItem("b2", "p", "Кукрыниксы", "Шторм", sourcePlatform = SourcePlatform.MANUAL), LibrarySort.ARTIST))
            assertEquals("P", trackAlphabetBucket(TrackItem("b3", "p", "Papa Roach", "Help", sourcePlatform = SourcePlatform.MANUAL), LibrarySort.ARTIST))
            assertEquals("#", trackAlphabetBucket(TrackItem("b4", "p", "A", "«2026»", sourcePlatform = SourcePlatform.MANUAL), LibrarySort.TITLE))

            // 6. Atmosphere settings clamp & legacy backup JSON without atmosphere fields
            store.updateAtmosphere(fogSpeed = Float.NaN, fogIntensity = 9.0f, subtleAnimations = false)
            assertEquals(0.35f, store.state.value.effectiveFogSpeed, 0.001f)
            assertEquals(1.4f, store.state.value.effectiveFogIntensity, 0.001f)
            assertFalse(store.state.value.subtleAnimations)
            store.updateAtmosphere(fogSpeed = 0.85f, fogIntensity = 0.55f, subtleAnimations = true)
            assertEquals(0.85f, store.state.value.effectiveFogSpeed, 0.001f)
            assertEquals(0.55f, store.state.value.effectiveFogIntensity, 0.001f)
            assertTrue(store.state.value.subtleAnimations)

            val legacyBackupJson = """{"schemaVersion":1,"playlists":[],"tracks":[]}"""
            val testJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
            val legacyDecoded = testJson.decodeFromString<TuneArkBackupDto>(legacyBackupJson)
            assertEquals(0.35f, legacyDecoded.fogSpeed, 0.001f)
            assertEquals(0.70f, legacyDecoded.fogIntensity, 0.001f)
            assertTrue(legacyDecoded.subtleAnimations)
            assertEquals(0.45f, legacyDecoded.customBgDim, 0.001f)
            assertEquals(0f, legacyDecoded.customBgBlurDp, 0.001f)
            assertTrue(legacyDecoded.customBgFogOverlay)

            // 7. Custom background storage, store update/clear, pruning, and backup isolation
            val bgStorage = CustomBackgroundStorage(filesDir)
            val firstBg = bgStorage.saveEncodedJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3))
            val secondBg = bgStorage.saveEncodedJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 4, 5, 6))
            store.updateCustomBackground(path = secondBg.absolutePath, dim = 0.72f, blurDp = 12f, fogOverlay = false)
            bgStorage.pruneUnused(store.state.value.customBgPath)
            assertFalse(firstBg.exists())
            assertTrue(secondBg.exists())
            assertEquals(secondBg.absolutePath, store.state.value.customBgPath)
            assertEquals(0.72f, store.state.value.effectiveCustomBgDim, 0.001f)
            assertEquals(12f, store.state.value.effectiveCustomBgBlurDp, 0.001f)
            assertFalse(store.state.value.customBgFogOverlay)

            // Missing file must be cleaned up on reload, and private path must never leak in exported backup
            assertFalse(store.exportBackupJson().contains(secondBg.name))
            store.flushNow(withBackup = true)
            assertTrue(secondBg.delete())
            val reloadedStore = TrackStore(filesDir, cacheDir)
            assertNull(reloadedStore.state.value.customBgPath)

            // Clear & invalid dim/blur clamp
            reloadedStore.updateCustomBackground(path = secondBg.absolutePath, dim = Float.NaN, blurDp = 99f)
            assertNull(reloadedStore.state.value.customBgPath)
            assertEquals(0.45f, reloadedStore.state.value.effectiveCustomBgDim, 0.001f)
            assertEquals(28f, reloadedStore.state.value.effectiveCustomBgBlurDp, 0.001f)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `v05 link resolver apple songId search dedup and undo restore work safely`() {
        // 1. Shortener & mirror host normalization
        assertTrue(LinkResolver.isShortenerHost("on.soundcloud.com"))
        assertTrue(LinkResolver.isShortenerHost("vk.cc"))
        assertTrue(LinkResolver.isShortenerHost("ya.cc"))
        assertTrue(LinkResolver.isShortenerHost("vt.tiktok.com"))
        assertTrue(LinkResolver.isSupportedWebHost("www.music.yandex.ru"))
        assertTrue(LinkResolver.isSupportedWebHost("music.yandex.kz"))
        assertTrue(LinkResolver.isSupportedWebHost("on.soundcloud.com"))
        assertFalse(LinkResolver.isSupportedWebHost("evil.example.com"))

        val ymNorm = LinkResolver.resolve("https://m.music.yandex.by/album/123/track/456").getOrThrow()
        assertTrue(ymNorm is ResolvedLink.YandexMusic)

        val scShortFail = LinkResolver.resolve("https://on.soundcloud.com/AbCd123")
        assertTrue(scShortFail.isFailure)

        val appleSong = LinkResolver.resolve("https://music.apple.com/us/album/example/111?i=999&uo=4").getOrThrow()
        assertTrue(appleSong is ResolvedLink.AppleMusic)
        assertEquals("song", (appleSong as ResolvedLink.AppleMusic).kind)
        assertEquals("999", appleSong.songId)

        val importer = MultiPlatformImporter(okhttp3.OkHttpClient())
        val appleJson = Json.parseToJsonElement(
            """{
              "name":"Test Album",
              "track":[
                {"name":"Intro","url":"https://music.apple.com/us/album/x/111?i=888","byArtist":{"name":"A"}},
                {"name":"Target Song","url":"https://music.apple.com/us/album/x/111?i=999","byArtist":{"name":"Artist X"}}
              ]
            }"""
        )
        val (_, applePicked) = importer.parseAppleLdJson("am1", appleJson, targetSongId = "999")
        assertEquals(1, applePicked.size)
        assertEquals("Target Song", applePicked[0].title)
        assertEquals("Artist X", applePicked[0].artist)

        // 2. Search dedup drops duplicate source entries and 30s previews when full version exists
        val deduped = AudioHealer.dedupCrossResults(
            listOf(
                CrossSearchResult("Song", "Band", "SoundCloud", "https://sc/1", 200L),
                CrossSearchResult("Song", "Band", "SoundCloud", "https://sc/2", 201L),
                CrossSearchResult("Song", "Band", "Deezer", "https://dz/1", 30L),
                CrossSearchResult("Song", "Band", "YouTube", "https://yt/1", 202L)
            )
        )
        assertEquals(2, deduped.size)
        assertEquals("SoundCloud", deduped[0].source)
        assertEquals("YouTube", deduped[1].source)

        // 3. Undo track deletion keeps file intact while removed and restores track cleanly
        val root = Files.createTempDirectory("sw_undo_test_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)
            val audioFile = File(store.audioDir, "undo_song.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val pl = PlaylistEntry("p_undo", "Undo Playlist", SourcePlatform.MANUAL)
            val tr = TrackItem(
                id = "t_undo",
                playlistId = "p_undo",
                artist = "A",
                title = "B",
                sourcePlatform = SourcePlatform.MANUAL,
                status = TrackStatus.READY_OFFLINE,
                localPath = audioFile.absolutePath,
                localExt = "mp3"
            )
            store.upsertPlaylistAndTracks(pl, listOf(tr))

            val removed = store.removeTracksByIds(listOf("t_undo"), deleteLocalFiles = false)
            assertEquals(setOf("t_undo"), removed)
            assertTrue(store.state.value.tracks.isEmpty())
            assertTrue(audioFile.exists())

            val restoredCount = store.restoreTracks(listOf(tr))
            assertEquals(1, restoredCount)
            assertEquals(1, store.state.value.tracks.size)
            assertTrue(store.state.value.tracks[0].isPlayableOffline)

            // PlaybackSnapshot defaults & serialization compatibility
            val snapJson = testJson.decodeFromString<PlaybackSnapshot>("""{"currentTrackId":"x","playbackSpeed":1.25}""")
            assertEquals(1.0f, snapJson.playbackPitch, 0.001f)
            assertNull(snapJson.abLoopStartMs)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `v06 cue parser extra importers audio fingerprint insights scrobble and backup merge work`() {
        // 1. CUE parser (Windows-1251 + 75fps + ReplayGain)
        val cueCp1251 = """
            REM REPLAYGAIN_ALBUM_GAIN -6.50 dB
            PERFORMER "Кино"
            TITLE "Группа крови"
            FILE "kino.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Группа крови"
                REM REPLAYGAIN_TRACK_GAIN -5.20 dB
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Закрой за мной дверь"
                INDEX 01 04:45:37
        """.trimIndent().toByteArray(java.nio.charset.Charset.forName("windows-1251"))
        val decodedCue = com.savewave.app.importer.CueSheetParser.decodeCueBytes(cueCp1251)
        val cueRes = com.savewave.app.importer.CueSheetParser.parse(
            rawCueText = decodedCue,
            resolvedAudioPath = "content://media/external/audio/1",
            resolvedAudioExt = "flac",
            totalAudioDurationMs = 540_000L
        )
        assertEquals(2, cueRes.tracks.size)
        assertEquals("Кино", cueRes.tracks[0].artist)
        assertEquals("Группа крови", cueRes.tracks[0].title)
        assertEquals(0L, cueRes.tracks[0].clipStartMs)
        assertEquals(285_493L, cueRes.tracks[0].clipEndMs)
        assertEquals(-5.20f, cueRes.tracks[0].replayGainDb ?: 0f, 0.01f)
        assertEquals(-6.50f, cueRes.tracks[1].replayGainDb ?: 0f, 0.01f)
        assertEquals(540_000L, cueRes.tracks[1].clipEndMs)

        // Multi-file and mixed-mode CUE safety (council BLOCK-01 & BLOCK-02 regression)
        val mixedCue = """
            FILE "disc.bin" BINARY
              TRACK 01 AUDIO
                TITLE "Music"
                INDEX 01 00:00:00
              TRACK 02 MODE1/2352
                INDEX 01 04:00:00
        """.trimIndent()
        val mixedRes = com.savewave.app.importer.CueSheetParser.parse(mixedCue, resolvedAudioPath = "content://a/1")
        assertEquals(1, mixedRes.tracks.size)
        assertEquals(0L, mixedRes.tracks[0].clipStartMs)

        val multiFileCue = """
            FILE "01.flac" WAVE
              TRACK 01 AUDIO
                TITLE "First"
                INDEX 01 00:00:00
            FILE "02.flac" WAVE
              TRACK 02 AUDIO
                TITLE "Second"
                INDEX 01 00:00:00
        """.trimIndent()
        val multiRes = com.savewave.app.importer.CueSheetParser.parse(multiFileCue, resolvedAudioPath = "content://a/2")
        assertNull(multiRes.referencedAudioFile)
        assertNull(multiRes.tracks[0].localPath)

        // 2. Extra platform link resolution & metadata parsers
        assertTrue(LinkResolver.resolve("https://zvuk.com/track/123456").getOrThrow() is ResolvedLink.Zvuk)
        assertTrue(LinkResolver.resolve("https://promodj.com/dj/tracks/123/mix").getOrThrow() is ResolvedLink.PromoDj)
        val tgLink = LinkResolver.resolve("https://t.me/rock_music_hub").getOrThrow() as ResolvedLink.TelegramChannel
        assertEquals("https://t.me/s/rock_music_hub", tgLink.canonicalUrl)
        assertTrue(LinkResolver.resolve("https://www.tiktok.com/@user/video/12345").getOrThrow() is ResolvedLink.TikTok)

        val extra = com.savewave.app.importer.ExtraPlatformImporters(OkHttpClient())
        val (_, zvTracks) = extra.parseZvukHtml("zv1", """<html><meta property="og:title" content="Слушать Ария — Штиль — Звук"></html>""")
        assertEquals(1, zvTracks.size)
        assertEquals("Ария", zvTracks[0].artist)
        assertEquals("Штиль", zvTracks[0].title)

        val (_, pdjTracks) = extra.parsePromoDjHtml("p1", """<html><meta property="og:title" content="DJ Feel - Trance Mission"><meta property="og:audio" content="https://cdn.promodj.com/track.mp3"></html>""")
        assertEquals(1, pdjTracks.size)
        assertEquals("https://cdn.promodj.com/track.mp3", pdjTracks[0].directStreamUrl)

        val (_, tgTracks) = extra.parseTelegramChannelHtml("tg1", "ch", """<div class="tgme_widget_message_document_title">Linkin Park - Numb.mp3</div>""")
        assertEquals(1, tgTracks.size)
        assertEquals("Linkin Park", tgTracks[0].artist)
        assertEquals("Numb", tgTracks[0].title)

        val ttTracks = extra.parseTikTokOembedJson("tt1", """{"title":"Kordhell - Murder In My Mind #phonk","author_name":"editmaker"}""")
        assertEquals(1, ttTracks.size)
        assertEquals("Kordhell", ttTracks[0].artist)
        assertEquals("Murder In My Mind", ttTracks[0].title)

        // 3. Offline audio energy fingerprint scale invariance
        val n = 16_000 * 4
        val waveA = ShortArray(n) { i ->
            val env = 0.3 + 0.7 * kotlin.math.sin(2.0 * Math.PI * i / 8000.0)
            val carrier = kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 16_000.0) + 0.5 * kotlin.math.sin(2.0 * Math.PI * 1320.0 * i / 16_000.0)
            (env * carrier * 12000.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        val waveScaled = ShortArray(n) { i -> (waveA[i] * 0.5).toInt().toShort() }
        val hA = com.savewave.app.recognize.AudioFingerprintEngine.computeEnergyHash(waveA)
        val hS = com.savewave.app.recognize.AudioFingerprintEngine.computeEnergyHash(waveScaled)
        assertTrue(com.savewave.app.recognize.AudioFingerprintEngine.hammingSimilarity(hA, hS) >= 0.95)

        // 4. Smart playlists & stats
        val now = System.currentTimeMillis()
        val sampleTracks = listOf(
            TrackItem("s1", "p", "Band A", "Track 1", sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = "/a.flac", localExt = "flac", durationSec = 210, playCount = 7, totalListenedMs = 1_470_000L, addedAtEpochMs = now),
            TrackItem("s2", "p", "Band B", "Long Set", sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = "/b.mp3", localExt = "mp3", durationSec = 3600, playCount = 2, addedAtEpochMs = now - 60L * 86_400_000L)
        )
        assertEquals(1, com.savewave.app.mix.LibraryInsightsEngine.filterSmartPlaylist(sampleTracks, com.savewave.app.model.SmartPlaylistKind.HIGH_QUALITY, now).size)
        assertEquals(1, com.savewave.app.mix.LibraryInsightsEngine.filterSmartPlaylist(sampleTracks, com.savewave.app.model.SmartPlaylistKind.LONG_MIXES, now).size)
        val stats = com.savewave.app.mix.LibraryInsightsEngine.buildStats(AppDatabaseState(tracks = sampleTracks))
        assertEquals(9, stats.totalPlays)
        assertEquals("Band A", stats.topArtists.first().artist)

        // 5. Scrobble helpers & backup mergeOnly preserves local settings while merging plays
        val lbPayload = com.savewave.app.network.ScrobbleManager.buildListenBrainzImportPayload(
            listOf(com.savewave.app.model.PendingScrobbleEvent("e1", "Artist", "Title", "Album", 200L, 1700000000L))
        )
        assertTrue(lbPayload.contains("\"listen_type\":\"single\""))
        assertTrue(lbPayload.contains("\"artist_name\":\"Artist\""))
        val sig = com.savewave.app.network.ScrobbleManager.computeLastFmSignature(mapOf("method" to "track.scrobble", "api_key" to "k"), "sec")
        assertEquals(32, sig.length)

        val root = Files.createTempDirectory("sw_v06_merge_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)
            store.updateSettings(themeId = AppThemeId.SUNSET)
            store.upsertPlaylistAndTracks(PlaylistEntry("p1", "P1", SourcePlatform.MANUAL), listOf(sampleTracks[0].copy(playlistId = "p1", playCount = 3)))

            val backupDto = TuneArkBackupDto(
                themeId = AppThemeId.AMOLED,
                playlists = listOf(PlaylistEntry("p1", "P1", SourcePlatform.MANUAL), PlaylistEntry("p2", "P2", SourcePlatform.MANUAL)),
                tracks = listOf(
                    BackupTrackDto("s1", "p1", "Band A", "Track 1", sourcePlatform = SourcePlatform.LOCAL_FILE, playCount = 12),
                    BackupTrackDto("s3", "p2", "Band C", "New Song", sourcePlatform = SourcePlatform.MANUAL, playCount = 1)
                )
            )
            val res = store.importBackupJson(testJson.encodeToString(backupDto), mergeOnly = true).getOrThrow()
            assertEquals(1, res.added)
            assertEquals(1, res.kept)
            assertEquals(AppThemeId.SUNSET, store.state.value.effectiveTheme)
            assertEquals(12, store.state.value.tracks.first { it.id == "s1" }.playCount)
            assertEquals(2, store.state.value.tracks.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `regression checks for scrobble cue insights fingerprint playlist store and sanitizer`() {
        // 1. ScrobbleManager Last.fm HTTP 200 JSON error parsing + TrackStore.applyScrobbleFlushResults concurrency safety
        assertEquals(9, com.savewave.app.network.ScrobbleManager.parseLastFmErrorCode("""{"error":9,"message":"Invalid session key"}"""))
        assertNull(com.savewave.app.network.ScrobbleManager.parseLastFmErrorCode("""{"scrobbles":{"@attr":{"accepted":1}}}"""))

        val tmpRoot = Files.createTempDirectory("sw_reg_").toFile()
        try {
            val store = TrackStore(File(tmpRoot, "files").apply { mkdirs() }, File(tmpRoot, "cache").apply { mkdirs() })
            val nowSec = System.currentTimeMillis() / 1000L
            store.enqueuePendingScrobble(com.savewave.app.model.PendingScrobbleEvent("ev1", "Art", "T1", null, 180L, nowSec, sentListenBrainz = false, sentLastFm = false))
            store.enqueuePendingScrobble(com.savewave.app.model.PendingScrobbleEvent("ev2", "Art", "T2", null, 180L, nowSec + 5, sentListenBrainz = false, sentLastFm = true))
            val rem = store.applyScrobbleFlushResults(lbSentIds = setOf("ev1"), lfmSentIds = emptySet(), lbTtlCutoffSec = nowSec - 86_400L, listenBrainzEnabled = true, lastFmEnabled = true)
            assertEquals(2, rem)
            assertTrue(store.state.value.pendingScrobbles.first { it.id == "ev1" }.sentListenBrainz)
            assertFalse(store.state.value.pendingScrobbles.first { it.id == "ev1" }.sentLastFm)
            val rem2 = store.applyScrobbleFlushResults(lbSentIds = setOf("ev2"), lfmSentIds = setOf("ev1"), lbTtlCutoffSec = nowSec - 86_400L, listenBrainzEnabled = true, lastFmEnabled = true)
            assertEquals(0, rem2)

            // LRU resume eviction (>200 entries evicts oldest unaccessed key) + incremental shared playlist + non-merge playlist metadata
            for (i in 0 until 205) {
                store.updateTrackResumePosition("t_$i", 30_000L, 900_000L)
            }
            assertEquals(200, store.state.value.perTrackPositionsMs.size)
            assertFalse("t_0" in store.state.value.perTrackPositionsMs)
            assertTrue("t_204" in store.state.value.perTrackPositionsMs)

            val sharedPl = PlaylistEntry("shared", "Полученные файлы", SourcePlatform.LOCAL_FILE)
            store.syncPlaylistIncremental(sharedPl, listOf(TrackItem("sh1", "shared", "A1", "S1", sourcePlatform = SourcePlatform.LOCAL_FILE)))
            store.syncPlaylistIncremental(sharedPl, listOf(TrackItem("sh2", "shared", "A2", "S2", sourcePlatform = SourcePlatform.LOCAL_FILE)))
            assertEquals(2, store.state.value.tracks.count { it.playlistId == "shared" })

            val backupNonMerge = TuneArkBackupDto(
                playlists = listOf(PlaylistEntry("shared", "Переименован", SourcePlatform.LOCAL_FILE)),
                tracks = emptyList()
            )
            store.importBackupJson(testJson.encodeToString(backupNonMerge), mergeOnly = false).getOrThrow()
            assertEquals("Переименован", store.state.value.playlists.first { it.id == "shared" }.name)
        } finally {
            tmpRoot.deleteRecursively()
        }

        // 2. CueSheetParser: UTF-16LE BOM, unquoted WAVE title, missing INDEX pairing
        val cueRaw = "TITLE \"Album\"\nFILE \"mix.flac\" WAVE\n  TRACK 01 AUDIO\n    TITLE Track Zero\n  TRACK 02 AUDIO\n    TITLE Track WAVE\n    INDEX 01 01:00:00\n  TRACK 03 AUDIO\n    TITLE Third\n    INDEX 01 02:30:00\n"
        val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + cueRaw.toByteArray(Charsets.UTF_16LE)
        val decodedCue = com.savewave.app.importer.CueSheetParser.decodeCueBytes(utf16Bytes)
        val cueAudio = Files.createTempFile("mix_", ".flac").toFile()
        val parsedCue = try {
            com.savewave.app.importer.CueSheetParser.parse(decodedCue, fallbackName = "Fallback", resolvedAudioPath = cueAudio.absolutePath, totalAudioDurationMs = 300_000L)
        } finally {
            cueAudio.delete()
        }
        assertEquals(2, parsedCue.tracks.size)
        assertEquals("Track WAVE", parsedCue.tracks[0].title)
        assertEquals(60_000L, parsedCue.tracks[0].clipStartMs)
        assertEquals(150_000L, parsedCue.tracks[0].clipEndMs)

        // 3. AudioFingerprintEngine.bestAlignedSimilarity shift tolerance + LibraryInsightsEngine + voice query matching
        val n = 16_000 * 4
        val waveBase = ShortArray(n) { i -> ((kotlin.math.sin(2.0 * Math.PI * 330.0 * i / 16_000.0) * (0.4 + 0.6 * kotlin.math.sin(2.0 * Math.PI * i / 5000.0))) * 10000.0).toInt().toShort() }
        val shiftSamples = 16_000 / 2 // 0.5s shift (within +-6 frames)
        val waveShifted = ShortArray(n) { i -> if (i + shiftSamples < n) waveBase[i + shiftSamples] else 0 }
        assertTrue(com.savewave.app.recognize.AudioFingerprintEngine.bestAlignedSimilarity(
            com.savewave.app.recognize.AudioFingerprintEngine.computeEnergyHash(waveBase),
            com.savewave.app.recognize.AudioFingerprintEngine.computeEnergyHash(waveShifted)
        ) >= 0.70)

        val now = System.currentTimeMillis()
        val freshZero = TrackItem("f0", "p", "NewArt", "Fresh", sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = "/x.mp3", durationSec = 200, lastPlayedAtMs = 0L, addedAtEpochMs = now)
        assertTrue(com.savewave.app.mix.LibraryInsightsEngine.filterSmartPlaylist(listOf(freshZero), com.savewave.app.model.SmartPlaylistKind.FORGOTTEN, now).isEmpty())
        val statsNoDouble = com.savewave.app.mix.LibraryInsightsEngine.buildStats(AppDatabaseState(
            tracks = listOf(freshZero.copy(playCount = 0)),
            feedbackEvents = listOf(
                TrackFeedbackEvent("f0", "NewArt", "Fresh", TrackFeedbackEventType.PLAY, now),
                TrackFeedbackEvent("f0", "NewArt", "Fresh", TrackFeedbackEventType.COMPLETE, now + 1000)
            )
        ))
        assertEquals(1, statsNoDouble.totalPlays)
        assertTrue(SaveWaveMediaService.matchesTrackQuery(freshZero, "newart fresh"))

        // 4. PlaylistParsers YM dedupe + .flac skip + XrayConfigSanitizer DNS object / block strip / IPOnDemand
        val (_, ymDeduped) = PlaylistParsers.parseYandexPlaylistJson("p", """{"title":"YM","tracks":[{"id":"1","title":"A"},{"id":"1","title":"A dup"}]}""")
        assertEquals(1, ymDeduped.size)
        val m3uFlac = PlaylistParsers.parseM3uOrText("p", "#EXTINF:180,Art - Song\n/music/Art - Song.flac\n")
        assertEquals(1, m3uFlac.size)

        val hijackCfg = """{"dns":{"servers":[{"address":"127.0.0.1"},"8.8.8.8"]},"outbounds":[{"tag":"block","protocol":"freedom"},{"tag":"proxy","protocol":"vless"}],"routing":{"rules":[{"type":"field","port":"0-65535","outboundTag":"direct"}]}}"""
        val sanitized = XrayConfigSanitizer.renderConfigForPort(XrayConfigSanitizer.parseSubscriptionProfiles(hijackCfg).single(), 10808)
        assertTrue(sanitized.contains("\"domainStrategy\":\"IPOnDemand\""))
        assertTrue(sanitized.contains("\"protocol\":\"blackhole\""))
        assertFalse(sanitized.contains("\"address\":\"127.0.0.1\""))
        assertFalse(sanitized.contains("\"tag\":\"block\",\"protocol\":\"freedom\""))
    }

    @Test
    fun `v060 eq profiles band resampling storage inspector and custom lyrics work safely`() = kotlinx.coroutines.runBlocking {
        // 1. EQ band resampling across device band counts
        val resampledUp = SaveWaveMediaService.resampleBands(listOf(600, 0, -400), targetBands = 5, minMb = -1500, maxMb = 1500)
        assertEquals(listOf(600, 300, 0, -200, -400), resampledUp)
        val clamped = SaveWaveMediaService.resampleBands(listOf(3000, -3000), targetBands = 2, minMb = -1500, maxMb = 1500)
        assertEquals(listOf(1500, -1500), clamped)

        // 2. EQ per-BT-device LRU-30 pinning active device + backup roundtrip
        val root = Files.createTempDirectory("sw_v060_").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)

            val activeKey = "8:wh-1000xm5"
            store.saveEqProfile(activeKey, com.savewave.app.model.EqProfileConfig(enabled = true, bassStrength = 400, bandLevelsMb = listOf(200, 100)), activeDeviceKey = activeKey)
            for (i in 1..35) {
                store.saveEqProfile("8:dev_$i", com.savewave.app.model.EqProfileConfig(enabled = true, bassStrength = i * 10), activeDeviceKey = activeKey)
            }
            assertEquals(30, store.state.value.bluetoothEqProfiles.size)
            assertTrue(activeKey in store.state.value.bluetoothEqProfiles)
            assertEquals(400, store.getEqProfile(activeKey).bassStrength)

            // Verify reading oldest profile promotes it to MRU tail, sparing it when adding a new active 31st device
            val oldestKey = store.state.value.bluetoothEqProfiles.keys.elementAt(0)
            val secondOldestKey = store.state.value.bluetoothEqProfiles.keys.elementAt(1)
            val touchedCfg = store.getEqProfile(oldestKey)
            assertEquals(oldestKey, store.state.value.bluetoothEqProfiles.keys.last())
            store.saveEqProfile("8:brand_new", com.savewave.app.model.EqProfileConfig(enabled = true, bassStrength = 999), activeDeviceKey = "8:brand_new")
            assertEquals(30, store.state.value.bluetoothEqProfiles.size)
            assertTrue(oldestKey in store.state.value.bluetoothEqProfiles)
            assertFalse(secondOldestKey in store.state.value.bluetoothEqProfiles)
            // Re-saving unchanged profile also promotes it to MRU tail
            store.saveEqProfile(oldestKey, touchedCfg, activeDeviceKey = oldestKey)
            assertEquals(oldestKey, store.state.value.bluetoothEqProfiles.keys.last())

            val backupJson = store.exportBackupJson()
            val store2 = TrackStore(File(root, "files2").apply { mkdirs() }, File(root, "cache2").apply { mkdirs() })
            store2.importBackupJson(backupJson, mergeOnly = false).getOrThrow()
            assertEquals(999, store2.getEqProfile("8:brand_new").bassStrength)

            // 3. StorageInspector protects active track files and pendingUndo paths from orphan cleanup
            val keptAudio = File(store.audioDir, "kept.m4a").apply { writeBytes(ByteArray(2048)) }
            val undoAudio = File(store.audioDir, "undo.m4a").apply { writeBytes(ByteArray(4096)) }
            val orphanAudio = File(store.audioDir, "orphan.m4a").apply { writeBytes(ByteArray(1024)) }
            File(store.mixCacheDir, "tmp.m4a").apply { writeBytes(ByteArray(512)) }
            File(filesDir, "covers/abc.img").apply { parentFile?.mkdirs(); writeBytes(ByteArray(256)) }

            store.upsertPlaylistAndTracks(
                PlaylistEntry("p1", "Main", SourcePlatform.MANUAL),
                listOf(TrackItem("k1", "p1", "Art", "Kept", sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = keptAudio.absolutePath))
            )
            val excluded = setOf(undoAudio.absolutePath)
            val stats = com.savewave.app.data.StorageInspector.inspect(store, cacheDir, filesDir, excluded)
            assertEquals(2048L + 4096L, stats.audioTracksBytes)
            assertEquals(1, stats.orphanAudioCount)
            assertEquals(1024L, stats.orphanAudioBytes)

            val pruned = com.savewave.app.data.StorageInspector.pruneOrphanAudio(store, excluded)
            assertEquals(1, pruned)
            assertTrue(keptAudio.isFile)
            assertTrue(undoAudio.isFile)
            assertFalse(orphanAudio.isFile)

            val freed = com.savewave.app.data.StorageInspector.clearCaches(store, cacheDir, filesDir, null, excluded)
            assertTrue(freed >= 512L + 256L)

            // 4. Custom LRC lyrics persistence & parsing + Auto SmartPlaylistKind check
            val lyricsDir = File(filesDir, "lyrics").apply { mkdirs() }
            val saved = ArtworkAndLyricsRepository.saveCustomLyricsToDir(lyricsDir, "Artist", "Song", "[00:05.00] First line\n[00:10.50] Second")
            val parsed = ArtworkAndLyricsRepository.parseLrc(saved.syncedLyrics.orEmpty())
            assertEquals(2, parsed.size)
            assertEquals(5_000L, parsed[0].timeMs)
            assertTrue(lyricsDir.listFiles()?.any { it.extension == "json" } == true)
            ArtworkAndLyricsRepository.saveCustomLyricsToDir(lyricsDir, "Artist", "Song", "")
            assertTrue(lyricsDir.listFiles()?.isEmpty() != false)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `v070 similar wave lrc step stamp single playlist backup and dynamicCoverFog`() {
        val root = Files.createTempDirectory("tuneark_v070_test").toFile()
        try {
            val fSeed = File(root, "seed.mp3").apply { writeBytes(ByteArray(2048)) }
            val fSame = File(root, "same.mp3").apply { writeBytes(ByteArray(2048)) }
            val fDupSeed = File(root, "dup.mp3").apply { writeBytes(ByteArray(2048)) }
            val fPlaylist = File(root, "pl.mp3").apply { writeBytes(ByteArray(2048)) }
            val fOther = File(root, "other.mp3").apply { writeBytes(ByteArray(2048)) }
            val fBad = File(root, "bad.mp3").apply { writeBytes(ByteArray(2048)) }

            val seed = TrackItem("w_seed", "p_wave", "M83", "Midnight City", albumName = "Hurry Up", durationSec = 244L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fSeed.absolutePath)
            val dupSeed = TrackItem("w_dup", "p_other", "M83", "Midnight City", albumName = "Hurry Up", durationSec = 244L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fDupSeed.absolutePath)
            val sameArtist = TrackItem("w_same", "p_other", "M83", "Wait", albumName = "Hurry Up", durationSec = 250L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fSame.absolutePath)
            val samePlaylist = TrackItem("w_pl", "p_wave", "Kavinsky", "Nightcall", durationSec = 258L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fPlaylist.absolutePath)
            val otherTrack = TrackItem("w_other", "p_other", "Daft Punk", "Veridis Quo", durationSec = 345L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fOther.absolutePath)
            val dislikedTrack = TrackItem("w_bad", "p_wave", "Noisy Band", "Skip Me", durationSec = 240L, sourcePlatform = SourcePlatform.LOCAL_FILE, status = TrackStatus.READY_OFFLINE, localPath = fBad.absolutePath)

            val now = System.currentTimeMillis()
            val dbState = AppDatabaseState(
                tracks = listOf(seed, dupSeed, sameArtist, samePlaylist, otherTrack, dislikedTrack),
                feedbackEvents = listOf(TrackFeedbackEvent("w_bad", "Noisy Band", "Skip Me", TrackFeedbackEventType.DISLIKE, now))
            )
            val wave1 = kotlinx.coroutines.runBlocking {
                DailyMixEngine.buildSimilarTrackQueue(seed, dbState, OkHttpClient(), allowNetwork = false, targetSize = 10, nowMs = now)
            }
            val wave2 = kotlinx.coroutines.runBlocking {
                DailyMixEngine.buildSimilarTrackQueue(seed, dbState, OkHttpClient(), allowNetwork = false, targetSize = 10, nowMs = now)
            }
            assertEquals(wave1.map { it.id }, wave2.map { it.id })
            assertEquals("w_seed", wave1.first().id)
            assertFalse("Seed duplicate must not appear", wave1.any { it.id == "w_dup" })
            assertFalse("Disliked artist must be excluded", wave1.any { it.id == "w_bad" })
            val ids = wave1.map { it.id }
            assertTrue(ids.indexOf("w_same") in 1 until ids.indexOf("w_pl"))
            assertTrue(ids.indexOf("w_pl") < ids.indexOf("w_other"))

            val (stamped1, cursor1) = com.savewave.app.ui.stampCurrentLrcLine("First line\n\n[00:05.00] Second line", 2, "[00:01.20]")
            assertEquals("[00:01.20] First line\n\n[00:05.00] Second line", stamped1)
            val nextIdx = stamped1.indexOf("[00:05.00]")
            assertEquals(nextIdx, cursor1)
            val (stamped2, cursor2) = com.savewave.app.ui.stampCurrentLrcLine(stamped1, cursor1, "[00:06.40]")
            assertEquals("[00:01.20] First line\n\n[00:06.40] Second line", stamped2)
            assertEquals(stamped2.length, cursor2)

            val store = TrackStore(File(root, "f1").apply { mkdirs() }, File(root, "c1").apply { mkdirs() })
            store.upsertPlaylistAndTracks(PlaylistEntry("p_keep", "Keep", SourcePlatform.MANUAL), listOf(seed.copy(id = "k1", playlistId = "p_keep")))
            store.upsertPlaylistAndTracks(PlaylistEntry("p_drop", "Drop", SourcePlatform.MANUAL), listOf(otherTrack.copy(id = "d1", playlistId = "p_drop")))
            store.updateAtmosphere(dynamicCoverFog = false)
            assertFalse(store.state.value.dynamicCoverFog)

            val scopedJson = store.exportPlaylistBackupJson("p_keep")
            val storeScoped = TrackStore(File(root, "f2").apply { mkdirs() }, File(root, "c2").apply { mkdirs() })
            val res = storeScoped.importBackupJson(scopedJson, mergeOnly = true).getOrThrow()
            assertEquals(1, res.added)
            assertTrue(storeScoped.state.value.playlists.any { it.id == "p_keep" })
            assertFalse(storeScoped.state.value.playlists.any { it.id == "p_drop" })
            assertTrue(storeScoped.state.value.tracks.any { it.id == "k1" })
            assertFalse(storeScoped.state.value.tracks.any { it.id == "d1" })

            val fullJson = store.exportBackupJson()
            val storeFull = TrackStore(File(root, "f3").apply { mkdirs() }, File(root, "c3").apply { mkdirs() })
            storeFull.importBackupJson(fullJson, mergeOnly = false).getOrThrow()
            assertFalse(storeFull.state.value.dynamicCoverFog)
        } finally {
            root.deleteRecursively()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun replayGainAudioProcessorAndPeakBackupRoundTrip() {
        val processor = ReplayGainAudioProcessor()
        val fmt16 = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT
        )
        val outFmt = processor.configure(fmt16)
        assertEquals(fmt16, outFmt)
        processor.setTrackGain(enabled = true, trackGainDb = -6.0f, trackPeak = 0.8f)
        processor.flush()

        val pcmIn = java.nio.ByteBuffer.allocateDirect(4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(16000)
            .putShort(-16000)
        pcmIn.flip()
        processor.queueInput(pcmIn)
        val pcmOut = processor.output
        assertEquals(4, pcmOut.remaining())
        val left = pcmOut.order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort().toInt()
        assertTrue("Expected attenuated PCM16 sample, got $left", left in 4000..7000)

        // Unsupported encoding (8-bit) must be rejected/passthrough (AudioFormat.NOT_SET)
        val fmt8 = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            44_100,
            2,
            androidx.media3.common.C.ENCODING_PCM_8BIT
        )
        assertEquals(androidx.media3.common.audio.AudioProcessor.AudioFormat.NOT_SET, processor.configure(fmt8))

        // Verify replayGainPeak round-trips through TrackStore JSON backup
        val root = Files.createTempDirectory("sw_rg_peak").toFile()
        try {
            val store = TrackStore(File(root, "f1").apply { mkdirs() }, File(root, "c1").apply { mkdirs() })
            val tr = TrackItem(
                id = "rg1",
                playlistId = "p1",
                artist = "Artist",
                title = "Peak Track",
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                status = TrackStatus.READY_OFFLINE,
                replayGainDb = -4.2f,
                replayGainPeak = 0.94f
            )
            store.upsertPlaylistAndTracks(PlaylistEntry("p1", "Mix", SourcePlatform.LOCAL_FILE), listOf(tr))
            val backupJson = store.exportBackupJson()
            val store2 = TrackStore(File(root, "f2").apply { mkdirs() }, File(root, "c2").apply { mkdirs() })
            store2.importBackupJson(backupJson, mergeOnly = false).getOrThrow()
            val restored = store2.state.value.tracks.first { it.id == "rg1" }
            assertEquals(-4.2f, restored.replayGainDb ?: 0f, 0.01f)
            assertEquals(0.94f, restored.replayGainPeak ?: 0f, 0.01f)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun selectiveCleanupFiltersByPlatformAndPrunesEmptyPlaylistsSafely() {
        val root = Files.createTempDirectory("sw_sel_clean").toFile()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)

            val ymFile = File(store.audioDir, "ym1.mp3").apply { writeBytes(ByteArray(8192) { 1 }) }
            val vkFile = File(store.audioDir, "vk1.mp3").apply { writeBytes(ByteArray(8192) { 2 }) }
            val extFile = File(root, "external_user_song.mp3").apply { writeBytes(ByteArray(8192) { 3 }) }

            val ymTrack1 = TrackItem(
                id = "ym1",
                playlistId = "pl_ym",
                artist = "YM Artist",
                title = "YM Song 1",
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                status = TrackStatus.READY_OFFLINE,
                localPath = ymFile.absolutePath,
                localExt = "mp3"
            )
            val ymTrack2 = TrackItem(
                id = "ym2",
                playlistId = "pl_ym",
                artist = "YM Artist",
                title = "YM Song 2",
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                status = TrackStatus.AVAILABLE_ORIGINAL
            )
            val vkTrack1 = TrackItem(
                id = "vk1",
                playlistId = "pl_vk",
                artist = "VK Artist",
                title = "VK Song 1",
                sourcePlatform = SourcePlatform.VK,
                status = TrackStatus.READY_OFFLINE,
                localPath = vkFile.absolutePath,
                localExt = "mp3"
            )
            val localTrack = TrackItem(
                id = "loc1",
                playlistId = "pl_loc",
                artist = "Local Artist",
                title = "External Song",
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                status = TrackStatus.READY_OFFLINE,
                localPath = extFile.absolutePath,
                localExt = "mp3"
            )

            store.upsertPlaylistAndTracks(PlaylistEntry("pl_ym", "Яндекс Музыка", SourcePlatform.YANDEX_MUSIC), listOf(ymTrack1, ymTrack2))
            store.upsertPlaylistAndTracks(PlaylistEntry("pl_vk", "ВКонтакте", SourcePlatform.VK), listOf(vkTrack1))
            store.upsertPlaylistAndTracks(PlaylistEntry("pl_loc", "Телефон", SourcePlatform.LOCAL_FILE), listOf(localTrack))

            // Predicate selects ONLY Yandex Music tracks across ALL_LIBRARY
            val all = store.state.value.tracks
            val onlyYm = com.savewave.app.ui.filterTracksForCleanup(
                allTracks = all,
                currentViewTracks = listOf(vkTrack1),
                scope = com.savewave.app.ui.CleanupScope.ALL_LIBRARY,
                platform = SourcePlatform.YANDEX_MUSIC,
                status = com.savewave.app.ui.CleanupStatus.ALL
            )
            assertEquals(setOf("ym1", "ym2"), onlyYm.map { it.id }.toSet())

            // Files-only reset with onlyAppOwned=true resets ym1 (app-owned) but never touches external local file
            val resetIds = store.resetDownloadedFiles(listOf("ym1", "loc1"), onlyAppOwned = true)
            assertEquals(setOf("ym1"), resetIds)
            assertFalse("App-owned YM file must be deleted", ymFile.exists())
            assertTrue("External file must never be deleted", extFile.exists())
            val ym1AfterReset = store.state.value.tracks.first { it.id == "ym1" }
            assertEquals(TrackStatus.AVAILABLE_ORIGINAL, ym1AfterReset.status)
            assertNull(ym1AfterReset.localPath)

            // Full selective deletion of YM tracks prunes empty YM playlist while keeping VK & local intact
            val removedIds = store.removeTracksByIds(onlyYm.map { it.id }, deleteLocalFiles = true, pruneEmptyPlaylists = true)
            assertEquals(setOf("ym1", "ym2"), removedIds)
            assertTrue(store.state.value.playlists.none { it.id == "pl_ym" })
            assertTrue(store.state.value.playlists.any { it.id == "pl_vk" })
            assertTrue("VK file must remain intact", vkFile.exists())
            assertEquals(setOf("vk1", "loc1"), store.state.value.tracks.map { it.id }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun batchDownloadFilterAndTrackProgressFormattingWorkDeterministically() {
        val tracks = listOf(
            TrackItem(id = "t1", playlistId = "p1", artist = "A", title = "Ready", sourcePlatform = SourcePlatform.VK, status = TrackStatus.READY_OFFLINE, localPath = "/a.mp3"),
            TrackItem(id = "t2", playlistId = "p1", artist = "B", title = "Avail", sourcePlatform = SourcePlatform.VK, status = TrackStatus.AVAILABLE_ORIGINAL, originalAvailable = true),
            TrackItem(id = "t3", playlistId = "p1", artist = "C", title = "Blocked", sourcePlatform = SourcePlatform.VK, status = TrackStatus.BLOCKED_NEEDS_HEAL, originalAvailable = false),
            TrackItem(id = "t4", playlistId = "p1", artist = "D", title = "Healing", sourcePlatform = SourcePlatform.VK, status = TrackStatus.HEALING, originalAvailable = false),
            TrackItem(id = "t5", playlistId = "p1", artist = "E", title = "Unknown", sourcePlatform = SourcePlatform.VK, status = TrackStatus.METADATA_UNKNOWN, originalAvailable = false)
        )
        val allDownloadable = com.savewave.app.ui.filterDownloadableTracks(tracks, onlyBlocked = false)
        assertEquals(listOf("t2", "t3"), allDownloadable.map { it.id })
        val blockedOnly = com.savewave.app.ui.filterDownloadableTracks(tracks, onlyBlocked = true)
        assertEquals(listOf("t3"), blockedOnly.map { it.id })

        val dlText = com.savewave.app.ui.formatTrackDownloadProgressText(
            stage = "Скачивание",
            bytesRead = 2L * 1024L * 1024L,
            totalBytes = 5L * 1024L * 1024L,
            percent = 40
        )
        assertTrue("Expected percent and MB in '$dlText'", dlText.contains("40%") && dlText.contains("2.0 / 5.0 МБ"))
        assertEquals("Поиск источника…", com.savewave.app.ui.formatTrackDownloadProgressText("Поиск", 0L, -1L, null))
        assertEquals("Проверка и запись тегов…", com.savewave.app.ui.formatTrackDownloadProgressText("Теги", 0L, -1L, 100))
    }

    @Test
    fun youtubeUserAgentMatchesClientAndFlacWinsCrossPlatformDedup() {
        val androidUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?itag=251&c=ANDROID&expire=999999"
        val iosUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?itag=140&c=IOS&expire=999999"
        val webUrl = "https://rr3---sn-test.googlevideo.com/videoplayback?itag=251&c=WEB&expire=999999"
        assertTrue(com.savewave.app.healer.CoreAudioHealer.userAgentForStreamUrl(androidUrl).contains("com.google.android.youtube"))
        assertTrue(com.savewave.app.healer.CoreAudioHealer.userAgentForStreamUrl(iosUrl).contains("com.google.ios.youtube"))
        assertTrue(com.savewave.app.healer.CoreAudioHealer.userAgentForStreamUrl(webUrl).contains("Chrome/"))
        assertEquals("https://www.youtube.com", com.savewave.app.healer.CoreAudioHealer.extraHeadersForStreamUrl(webUrl)["Origin"])

        val root = Files.createTempDirectory("sw_flac_dedup").toFile()
        try {
            val filesDir = File(root, "f").apply { mkdirs() }
            val cacheDir = File(root, "c").apply { mkdirs() }
            val store = TrackStore(filesDir, cacheDir)
            val mp3File = File(store.audioDir, "vk_dup.mp3").apply { writeBytes(ByteArray(12_000) { 1 }) }
            val flacFile = File(store.audioDir, "ym_dup.flac").apply { writeBytes(ByteArray(32_000) { 2 }) }

            val vkTrack = TrackItem(
                id = "vk_d",
                playlistId = "pl_vk",
                artist = "Daft Punk",
                title = "Voyager",
                durationSec = 227L,
                sourcePlatform = SourcePlatform.VK,
                coverUrl = "https://example.com/vk_cover.jpg",
                status = TrackStatus.READY_OFFLINE,
                localPath = mp3File.absolutePath,
                localExt = "mp3",
                playCount = 7
            )
            val ymTrack = TrackItem(
                id = "ym_d",
                playlistId = "pl_ym",
                artist = "Daft Punk",
                title = "Voyager",
                durationSec = 227L,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                status = TrackStatus.READY_OFFLINE,
                localPath = flacFile.absolutePath,
                localExt = "flac",
                playCount = 1
            )
            store.upsertPlaylistAndTracks(PlaylistEntry("pl_vk", "ВК", SourcePlatform.VK), listOf(vkTrack))
            store.upsertPlaylistAndTracks(PlaylistEntry("pl_ym", "ЯМ", SourcePlatform.YANDEX_MUSIC), listOf(ymTrack))

            val res = store.mergeDuplicates(playlistId = null)
            assertEquals(1, res.removedCount)
            assertEquals(1, store.state.value.tracks.size)
            val winner = store.state.value.tracks.first()
            assertEquals("ym_d", winner.id)
            assertEquals("flac", winner.localExt)
            assertEquals("https://example.com/vk_cover.jpg", winner.coverUrl)
            assertEquals(7, winner.playCount)
            assertTrue("FLAC winner file must survive", flacFile.exists())
            assertFalse("Losing MP3 file must be cleaned up", mp3File.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `vk personal audio source matcher separates private markers from public playlists`() {
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource(""))
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("webview"))
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("desktop-cdp"))
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://m.vk.ru/audio"))
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://m.vk.com/audio/"))
        assertTrue(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://vk.com/audios"))
        assertFalse(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://vk.com/music/playlist/-12345_678?ref=m.vk.ru/audio"))
        assertFalse(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://m.vk.ru/audio?z=audio_playlist-123_456"))
        assertFalse(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://vk.com/audios123456"))
        assertFalse(com.savewave.app.sync.PlaylistAutoSyncWorker.isVkPersonalAudioSource("https://example.com/audio"))
    }
}
