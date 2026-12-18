package com.savewave.app

import com.savewave.app.model.OpenSubsonicConfig
import com.savewave.app.model.SourcePlatform
import com.savewave.app.player.PlaybackEngineState
import com.savewave.app.remote.LanWebRemoteServer
import com.savewave.app.remote.RemoteTrackDto
import com.savewave.app.subsonic.OpenSubsonicClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class EcosystemStage3Test {

    @Test
    fun openSubsonicClientParsesPlaylistsTracksAndErrors() {
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse().setResponseCode(200).setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"Navidrome"}}"""))
            srv.enqueue(MockResponse().setResponseCode(200).setBody("""{"subsonic-response":{"status":"ok","playlists":{"playlist":[{"id":"pl1","name":"Synthwave","songCount":1}]}}}"""))
            srv.enqueue(MockResponse().setResponseCode(200).setBody("""{"subsonic-response":{"status":"ok","playlist":{"id":"pl1","name":"Synthwave","entry":[{"id":"s42","title":"Nightcall","artist":"Kavinsky","album":"OutRun","duration":258,"suffix":"flac","coverArt":"al-1"}]}}}"""))
            srv.enqueue(MockResponse().setResponseCode(200).setBody("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""))
            srv.start()

            val cfg = OpenSubsonicConfig(serverUrl = srv.url("/").toString().trimEnd('/'), username = "alice")
            val client = OpenSubsonicClient(OkHttpClient())

            val pingRes = runBlocking { client.ping(cfg, "secret") }.getOrThrow()
            assertTrue(pingRes.contains("Navidrome"))
            val pingReq = srv.takeRequest()
            assertTrue(pingReq.path!!.contains("u=alice"))
            assertTrue(pingReq.path!!.contains("t="))
            assertTrue(pingReq.path!!.contains("s="))

            val playlists = runBlocking { client.getPlaylists(cfg, "secret") }.getOrThrow()
            assertEquals(1, playlists.size)
            assertEquals("Synthwave", playlists[0].name)

            val (entry, tracks) = runBlocking { client.getPlaylistTracks(cfg, "secret", "pl1") }.getOrThrow()
            assertEquals(SourcePlatform.OPENSUBSONIC, entry.sourcePlatform)
            assertEquals(1, tracks.size)
            assertTrue(tracks[0].isStreamableSubsonic)
            assertEquals("flac", tracks[0].localExt)

            // Subsonic error inside HTTP 200 must fail
            val errRes = runBlocking { client.ping(cfg, "wrong") }
            assertTrue(errRes.isFailure)
            assertTrue(errRes.exceptionOrNull()!!.message!!.contains("Wrong username"))
        }
        assertFalse(OpenSubsonicClient.isAllowedServerUrl("http://music.public-domain.com"))
        assertTrue(OpenSubsonicClient.isAllowedServerUrl("https://music.public-domain.com"))
        assertTrue(OpenSubsonicClient.isAllowedServerUrl("http://192.168.1.25:4533"))
    }

    @Test
    fun lanWebRemoteEnforcesHostPinLockoutCsrfAndRangeStream() {
        val root = Files.createTempDirectory("tuneark_webremote").toFile()
        try {
            val audioFile = File(root, "demo.mp3").apply {
                writeBytes(ByteArray(2048) { i -> (i and 0xFF).toByte() })
            }
            var lastCmd: String? = null
            val server = LanWebRemoteServer(
                stateProvider = { PlaybackEngineState(currentTrackId = "tr1", title = "Demo", artist = "Artist", isPlaying = true) },
                tracksProvider = { listOf(RemoteTrackDto("tr1", "Artist", "Demo", 120)) },
                trackFileProvider = { id -> if (id == "tr1") audioFile else null },
                allowedRootsProvider = { listOf(root) },
                onControlCommand = { act, _ -> lastCmd = act }
            )
            val st = server.start()
            val port = server.listeningPort
            assertTrue(st.running)
            assertEquals(6, st.pin.length)

            // Wrong Host header (DNS rebinding defense) -> 403
            val ok = OkHttpClient()
            ok.newCall(
                okhttp3.Request.Builder()
                    .url("http://127.0.0.1:$port/api/state")
                    .header("Host", "evil.example.com")
                    .build()
            ).execute().use { assertEquals(403, it.code) }

            // Unauthenticated request to /api/state -> 401
            val c1 = (URL("http://127.0.0.1:$port/api/state").openConnection() as HttpURLConnection)
            assertEquals(401, c1.responseCode)

            // Valid PIN login returns HttpOnly session cookie
            val loginConn = (URL("http://127.0.0.1:$port/api/login").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                outputStream.use { it.write("""{"pin":"${st.pin}"}""".toByteArray()) }
            }
            assertEquals(200, loginConn.responseCode)
            val setCookie = loginConn.getHeaderField("Set-Cookie")
            assertTrue(setCookie.contains("HttpOnly"))
            assertTrue(setCookie.contains("SameSite=Strict"))
            val cookieVal = setCookie.substringBefore(';')

            // Wrong Origin on POST /api/control even with valid cookie -> 403 CSRF defense
            ok.newCall(
                okhttp3.Request.Builder()
                    .url("http://127.0.0.1:$port/api/control")
                    .header("Cookie", cookieVal)
                    .header("Origin", "http://evil.com")
                    .post(okhttp3.RequestBody.create(null, """{"action":"toggle"}"""))
                    .build()
            ).execute().use { assertEquals(403, it.code) }

            // Authenticated control works
            val ctrlConn = (URL("http://127.0.0.1:$port/api/control").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Cookie", cookieVal)
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                outputStream.use { it.write("""{"action":"next"}""".toByteArray()) }
            }
            assertEquals(200, ctrlConn.responseCode)
            assertEquals("next", lastCmd)

            // Authenticated Range stream 206 Partial Content
            val streamConn = (URL("http://127.0.0.1:$port/api/stream/tr1").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Cookie", cookieVal)
                setRequestProperty("Range", "bytes=0-99")
            }
            assertEquals(206, streamConn.responseCode)
            assertEquals(100, streamConn.inputStream.readBytes().size)

            server.stop()
        } finally {
            root.deleteRecursively()
        }
    }
}
