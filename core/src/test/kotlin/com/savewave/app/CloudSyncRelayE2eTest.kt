package com.savewave.app

import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.sync.CloudSyncClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * End-to-end test running the real Node.js zero-knowledge relay (`cloud/tuneark-sync-server/server.mjs`)
 * on an ephemeral port and syncing playlists & likes between simulated Desktop (Device A) and Android (Device B)
 * via [CloudSyncClient]. Verifies E2EE opacity on disk and ETag 409 conflict convergence.
 */
class CloudSyncRelayE2eTest {

    private fun locateServerScript(): File? {
        val candidates = listOf(
            File("cloud/tuneark-sync-server/server.mjs"),
            File("../cloud/tuneark-sync-server/server.mjs")
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun isNodeAvailable(): Boolean = runCatching {
        val p = ProcessBuilder("node", "--version").redirectErrorStream(true).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    @Test
    fun endToEndDesktopAndAndroidSyncWithZeroKnowledgeStorageAndConflictConvergence() = runBlocking {
        val script = locateServerScript()
        assumeTrue("Node.js or server.mjs unavailable in test environment", script != null && isNodeAvailable())

        val dataDir = Files.createTempDirectory("tuneark_sync_e2e_").toFile()
        val pb = ProcessBuilder("node", script!!.absolutePath).apply {
            environment()["PORT"] = "0"
            environment()["HOST"] = "127.0.0.1"
            environment()["DATA_DIR"] = dataDir.absolutePath
            environment()["TOKEN_SECRET"] = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
            redirectErrorStream(true)
        }
        val proc = pb.start()
        val serverLogs = StringBuilder()
        try {
            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            var port = -1
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                val line = reader.readLine() ?: break
                serverLogs.appendLine(line)
                if (line.startsWith("LISTEN_PORT=")) {
                    port = line.removePrefix("LISTEN_PORT=").trim().toIntOrNull() ?: -1
                    break
                }
            }
            assertTrue("Relay failed to report LISTEN_PORT. Logs:\n$serverLogs", port in 1..65535)
            // Keep draining stdout in background so server never blocks on pipe buffer
            Thread({
                runCatching {
                    while (true) {
                        val l = reader.readLine() ?: break
                        synchronized(serverLogs) { serverLogs.appendLine(l) }
                    }
                }
            }, "SyncE2eLogDrain").apply { isDaemon = true; start() }

            val baseUrl = "http://127.0.0.1:$port"
            val client = CloudSyncClient()
            val secretPassword = "SuperSecretE2eePassword!2026"

            // 1. Device A (Desktop) registers & pushes playlist + liked track
            val regA = client.registerRest(baseUrl, "alice_e2e", secretPassword.toCharArray()).getOrThrow()
            val trackA = TrackItem(
                id = "tr_desktop_1",
                playlistId = "pl_road",
                artist = "Daft Punk",
                title = "Voyager Secret Title",
                durationSec = 227L,
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                status = TrackStatus.READY_OFFLINE,
                addedAtEpochMs = 1_700_000_001_000L,
                updatedAtMs = 1_700_000_001_000L
            )
            val keyA = DailyMixEngine.trackKey(trackA.artist, trackA.title)
            val stateA0 = AppDatabaseState(
                playlists = listOf(PlaylistEntry(id = "pl_road", name = "ДорогаНаПК", sourcePlatform = SourcePlatform.LOCAL_FILE, createdAtMs = 1_700_000_001_000L, lastSyncedMs = 1_700_000_001_000L)),
                tracks = listOf(trackA),
                likedTrackKeys = setOf(keyA),
                likedTrackTimestamps = mapOf(keyA to 1_700_000_001_000L),
                cloudAccount = regA.config
            )
            val syncA1 = client.syncNow(stateA0, regA.config, regA.authToken, regA.vaultKeyB64).getOrThrow()
            assertEquals(1L, syncA1.revision)

            // 2. Device B (Android) logs in with same credentials & pulls Desktop library
            val loginB = client.loginRest(baseUrl, "alice_e2e", secretPassword.toCharArray()).getOrThrow()
            val syncB1 = client.syncNow(AppDatabaseState(cloudAccount = loginB.config), loginB.config, loginB.authToken, loginB.vaultKeyB64).getOrThrow()
            assertEquals(2L, syncB1.revision)
            assertTrue(syncB1.mergedState.playlists.any { it.id == "pl_road" && it.name == "ДорогаНаПК" })
            assertTrue(syncB1.mergedState.tracks.any { it.id == "tr_desktop_1" && it.title == "Voyager Secret Title" })
            assertTrue(keyA in syncB1.mergedState.likedTrackKeys)

            // 3. Device B (Android) adds a new playlist + track + like & pushes rev 3
            val trackB = TrackItem(
                id = "tr_android_2",
                playlistId = "pl_gym",
                artist = "Justice",
                title = "Genesis Android Track",
                durationSec = 234L,
                sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                addedAtEpochMs = 1_700_000_002_000L,
                updatedAtMs = 1_700_000_002_000L
            )
            val keyB = DailyMixEngine.trackKey(trackB.artist, trackB.title)
            val stateBModified = syncB1.mergedState.copy(
                playlists = syncB1.mergedState.playlists + PlaylistEntry(id = "pl_gym", name = "ТренировкаАндроид", sourcePlatform = SourcePlatform.YANDEX_MUSIC, createdAtMs = 1_700_000_002_000L, lastSyncedMs = 1_700_000_002_000L),
                tracks = syncB1.mergedState.tracks + trackB,
                likedTrackKeys = syncB1.mergedState.likedTrackKeys + keyB,
                likedTrackTimestamps = syncB1.mergedState.likedTrackTimestamps + (keyB to 1_700_000_002_000L)
            )
            val syncB2 = client.syncNow(stateBModified, syncB1.updatedConfig, loginB.authToken, loginB.vaultKeyB64).getOrThrow()
            assertEquals(3L, syncB2.revision)

            // 4. Device A (still at stale rev 1) adds another local track and syncs -> merges cleanly to rev 4
            val trackA2 = TrackItem(
                id = "tr_desktop_3",
                playlistId = "pl_road",
                artist = "Kavinsky",
                title = "Nightcall",
                durationSec = 258L,
                sourcePlatform = SourcePlatform.LOCAL_FILE,
                addedAtEpochMs = 1_700_000_003_000L,
                updatedAtMs = 1_700_000_003_000L
            )
            val stateAModified = syncA1.mergedState.copy(tracks = syncA1.mergedState.tracks + trackA2)
            val syncA2 = client.syncNow(stateAModified, syncA1.updatedConfig, regA.authToken, regA.vaultKeyB64).getOrThrow()
            assertEquals(4L, syncA2.revision)
            assertEquals(2, syncA2.mergedState.playlists.size)
            assertEquals(3, syncA2.mergedState.tracks.size)
            assertTrue(keyA in syncA2.mergedState.likedTrackKeys)
            assertTrue(keyB in syncA2.mergedState.likedTrackKeys)

            // 5. Verify zero-knowledge opacity: NO plaintext titles, playlists, or passwords on server disk or logs
            val allStoredText = dataDir.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.UTF_8) }
            assertFalse("Plaintext track title leaked to server disk!", allStoredText.contains("Voyager Secret Title"))
            assertFalse("Plaintext Android track leaked to server disk!", allStoredText.contains("Genesis Android Track"))
            assertFalse("Plaintext playlist name leaked to server disk!", allStoredText.contains("ДорогаНаПК"))
            assertFalse("Plaintext password leaked to server disk!", allStoredText.contains(secretPassword))
            val logsSnap = synchronized(serverLogs) { serverLogs.toString() }
            assertFalse("Plaintext title leaked to server logs!", logsSnap.contains("Voyager Secret Title"))
            assertFalse("Plaintext password leaked to server logs!", logsSnap.contains(secretPassword))
        } finally {
            proc.destroy()
            if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
            dataDir.deleteRecursively()
        }
    }
}
