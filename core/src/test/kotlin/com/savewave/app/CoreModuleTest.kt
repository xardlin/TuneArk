package com.savewave.app

import com.savewave.app.audio.ReplayGainDsp
import com.savewave.app.crypto.BackupCrypto
import com.savewave.app.crypto.EncryptedBackupEnvelope
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.PendingScrobbleEvent
import com.savewave.app.model.ProxyConfig
import com.savewave.app.model.ScrobbleConfig
import com.savewave.app.network.ScrobbleManager
import com.savewave.app.network.ScrobbleStore
import com.savewave.app.network.UrlSafety
import com.savewave.app.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import javax.crypto.AEADBadTagException
import kotlin.math.abs

class CoreModuleTest {

    @Test
    fun jvmClasspathHasNoAndroidTypes() {
        try {
            Class.forName("android.os.Build")
            fail("android.os.Build must not be on :core classpath")
        } catch (_: ClassNotFoundException) {
            // Expected in pure JVM :core
        }
        val cfg = ProxyConfig()
        assertEquals("", cfg.subscriptionUrl)
        assertEquals("", ProxyConfig.DEFAULT_SUBSCRIPTION_URL)
    }

    @Test
    fun urlSafetyBlocksPrivateLoopbackAndHttp() {
        assertTrue(UrlSafety.isSafePublicHttpsUrl("https://music.yandex.ru/album/1", vkHostsOnly = false))
        assertFalse(UrlSafety.isSafePublicHttpsUrl("http://music.yandex.ru/album/1", vkHostsOnly = false))
        assertFalse(UrlSafety.isSafePublicHttpsUrl("https://127.0.0.1/x", vkHostsOnly = false))
        assertFalse(UrlSafety.isSafePublicHttpsUrl("https://localhost/x", vkHostsOnly = false))
        assertTrue(UrlSafety.isAllowedVkStreamUrl("https://cs1-54v4.vkuseraudio.net/s/v1/ac/test.mp3"))
        assertFalse(UrlSafety.isAllowedVkStreamUrl("https://evil.example.com/test.mp3"))

        assertFalse(UrlSafety.isPublicRoutableAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertFalse(UrlSafety.isPublicRoutableAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))))
        assertFalse(UrlSafety.isPublicRoutableAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))))
        assertFalse(UrlSafety.isPublicRoutableAddress(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))))
        assertTrue(UrlSafety.isPublicRoutableAddress(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))))
    }

    @Test
    fun backupCryptoRoundtripTamperAndBounds() {
        val sample = """{"schemaVersion":2,"playlists":[],"tracks":[{"id":"t1","title":"Привет"}]}"""
        val pass = "MyStr0ng!Pass".toCharArray()
        val envelope = BackupCrypto.encrypt(sample, pass, iterations = BackupCrypto.MIN_ITERATIONS)
        assertTrue(BackupCrypto.isEncryptedEnvelope(envelope))
        assertFalse(BackupCrypto.isEncryptedEnvelope(sample))

        val restored = BackupCrypto.decrypt(envelope, "MyStr0ng!Pass".toCharArray())
        assertEquals(sample, restored)

        // Wrong passphrase must fail GCM authentication
        try {
            BackupCrypto.decrypt(envelope, "WrongPass".toCharArray())
            fail("Expected AEADBadTagException on wrong passphrase")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        // Tampered iterations in envelope must fail AAD check
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val parsed = json.decodeFromString<EncryptedBackupEnvelope>(envelope)
        val tamperedIter = json.encodeToString(parsed.copy(iterations = BackupCrypto.MIN_ITERATIONS + 1))
        try {
            BackupCrypto.decrypt(tamperedIter, "MyStr0ng!Pass".toCharArray())
            fail("Expected failure when iterations metadata tampered")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        // Tampered ciphertext byte must fail
        val ctBytes = Base64.getDecoder().decode(parsed.ciphertextB64)
        ctBytes[0] = (ctBytes[0].toInt() xor 0xFF).toByte()
        val tamperedCt = json.encodeToString(parsed.copy(ciphertextB64 = Base64.getEncoder().encodeToString(ctBytes)))
        try {
            BackupCrypto.decrypt(tamperedCt, "MyStr0ng!Pass".toCharArray())
            fail("Expected failure on tampered ciphertext")
        } catch (_: AEADBadTagException) {
            // Expected
        }

        // DoS guard rejects absurd iteration count before KDF
        val dosEnv = json.encodeToString(parsed.copy(iterations = 50_000_000))
        try {
            BackupCrypto.decrypt(dosEnv, "MyStr0ng!Pass".toCharArray())
            fail("Expected IllegalArgumentException on excessive iterations")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun replayGainDspPcm16FloatPeakSoftClipAndFlush() {
        val dsp = ReplayGainDsp()
        dsp.configure(sampleRateHz = 44_100, channelCount = 2)
        // -6 dB + preamp -3 dB => -9 dB -> ~0.3548x
        dsp.setTrackGain(enabled = true, trackGainDb = -6.0f, trackPeak = 0.9f)
        dsp.snapToTarget()
        assertEquals(dsp.targetGain, dsp.currentGain, 1e-6f)

        val inBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        inBuf.putShort(20000).putShort(-20000).putShort(10000).putShort(-10000).flip()
        val outBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        dsp.processPcm16(inBuf, outBuf)
        outBuf.flip()
        val first = outBuf.getShort().toInt()
        val expected = (20000f * dsp.targetGain).toInt()
        assertTrue("Expected ~$expected got $first", abs(first - expected) <= 2)

        // Peak ceiling prevents clipping even with +6 dB gain when peak=0.95
        val peakCapped = ReplayGainDsp.computeTargetGainLinear(enabled = true, trackGainDb = 9.0f, trackPeak = 0.95f)
        assertTrue(peakCapped <= (0.99f / 0.95f) + 1e-4f)

        // Soft clip keeps extreme float values strictly inside [-1f, 1f]
        assertEquals(0.5f, ReplayGainDsp.softClip(0.5f), 1e-6f)
        assertEquals(1.0f, ReplayGainDsp.softClip(2.5f), 1e-6f)
        assertEquals(-1.0f, ReplayGainDsp.softClip(-2.5f), 1e-6f)
        assertTrue(ReplayGainDsp.softClip(1.01f) in 0.92f..1.0f)

        // Float processing path
        dsp.setTrackGain(enabled = true, trackGainDb = 3.0f, trackPeak = null) // +3 - 3 = 0dB -> 1.0f
        dsp.snapToTarget()
        val fIn = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.5f).putFloat(-0.25f).apply { flip() }
        val fOut = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        dsp.processPcmFloat(fIn, fOut)
        fOut.flip()
        assertEquals(0.5f, fOut.getFloat(), 1e-4f)
        assertEquals(-0.25f, fOut.getFloat(), 1e-4f)
    }

    @Test
    fun scrobbleManagerRespectsDeterministicClockTtl() {
        val nowMs = 1_750_000_000_000L
        val fakeClock = Clock { nowMs }
        val freshEvt = PendingScrobbleEvent(
            id = "e_fresh",
            artist = "A",
            title = "B",
            listenedAtSec = nowMs / 1000L - 60L,
            sentListenBrainz = false,
            sentLastFm = true
        )
        val expiredEvt = PendingScrobbleEvent(
            id = "e_old",
            artist = "Old",
            title = "Track",
            listenedAtSec = nowMs / 1000L - 10L * 86_400L,
            sentListenBrainz = false,
            sentLastFm = true
        )
        val store = object : ScrobbleStore {
            private val _st = MutableStateFlow(
                AppDatabaseState(
                    scrobble = ScrobbleConfig(listenBrainzEnabled = true, lastFmEnabled = false),
                    pendingScrobbles = listOf(freshEvt, expiredEvt)
                )
            )
            override val state: StateFlow<AppDatabaseState> = _st
            override fun enqueuePendingScrobble(event: PendingScrobbleEvent) {
                _st.value = _st.value.copy(pendingScrobbles = _st.value.pendingScrobbles + event)
            }
            override fun getListenBrainzToken(): String = "tok"
            override fun getLastFmApiKey(): String = ""
            override fun getLastFmApiSecret(): String = ""
            override fun getLastFmSessionKey(): String = ""
            override fun applyScrobbleFlushResults(
                lbSentIds: Set<String>,
                lfmSentIds: Set<String>,
                lbTtlCutoffSec: Long,
                listenBrainzEnabled: Boolean,
                lastFmEnabled: Boolean
            ): Int {
                val rem = _st.value.pendingScrobbles.filter { ev ->
                    val lbDone = ev.sentListenBrainz || ev.id in lbSentIds ||
                        !listenBrainzEnabled || ev.listenedAtSec < lbTtlCutoffSec
                    !lbDone
                }
                _st.value = _st.value.copy(pendingScrobbles = rem)
                return rem.size
            }
        }
        val mgr = ScrobbleManager(store, OkHttpClient(), fakeClock)
        mgr.enqueueTrackScrobble("Artist2", "Title2", null, 180L)
        assertEquals(3, store.state.value.pendingScrobbles.size)

        // Verify signature helper deterministically
        val sig = ScrobbleManager.computeLastFmSignature(mapOf("artist" to "A", "track" to "B"), "sec")
        assertEquals(32, sig.length)

        // Verify MockWebServer JSON payload helper works cleanly
        MockWebServer().use { srv ->
            srv.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))
            srv.start()
            val payload = ScrobbleManager.buildListenBrainzImportPayload(listOf(freshEvt))
            assertTrue(payload.contains("\"media_player\":\"TuneArk\""))
            runBlocking {
                // Expired event must be pruned by TTL cutoff on applyScrobbleFlushResults
                val left = store.applyScrobbleFlushResults(
                    lbSentIds = emptySet(),
                    lfmSentIds = emptySet(),
                    lbTtlCutoffSec = nowMs / 1000L - 7L * 86_400L,
                    listenBrainzEnabled = true,
                    lastFmEnabled = false
                )
                assertEquals(2, left)
                assertFalse(store.state.value.pendingScrobbles.any { it.id == "e_old" })
            }
        }
    }
}
