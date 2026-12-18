package com.savewave.app

import com.savewave.app.sync.LanSyncClient
import com.savewave.app.sync.LanSyncCrypto
import com.savewave.app.sync.LanSyncManifestMeta
import com.savewave.app.sync.LanSyncProtocol
import com.savewave.app.sync.LanSyncServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.AEADBadTagException
import javax.crypto.spec.SecretKeySpec

class LanSyncTest {

    @Test
    fun lanSyncEndToEndManifestAndTrackTransfer() {
        val root = Files.createTempDirectory("tuneark_lansync").toFile()
        try {
            val srcDir = File(root, "src").apply { mkdirs() }
            val dstDir = File(root, "dst").apply { mkdirs() }

            val audioBytes = ByteArray(150_000) { i -> ((i * 31) and 0xFF).toByte() }
            val audioFile = File(srcDir, "track1.mp3").apply { writeBytes(audioBytes) }
            val badExe = File(srcDir, "evil.exe").apply { writeText("MZ") }

            val backupJson = """{"schemaVersion":2,"playlists":[],"tracks":[]}"""
            val server = LanSyncServer(
                manifestProvider = {
                    LanSyncManifestMeta(
                        backupJson = backupJson,
                        availableTrackIds = listOf("t1", "bad_ext"),
                        trackExts = mapOf("t1" to "mp3", "bad_ext" to "exe"),
                        trackSizes = mapOf("t1" to audioFile.length(), "bad_ext" to badExe.length())
                    )
                },
                trackFileProvider = { id ->
                    when (id) {
                        "t1" -> audioFile
                        "bad_ext" -> badExe
                        else -> null
                    }
                }
            )
            val st = server.start()
            assertTrue(st.running)
            assertEquals(6, st.pin.length)

            val client = LanSyncClient()
            val res = runBlocking {
                client.syncFromPeer(
                    host = "127.0.0.1",
                    port = st.port,
                    pin = st.pin,
                    destAudioDir = dstDir,
                    existingLocalTrackIds = emptySet()
                )
            }.getOrThrow()

            assertEquals(backupJson, res.backupJson)
            assertTrue(res.downloadedFiles.containsKey("t1"))
            assertFalse("Disallowed .exe must be rejected by server", res.downloadedFiles.containsKey("bad_ext"))
            assertArrayEquals(audioBytes, res.downloadedFiles.getValue("t1").readBytes())
            server.stop()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lanSyncWrongPinAndLockoutAfterFiveFailures() {
        val root = Files.createTempDirectory("tuneark_lockout").toFile()
        try {
            val server = LanSyncServer(
                manifestProvider = { LanSyncManifestMeta(backupJson = "{}") },
                trackFileProvider = { null }
            )
            val st = server.start()
            val wrongPin = if (st.pin == "000000") "111111" else "000000"
            val client = LanSyncClient()

            repeat(5) {
                val attempt = runBlocking {
                    client.syncFromPeer("127.0.0.1", st.port, wrongPin, root, emptySet())
                }
                assertTrue(attempt.isFailure)
            }
            assertTrue(server.currentStatus().lockedOut)

            // Even the valid PIN must now be rejected because server is locked out
            val lockedAttempt = runBlocking {
                client.syncFromPeer("127.0.0.1", st.port, st.pin, root, emptySet())
            }
            assertTrue(lockedAttempt.isFailure)

            // Rotating PIN clears lockout
            val rotated = server.rotatePin()
            assertFalse(rotated.lockedOut)
            val okAfterRotate = runBlocking {
                client.syncFromPeer("127.0.0.1", st.port, rotated.pin, root, emptySet())
            }
            assertTrue(okAfterRotate.isSuccess)
            server.stop()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun encryptedFrameChannelRejectsTamperedCiphertextAndNonLanIps() {
        assertTrue(LanSyncProtocol.isLanIpv4("192.168.1.42"))
        assertTrue(LanSyncProtocol.isLanIpv4("10.0.0.5"))
        assertTrue(LanSyncProtocol.isLanIpv4("172.16.0.9"))
        assertFalse(LanSyncProtocol.isLanIpv4("8.8.8.8"))
        assertFalse(LanSyncProtocol.isLanIpv4("172.32.0.1"))

        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val ivPrefix = ByteArray(4) { 7 }
        val wireOut = ByteArrayOutputStream()
        val sender = LanSyncCrypto.EncryptedFrameChannel(
            inp = DataInputStream(ByteArrayInputStream(ByteArray(0))),
            out = DataOutputStream(wireOut),
            sendKey = key,
            sendIvPrefix = ivPrefix,
            recvKey = key,
            recvIvPrefix = ivPrefix
        )
        sender.sendFrame("hello-tuneark".toByteArray())
        val wireBytes = wireOut.toByteArray()
        // Flip a ciphertext byte (after 4-byte length prefix)
        wireBytes[6] = (wireBytes[6].toInt() xor 0x55).toByte()

        val receiver = LanSyncCrypto.EncryptedFrameChannel(
            inp = DataInputStream(ByteArrayInputStream(wireBytes)),
            out = DataOutputStream(ByteArrayOutputStream()),
            sendKey = key,
            sendIvPrefix = ivPrefix,
            recvKey = key,
            recvIvPrefix = ivPrefix
        )
        try {
            receiver.readFrame()
            fail("Expected AEADBadTagException on tampered frame")
        } catch (_: AEADBadTagException) {
            // Expected
        }
    }
}
