package com.savewave.app

import com.savewave.app.data.AtomicFiles
import com.savewave.app.data.TrackStore
import com.savewave.app.export.ExportManager
import com.savewave.app.healer.AudioHealer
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
import java.net.InetAddress

class SaveWaveCoreTest {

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
}
