package com.savewave.app

import com.savewave.app.cast.CastWireMessage
import com.savewave.app.cast.CastV2Protobuf
import com.savewave.app.cast.DlnaCastClient
import com.savewave.app.cast.FileCastMediaSource
import com.savewave.app.cast.LanCastTrackRef
import com.savewave.app.cast.LanMediaStreamServer
import com.savewave.app.cast.MdnsCastDiscovery
import com.savewave.app.crypto.BackupCrypto
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.sync.CloudSyncClient
import com.savewave.app.sync.CloudSyncVault
import com.savewave.app.sync.LibraryMergeEngine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class CloudSyncAndCastTest {

    @Test
    fun backupCryptoRejectsOverLimitBeforeEncryptAndStrictEnvelope() {
        val fakeEnv = """{"format":"tuneark-encrypted-v1","note":"not-a-real-envelope"}"""
        assertFalse(BackupCrypto.isEncryptedEnvelope(fakeEnv))

        val huge = "x".repeat(BackupCrypto.MAX_PLAINTEXT_UTF8_BYTES + 1)
        val pass = "secret123".toCharArray()
        val threw = runCatching { BackupCrypto.encrypt(huge, pass, BackupCrypto.MIN_ITERATIONS) }.isFailure
        assertTrue("Expected encrypt() to reject payloads > 20 MB", threw)
    }

    @Test
    fun cloudSyncVaultWrapRecoveryRewrapAndRollbackGuard() {
        val pwd1 = "MasterPass#2026".toCharArray()
        val prov = CloudSyncVault.provisionNewVault(pwd1, iterations = BackupCrypto.MIN_ITERATIONS)
        assertNotEquals(Base64.getEncoder().encodeToString(prov.vaultKey), prov.authSecretB64)

        val unwrappedPwd = CloudSyncVault.unwrapWithPassword(prov.keyBundle, pwd1)
        assertArrayEquals(prov.vaultKey, unwrappedPwd)

        val unwrappedRec = CloudSyncVault.unwrapWithRecoveryKey(prov.keyBundle, prov.recoveryKeyFormatted)
        assertArrayEquals(prov.vaultKey, unwrappedRec)

        // Password change does not change vaultKey
        val pwd2 = "NewStrongPass!99".toCharArray()
        val (rewrappedBundle, newAuthSecret) = CloudSyncVault.rewrapForNewPassword(
            prov.keyBundle, prov.vaultKey, pwd2, iterations = BackupCrypto.MIN_ITERATIONS
        )
        assertNotEquals(prov.authSecretB64, newAuthSecret)
        assertArrayEquals(prov.vaultKey, CloudSyncVault.unwrapWithPassword(rewrappedBundle, pwd2))

        val snap2 = CloudSyncVault.encryptSnapshot("""{"hello":"world"}""", prov.vaultKey, prov.keyBundle.vaultId, revision = 2L)
        assertEquals("""{"hello":"world"}""", CloudSyncVault.decryptSnapshot(snap2, prov.vaultKey, prov.keyBundle.vaultId, minAcceptedRevision = 2L))

        val snap1 = CloudSyncVault.encryptSnapshot("""{"old":true}""", prov.vaultKey, prov.keyBundle.vaultId, revision = 1L)
        val rollbackBlocked = runCatching {
            CloudSyncVault.decryptSnapshot(snap1, prov.vaultKey, prov.keyBundle.vaultId, minAcceptedRevision = 2L)
        }.isFailure
        assertTrue("Rollback revision must be rejected", rollbackBlocked)
    }

    @Test
    fun libraryMergePreservesLegacyZeroTimestampAndAppliesTombstonesAndLikes() {
        val pl = PlaylistEntry(id = "pl1", name = "Main", sourcePlatform = SourcePlatform.MANUAL, createdAtMs = 100L, lastSyncedMs = 100L)
        val tLegacy = TrackItem(id = "t_legacy", playlistId = "pl1", artist = "A", title = "Legacy", sourcePlatform = SourcePlatform.MANUAL, addedAtEpochMs = 0L)
        val tDoomed = TrackItem(id = "t_doomed", playlistId = "pl1", artist = "B", title = "Doomed", sourcePlatform = SourcePlatform.MANUAL, addedAtEpochMs = 50L)

        val local = AppDatabaseState(
            playlists = listOf(pl),
            tracks = listOf(tLegacy),
            likedTrackKeys = setOf("a|legacy"),
            likedTrackTimestamps = mapOf("a|legacy" to 50L)
        )
        val remoteDto = LibraryMergeEngine.toBackupDto(
            AppDatabaseState(
                playlists = listOf(pl),
                tracks = listOf(tLegacy, tDoomed),
                deletedTrackIds = mapOf("t_doomed" to 200L),
                unlikedTrackKeys = mapOf("a|legacy" to 150L)
            )
        )
        val merged = LibraryMergeEngine.merge(local, remoteDto, nowMs = 300L)
        assertEquals(listOf("t_legacy"), merged.nextState.tracks.map { it.id })
        assertFalse("Unlike at 150 > like at 50", "a|legacy" in merged.nextState.likedTrackKeys)
    }

    @Test
    fun cloudSyncClientRestRegisterLoginAnd409ConflictRetry() = runBlocking {
        val server = MockWebServer()
        val vaultStorage = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val registeredUserJson = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val putCalls = AtomicInteger(0)
        val etagSeq = AtomicInteger(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path ?: ""
                return when {
                    request.method == "POST" && p == "/v1/auth/register" -> {
                        registeredUserJson.set(request.body.readUtf8())
                        MockResponse().setResponseCode(201).setBody("""{"token":"tok1","vaultId":"v-123"}""")
                    }
                    request.method == "GET" && p.startsWith("/v1/auth/kdf") -> {
                        val reg = registeredUserJson.get()!!
                        val salt = Regex(""""kdfSaltB64"\s*:\s*"([^"]+)"""").find(reg)!!.groupValues[1]
                        val iters = Regex(""""kdfIterations"\s*:\s*(\d+)""").find(reg)!!.groupValues[1]
                        MockResponse().setResponseCode(200).setBody("""{"vaultId":"v-123","kdfSaltB64":"$salt","kdfIterations":$iters}""")
                    }
                    request.method == "POST" && p == "/v1/auth/login" -> {
                        val reg = registeredUserJson.get()!!
                        val kb = Regex(""""keyBundle"\s*:\s*(\{.*\})\s*\}""").find(reg)!!.groupValues[1]
                        val vid = Regex(""""vaultId"\s*:\s*"([^"]+)"""").find(reg)!!.groupValues[1]
                        MockResponse().setResponseCode(200).setBody("""{"token":"tok2","vaultId":"$vid","keyBundle":$kb}""")
                    }
                    request.method == "GET" && p == "/v1/vault" -> {
                        val cur = vaultStorage.get()
                        if (cur == null) MockResponse().setResponseCode(404)
                        else MockResponse().setResponseCode(200).addHeader("ETag", "\"e${etagSeq.get()}\"").setBody(cur)
                    }
                    request.method == "PUT" && p == "/v1/vault" -> {
                        val call = putCalls.incrementAndGet()
                        if (call == 1) {
                            MockResponse().setResponseCode(409)
                        } else {
                            vaultStorage.set(request.body.readUtf8())
                            MockResponse().setResponseCode(200).addHeader("ETag", "\"e${etagSeq.incrementAndGet()}\"")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.port}"
            val client = CloudSyncClient()
            val pwd = "MyPassword2026!".toCharArray()
            val reg = client.registerRest(base, "alice", pwd).getOrThrow()
            val lg = client.loginRest(base, "alice", pwd).getOrThrow()
            val local = AppDatabaseState(
                playlists = listOf(PlaylistEntry("p1", "Rock", SourcePlatform.MANUAL, createdAtMs = 10L, lastSyncedMs = 10L)),
                tracks = listOf(TrackItem(id = "t1", playlistId = "p1", artist = "Band", title = "Song", sourcePlatform = SourcePlatform.MANUAL, addedAtEpochMs = 10L))
            )
            val syncOut = client.syncNow(local, lg.config, lg.authToken, lg.vaultKeyB64).getOrThrow()
            assertEquals(2, putCalls.get())
            assertEquals(1L, syncOut.revision)
            assertNotNull(vaultStorage.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun dlnaSsrfXxeAndDidlEscaping() {
        val dlna = DlnaCastClient(allowLoopbackForTest = false)
        assertNull("Loopback blocked when allowLoopback=false", dlna.parseValidatedLanUri("http://127.0.0.1:8080/desc.xml", "127.0.0.1"))
        assertNull("Metadata IP blocked", dlna.parseValidatedLanUri("http://169.254.169.254/latest", "169.254.169.254"))
        assertNull("Mismatching sender IP blocked", dlna.parseValidatedLanUri("http://192.168.1.50:1400/xml", "192.168.1.99"))
        assertNotNull("Valid private LAN allowed", dlna.parseValidatedLanUri("http://192.168.1.50:1400/xml/desc.xml", "192.168.1.50"))

        val xxeXml = """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><root><device><friendlyName>&xxe;</friendlyName></device></root>"""
        val parsedXxe = runCatching { dlna.parseDeviceDescriptionXml(xxeXml, URI("http://192.168.1.50:1400/desc.xml"), "192.168.1.50") }
        assertTrue("XXE DOCTYPE must be rejected", parsedXxe.isFailure)

        val didl = dlna.buildDidlMetadata("http://192.168.1.10:9000/s/tok/t.mp3", LanCastTrackRef("1", "A & <B>", "C \"D\""))
        assertTrue(didl.contains("A &amp; &lt;B&gt;"))
        assertTrue(didl.contains("C &quot;D&quot;"))
    }

    @Test
    fun castV2ProtobufAndLanMediaStreamTokenRotationAndRange206() {
        val wire = CastWireMessage(sourceId = "sender-0", destinationId = "receiver-0", namespace = "urn:x-cast:com.google.cast.tp.heartbeat", payloadUtf8 = """{"type":"PING"}""")
        val decoded = CastV2Protobuf.decode(CastV2Protobuf.encode(wire))
        assertEquals(wire, decoded)

        val tmp = File.createTempFile("cast_test_", ".mp3")
        tmp.writeBytes("0123456789ABCDEF".toByteArray(Charsets.US_ASCII))
        val srv = LanMediaStreamServer()
        try {
            val url1 = srv.registerSingleTrack("127.0.0.1", "tr1", FileCastMediaSource(tmp))!!
            val http = OkHttpClient()
            http.newCall(Request.Builder().url(url1).header("Range", "bytes=2-5").get().build()).execute().use { resp ->
                assertEquals(206, resp.code)
                assertEquals("2345", resp.body!!.string())
            }
            val url2 = srv.registerSingleTrack("127.0.0.1", "tr2", FileCastMediaSource(tmp))!!
            assertNotEquals(url1, url2)
            http.newCall(Request.Builder().url(url1).get().build()).execute().use { resp ->
                assertEquals("Previous token must immediately stop working", 403, resp.code)
            }
        } finally {
            srv.stop()
            tmp.delete()
        }
    }
}
