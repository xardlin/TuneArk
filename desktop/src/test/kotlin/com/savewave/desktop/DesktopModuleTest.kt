package com.savewave.desktop

import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.desktop.audio.LibMpvCommands
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopModuleTest {

    @Test
    fun libMpvCommandsFormatVolumeEqAndReplayGainCorrectly() {
        assertEquals("0.0", LibMpvCommands.mapVolume01ToMpv(-0.5f))
        assertEquals("50.0", LibMpvCommands.mapVolume01ToMpv(0.5f))
        assertEquals("100.0", LibMpvCommands.mapVolume01ToMpv(1.8f))

        assertEquals("track", LibMpvCommands.buildReplayGainMode(true))
        assertEquals("no", LibMpvCommands.buildReplayGainMode(false))

        assertEquals("", LibMpvCommands.buildEqFilterGraph(listOf(0f, 0.05f, -0.05f, 0f, 0f)))
        val eq = LibMpvCommands.buildEqFilterGraph(listOf(4.5f, 0f, -3.0f, 0f, 15.0f))
        assertTrue(eq.startsWith("lavfi=["))
        assertTrue(eq.contains("equalizer=f=60:width_type=o:w=1.2:g=4.50"))
        assertTrue(eq.contains("equalizer=f=910:width_type=o:w=1.2:g=-3.00"))
        assertTrue(eq.contains("equalizer=f=14000:width_type=o:w=1.2:g=12.00"))
    }

    @Test
    fun libMpvEngineDegradesGracefullyWhenBinaryMissing() {
        val engine = LibMpvPlaybackEngine(loader = { null to "missing test libmpv" })
        assertFalse(engine.available)
        assertTrue(engine.statusMessage.contains("missing test libmpv"))
        engine.playQueue(emptyList(), 0)
        engine.togglePlayPause()
        engine.setVolume(0.7f)
        engine.setEqBandsDb(listOf(2f, 0f, 0f, 0f, 0f))
        engine.release()
    }

    @Test
    fun desktopTrackStorePersistsAndMergesBackupSafely() {
        val root = Files.createTempDirectory("tuneark_desktop_store").toFile()
        try {
            val store = DesktopTrackStore(dataDir = root)
            val sampleBackup = """
                {
                  "schemaVersion": 2,
                  "playlists": [{"id":"p1","name":"Roadtrip","sourcePlatform":"MANUAL"}],
                  "tracks": [{"id":"t1","playlistId":"p1","artist":"Artist","title":"Song","sourcePlatform":"MANUAL","replayGainDb":-5.5,"replayGainPeak":0.91}]
                }
            """.trimIndent()
            val res = store.importBackupJson(sampleBackup, mergeOnly = true).getOrThrow()
            assertEquals(1, res.added)
            assertEquals(1, store.state.value.tracks.size)

            val trackFile = File(store.audioDir, "song.mp3").apply { writeBytes(ByteArray(256) { 1 }) }
            store.linkSyncedFiles(mapOf("t1" to trackFile))
            val reloaded = DesktopTrackStore(dataDir = root)
            val tr = reloaded.state.value.tracks.first()
            assertEquals(TrackStatus.READY_OFFLINE, tr.status)
            assertEquals(trackFile.absolutePath, tr.localPath)
            assertEquals(-5.5f, tr.replayGainDb ?: 0f, 0.01f)
            assertEquals(0.91f, tr.replayGainPeak ?: 0f, 0.01f)

            val manifest = reloaded.buildLanManifest()
            assertEquals(listOf("t1"), manifest.availableTrackIds)
            assertEquals("mp3", manifest.trackExts["t1"])
        } finally {
            root.deleteRecursively()
        }
    }
}
