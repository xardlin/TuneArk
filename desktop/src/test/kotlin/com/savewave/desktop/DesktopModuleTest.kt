package com.savewave.desktop

import com.savewave.app.model.AppThemeId
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.app.sync.LibraryMergeEngine
import com.savewave.desktop.audio.LibMpvCommands
import com.savewave.desktop.audio.LibMpvPlaybackEngine
import com.savewave.desktop.importer.DesktopPlaylistImporter
import com.savewave.desktop.media.DesktopArtworkAndLyrics
import com.savewave.desktop.media.SystemMediaBridge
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

    @Test
    fun desktopPlaylistEditorRecordsTombstonesAndSyncsWithoutResurrection() {
        val root = Files.createTempDirectory("tuneark_desktop_pl").toFile()
        try {
            val store = DesktopTrackStore(dataDir = root)
            val pl1 = store.createPlaylist("Mix 1")!!
            assertTrue(store.renamePlaylist(pl1.id, "Mix Renamed"))
            assertEquals("Mix Renamed", store.state.value.playlists.first { it.id == pl1.id }.name)

            store.importBackupJson(
                """{"schemaVersion":2,"playlists":[{"id":"p2","name":"Keep","sourcePlatform":"MANUAL"}],"tracks":[{"id":"t_keep","playlistId":"p2","artist":"A","title":"S1","sourcePlatform":"MANUAL","addedAtEpochMs":100},{"id":"t_del","playlistId":"${pl1.id}","artist":"B","title":"S2","sourcePlatform":"MANUAL","addedAtEpochMs":100}]}""",
                mergeOnly = true
            ).getOrThrow()

            assertTrue(store.addTrackToPlaylist("t_keep", pl1.id, copy = true))
            val cloned = store.state.value.tracks.first { it.playlistId == pl1.id && it.id != "t_del" }
            assertTrue(store.removeTrack(cloned.id))
            assertTrue(cloned.id in store.state.value.deletedTrackIds)

            val deletedCount = store.deletePlaylist(pl1.id)
            assertEquals(1, deletedCount)
            assertTrue(pl1.id in store.state.value.deletedPlaylistIds)
            assertTrue("t_del" in store.state.value.deletedTrackIds)

            // Reload and merge against stale remote containing deleted playlist & track -> no resurrection
            val reloaded = DesktopTrackStore(dataDir = root)
            val staleRemote = LibraryMergeEngine.toBackupDto(
                reloaded.state.value.copy(
                    playlists = reloaded.state.value.playlists + PlaylistEntry(pl1.id, "Mix Renamed", SourcePlatform.MANUAL, createdAtMs = 50L, lastSyncedMs = 50L),
                    tracks = reloaded.state.value.tracks + TrackItem(id = "t_del", playlistId = pl1.id, artist = "B", title = "S2", sourcePlatform = SourcePlatform.MANUAL, addedAtEpochMs = 100L),
                    deletedPlaylistIds = emptyMap(),
                    deletedTrackIds = emptyMap()
                )
            )
            val merged = LibraryMergeEngine.merge(reloaded.state.value, staleRemote, mergeOnly = true)
            assertFalse(merged.nextState.playlists.any { it.id == pl1.id })
            assertFalse(merged.nextState.tracks.any { it.id == "t_del" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun systemMediaBridgeRespectsKillSwitchAndIdempotentDispose() {
        val prev = System.getProperty("tuneark.mediaKeys")
        try {
            System.setProperty("tuneark.mediaKeys", "false")
            val engine = LibMpvPlaybackEngine(loader = { null to "disabled" })
            val handle = SystemMediaBridge.startGlobalMediaKeys(engine)
            handle.dispose()
            handle.dispose()
            assertFalse(SystemMediaBridge.openExternalUrl("https://evil.example.com/payload.msi"))
            assertFalse(SystemMediaBridge.openMusicServiceUrl("https://evil.example.com/oauth"))
            assertFalse(SystemMediaBridge.openMusicServiceUrl("http://oauth.yandex.ru/authorize"))
            assertEquals(
                "y0_AgAAAAABTestToken1234567890",
                DesktopPlaylistImporter.extractYandexOAuthToken("https://music.yandex.ru/#access_token=y0_AgAAAAABTestToken1234567890&token_type=bearer&expires_in=31536000")
            )
            assertEquals(
                "y0_AgAAAAABTestToken1234567890",
                DesktopPlaylistImporter.extractYandexOAuthToken("y0_AgAAAAABTestToken1234567890")
            )
            assertEquals(null, DesktopPlaylistImporter.extractYandexOAuthToken("https://music.yandex.ru/users/test/playlists/3"))
            assertEquals(null, DesktopPlaylistImporter.extractYandexOAuthToken("short"))

            // CDP parser & self-updater filename sanitization tests
            val sampleTargets = """[{"type":"background_page","url":"chrome-extension://abc","webSocketDebuggerUrl":"ws://127.0.0.1:9222/bg"},{"type":"page","url":"https://oauth.yandex.ru/authorize","webSocketDebuggerUrl":"ws://127.0.0.1:9222/devtools/page/123"}]"""
            assertEquals("ws://127.0.0.1:9222/devtools/page/123", com.savewave.desktop.importer.DesktopCdpAuthBridge.parseCdpPageWsUrl(sampleTargets))
            assertEquals(null, com.savewave.desktop.importer.DesktopCdpAuthBridge.parseVkPollResult("""{"done":false}"""))
            assertEquals("""{"name":"VK","tracks":[]}""", com.savewave.desktop.importer.DesktopCdpAuthBridge.parseVkPollResult("""{"done":true,"json":"{\"name\":\"VK\",\"tracks\":[]}"}"""))
            assertEquals("TuneArk-v1.5.0-Windows-x64-Setup.exe", com.savewave.desktop.media.DesktopSelfUpdater.sanitizeInstallerFilename("../../TuneArk-v1.5.0-Windows-x64-Setup.exe"))
        } finally {
            if (prev == null) System.clearProperty("tuneark.mediaKeys")
            else System.setProperty("tuneark.mediaKeys", prev)
        }
    }

    @Test
    fun desktopThemeSettingsImporterDedupeAndArtworkGuardsWorkSafely() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("tuneark_desktop_v120").toFile()
        try {
            val store = DesktopTrackStore(dataDir = root)
            store.updateThemeSettings(themeId = AppThemeId.EMERALD, fogSpeed = 0.8f, fogIntensity = 1.1f, dynamicCoverFog = false)
            val reloaded = DesktopTrackStore(dataDir = root)
            assertEquals(AppThemeId.EMERALD, reloaded.state.value.effectiveTheme)
            assertEquals(0.8f, reloaded.state.value.effectiveFogSpeed, 0.01f)
            assertFalse(reloaded.state.value.dynamicCoverFog)

            val m3uFile = File(root, "road.m3u8")
            m3uFile.writeText("\uFEFF#EXTM3U\n#EXTINF:180,Daft Punk - Voyager\nsong.mp3\n#EXTINF:180,Daft Punk - Voyager\nsong.mp3\n", Charsets.UTF_8)
            val importer = DesktopPlaylistImporter()
            val (pl, tracks) = importer.importPlaylistFile(m3uFile).getOrThrow()
            assertEquals("road", pl.name)
            val sync1 = reloaded.upsertImportedPlaylist(pl, tracks)
            val sync2 = reloaded.upsertImportedPlaylist(pl, tracks)
            assertEquals(1, sync1.added)
            assertEquals(0, sync2.added)

            val artRepo = DesktopArtworkAndLyrics(root)
            try {
                // Reject oversized embedded buffer (>4 MB) before ImageIO decode
                assertEquals(null, artRepo.decodeBoundedImage(ByteArray(4_100_000)))
                assertEquals(null, artRepo.decodeBoundedImage(byteArrayOf(1, 2, 3, 4)))
            } finally {
                artRepo.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun desktopWindowChromeColorRefAndThemePalettesAreConsistent() {
        // Win32 COLORREF is 0x00BBGGRR (BGR order, zero alpha byte)
        assertEquals(0x00281408, com.savewave.desktop.ui.DesktopWindowChrome.colorToColorRef(androidx.compose.ui.graphics.Color(0xFF081428)))
        assertEquals(0x00FFFFFF, com.savewave.desktop.ui.DesktopWindowChrome.colorToColorRef(androidx.compose.ui.graphics.Color.White))
        for (tid in AppThemeId.entries) {
            val pal = com.savewave.desktop.ui.desktopPaletteFor(tid)
            if (pal.isLight) {
                assertTrue(pal.colorScheme.onBackground.red < 0.3f)
                assertTrue(pal.colorScheme.onSurface.red < 0.3f)
            } else {
                assertTrue(pal.colorScheme.onBackground.red > 0.7f)
                assertTrue(pal.colorScheme.onSurface.red > 0.7f)
            }
        }
    }

    @Test
    fun desktopTagWriterVerifiesAudioMagicAndTextListImporterWorks() = kotlinx.coroutines.runBlocking {
        val root = Files.createTempDirectory("tuneark_desktop_v140").toFile()
        try {
            // Reject HTML / text disguise as MP3
            val htmlFake = File(root, "fake.mp3").apply { writeText("<html>not audio</html>".repeat(400)) }
            assertTrue(com.savewave.desktop.media.DesktopTagWriter.verifyAudioFile(htmlFake).isFailure)

            // Reject tiny file
            val tiny = File(root, "tiny.mp3").apply { writeBytes(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0)) }
            assertTrue(com.savewave.desktop.media.DesktopTagWriter.verifyAudioFile(tiny).isFailure)

            // Valid audio magic helper checks
            assertTrue(com.savewave.desktop.media.DesktopTagWriter.hasRecognizedAudioMagic(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()), 4))
            assertTrue(com.savewave.desktop.media.DesktopTagWriter.hasRecognizedAudioMagic(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()), 8))
            assertFalse(com.savewave.desktop.media.DesktopTagWriter.hasRecognizedAudioMagic(byteArrayOf('<'.code.toByte(), 'h'.code.toByte(), 't'.code.toByte(), 'm'.code.toByte()), 4))

            // Text list import + healer status transitions in DesktopTrackStore
            val importer = DesktopPlaylistImporter()
            val (pl, tracks) = importer.importTextList("Вечер", "Daft Punk - Voyager\nJustice - Genesis\n").getOrThrow()
            assertEquals("Вечер", pl.name)
            assertEquals(2, tracks.size)

            val store = DesktopTrackStore(root)
            store.upsertImportedPlaylist(pl, tracks)
            val tid = tracks.first().id
            store.markTrackHealing(tid)
            assertEquals(TrackStatus.HEALING, store.state.value.tracks.first { it.id == tid }.status)
            store.markTrackHealError(tid, "Сеть недоступна")
            val errTr = store.state.value.tracks.first { it.id == tid }
            assertEquals(TrackStatus.UNRESOLVED, errTr.status)
            assertEquals("Сеть недоступна", errTr.lastError)
            val dummyAudio = File(store.audioDir, "healed.mp3").apply { writeBytes(ByteArray(5000) { 0 }) }
            store.markTrackHealed(tid, dummyAudio, "mp3", "SoundCloud")
            val okTr = store.state.value.tracks.first { it.id == tid }
            assertEquals(TrackStatus.READY_OFFLINE, okTr.status)
            assertEquals("SoundCloud", okTr.healedSource)
            assertEquals(dummyAudio.absolutePath, okTr.localPath)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun osMediaBridgesRespectKillSwitchesAndFormatMprisMetadata() {
        val root = Files.createTempDirectory("tuneark_mpris_art").toFile()
        val prevSmtc = System.getProperty("tuneark.smtc")
        val prevMpris = System.getProperty("tuneark.mpris")
        try {
            System.setProperty("tuneark.smtc", "false")
            System.setProperty("tuneark.mpris", "false")
            val engine = LibMpvPlaybackEngine(loader = { null to "test" })
            val smtc = com.savewave.desktop.media.WindowsSmtcBridge(engine)
            assertFalse(smtc.start())
            smtc.handleButtonEvent("Play")
            smtc.handleButtonEvent("Pause")
            smtc.handleButtonEvent("Next")
            smtc.handleButtonEvent("Previous")
            smtc.dispose()

            val art = File(root, "cover.jpg").apply { writeBytes(ByteArray(128) { 1 }) }
            val mpris = com.savewave.desktop.media.LinuxMprisBridge(engine)
            assertFalse(mpris.start())
            mpris.update(
                com.savewave.app.player.PlaybackEngineState(
                    currentTrackId = "tr-1",
                    title = "Voyager",
                    artist = "Daft Punk",
                    durationMs = 227_000L,
                    isPlaying = true
                ),
                albumName = "Discovery",
                artworkFilePath = art.absolutePath,
                volume01 = 0.8f
            )
            val meta = mpris.buildMetadataMap()
            assertEquals(227_000_000L, meta["mpris:length"]?.value)
            assertEquals("Voyager", meta["xesam:title"]?.value)
            assertEquals("Discovery", meta["xesam:album"]?.value)
            assertTrue((meta["mpris:artUrl"]?.value as String).startsWith("file:"))
            mpris.dispose()
        } finally {
            if (prevSmtc == null) System.clearProperty("tuneark.smtc") else System.setProperty("tuneark.smtc", prevSmtc)
            if (prevMpris == null) System.clearProperty("tuneark.mpris") else System.setProperty("tuneark.mpris", prevMpris)
            root.deleteRecursively()
        }
    }

    @Test
    fun desktopPersistentAuthProfileAndSelectiveCleanupProtectExternalFiles() {
        val root = Files.createTempDirectory("tuneark_desk_v160").toFile()
        try {
            val profile1 = com.savewave.desktop.importer.DesktopCdpAuthBridge.savedAuthProfileDir(root)
            val profile2 = com.savewave.desktop.importer.DesktopCdpAuthBridge.savedAuthProfileDir(root)
            assertEquals(profile1.absolutePath, profile2.absolutePath)
            assertEquals("auth_profile", profile1.name)

            val store = DesktopTrackStore(root)
            val appAudio = File(store.audioDir, "ym_track.mp3").apply { writeBytes(ByteArray(8192) { 5 }) }
            val extAudio = File(root, "user_music_folder_song.mp3").apply { writeBytes(ByteArray(8192) { 9 }) }

            val plYm = com.savewave.app.model.PlaylistEntry("pl_ym", "ЯМ", SourcePlatform.YANDEX_MUSIC)
            val plLocal = com.savewave.app.model.PlaylistEntry("pl_loc", "Локальные", SourcePlatform.LOCAL_FILE)
            store.upsertImportedPlaylist(
                plYm,
                listOf(
                    TrackItem(
                        id = "ym_1",
                        playlistId = "pl_ym",
                        artist = "YM",
                        title = "Track",
                        sourcePlatform = SourcePlatform.YANDEX_MUSIC,
                        status = TrackStatus.READY_OFFLINE,
                        localPath = appAudio.absolutePath,
                        localExt = "mp3"
                    )
                )
            )
            store.upsertImportedPlaylist(
                plLocal,
                listOf(
                    TrackItem(
                        id = "loc_1",
                        playlistId = "pl_loc",
                        artist = "User",
                        title = "Song",
                        sourcePlatform = SourcePlatform.LOCAL_FILE,
                        status = TrackStatus.READY_OFFLINE,
                        localPath = extAudio.absolutePath,
                        localExt = "mp3"
                    )
                )
            )

            assertTrue(store.isAppOwnedAudioPath(appAudio.absolutePath))
            assertFalse(store.isAppOwnedAudioPath(extAudio.absolutePath))

            val reset = store.resetDownloadedFiles(listOf("ym_1", "loc_1"), onlyAppOwned = true)
            assertEquals(setOf("ym_1"), reset)
            assertFalse(appAudio.exists())
            assertTrue("External disk audio must never be deleted", extAudio.exists())

            val removed = store.removeTracksByIds(listOf("ym_1"), deleteLocalFiles = true, pruneEmptyPlaylists = true)
            assertEquals(setOf("ym_1"), removed)
            assertTrue(store.state.value.playlists.none { it.id == "pl_ym" })
            assertTrue(store.state.value.playlists.any { it.id == "pl_loc" })
        } finally {
            root.deleteRecursively()
        }
    }
}
