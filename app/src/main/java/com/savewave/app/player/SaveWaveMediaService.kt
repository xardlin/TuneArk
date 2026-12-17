package com.savewave.app.player

import android.graphics.Bitmap
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.savewave.app.SaveWaveApp
import com.savewave.app.model.TrackItem
import com.savewave.app.widget.SaveWaveWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class SaveWaveMediaService : MediaLibraryService() {

    private var librarySession: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private var consecutiveErrors = 0
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastWidgetTrackId: String? = null
    private var lastWidgetBitmap: Bitmap? = null
    private var widgetCoverJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null

    private val sleepRunnable = Runnable {
        if (::player.isInitialized && player.isPlaying) {
            player.pause()
        }
        _sleepDeadlineElapsedMs.value = 0L
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val app = applicationContext as SaveWaveApp
        val store = app.trackStore

        val audioAttrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val snap = store.state.value.playback
        player.shuffleModeEnabled = snap.shuffleEnabled
        player.repeatMode = if (snap.repeatAll) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        player.setPlaybackSpeed(snap.playbackSpeed.coerceIn(0.5f, 2.0f))
        attachAudioEffects(player.audioSessionId)

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachAudioEffects(audioSessionId)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                consecutiveErrors = 0
                val tid = mediaItem?.mediaId
                store.updatePlayback { it.copy(currentTrackId = tid, positionMs = 0L) }
                pushWidgetUpdate(app)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    consecutiveErrors = 0
                } else {
                    store.updatePlayback {
                        it.copy(
                            currentTrackId = player.currentMediaItem?.mediaId,
                            positionMs = player.currentPosition.coerceAtLeast(0L)
                        )
                    }
                }
                pushWidgetUpdate(app)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                store.updatePlayback { it.copy(playbackSpeed = playbackParameters.speed) }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                store.updatePlayback { it.copy(shuffleEnabled = shuffleModeEnabled) }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                store.updatePlayback { it.copy(repeatAll = repeatMode != Player.REPEAT_MODE_OFF) }
            }

            override fun onPlayerError(error: PlaybackException) {
                consecutiveErrors++
                val maxSkips = player.mediaItemCount.coerceAtLeast(1)
                if (consecutiveErrors < maxSkips && player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                } else {
                    player.stop()
                }
            }
        })

        librarySession = MediaLibrarySession.Builder(this, player, LibraryCallback(app))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = librarySession

    override fun onDestroy() {
        mainHandler.removeCallbacks(sleepRunnable)
        _sleepDeadlineElapsedMs.value = 0L
        widgetCoverJob?.cancel()
        serviceScope.cancel()
        val app = applicationContext as? SaveWaveApp
        if (::player.isInitialized && app != null) {
            app.trackStore.updatePlayback {
                it.copy(
                    currentTrackId = player.currentMediaItem?.mediaId,
                    positionMs = player.currentPosition.coerceAtLeast(0L)
                )
            }
        }
        librarySession?.release()
        librarySession = null
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
        if (::player.isInitialized) {
            player.release()
        }
        super.onDestroy()
    }

    private fun attachAudioEffects(sessionId: Int) {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return

        val eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        val bb = runCatching { BassBoost(0, sessionId) }.getOrNull()
        equalizer = eq
        bassBoost = bb

        if (eq != null) {
            val bands = eq.numberOfBands.toInt().coerceIn(0, 10)
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val centers = (0 until bands).map { b -> (eq.getCenterFreq(b.toShort()) / 1000).coerceAtLeast(20) }
            val cur = _eqState.value
            val levels = if (cur.bandLevelsMb.size == bands) cur.bandLevelsMb else List(bands) { 0 }
            _eqState.value = cur.copy(
                bandLevelsMb = levels,
                bandCentersHz = if (centers.isNotEmpty()) centers else cur.bandCentersHz,
                minLevelMb = minMb,
                maxLevelMb = maxMb,
                audioSessionId = sessionId
            )
            applyCurrentEqToHardware()
        } else {
            _eqState.value = _eqState.value.copy(audioSessionId = sessionId)
        }
    }

    private fun applyEqConfig(
        enabled: Boolean,
        presetIndex: Int,
        bassStrength: Int,
        bandLevelsMb: List<Int>
    ) {
        _eqState.value = _eqState.value.copy(
            enabled = enabled,
            presetIndex = presetIndex,
            bassStrength = bassStrength.coerceIn(0, 1000),
            bandLevelsMb = bandLevelsMb
        )
        applyCurrentEqToHardware()
    }

    private fun applyCurrentEqToHardware() {
        val cfg = _eqState.value
        runCatching {
            equalizer?.let { eq ->
                eq.enabled = cfg.enabled
                val bands = eq.numberOfBands.toInt()
                val minMb = cfg.minLevelMb
                val maxMb = cfg.maxLevelMb
                for (i in 0 until bands) {
                    val lvl = cfg.bandLevelsMb.getOrNull(i)?.coerceIn(minMb, maxMb) ?: 0
                    eq.setBandLevel(i.toShort(), lvl.toShort())
                }
            }
        }
        runCatching {
            bassBoost?.let { bb ->
                bb.enabled = cfg.enabled && cfg.bassStrength > 0
                if (bb.strengthSupported) {
                    bb.setStrength(cfg.bassStrength.coerceIn(0, 1000).toShort())
                }
            }
        }
    }

    private fun applySleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepRunnable)
        if (minutes <= 0) {
            _sleepDeadlineElapsedMs.value = 0L
            return
        }
        val delayMs = minutes * 60_000L
        _sleepDeadlineElapsedMs.value = SystemClock.elapsedRealtime() + delayMs
        mainHandler.postDelayed(sleepRunnable, delayMs)
    }

    private fun pushWidgetUpdate(app: SaveWaveApp) {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem
        val tid = item?.mediaId
        val title = item?.mediaMetadata?.title?.toString().orEmpty().ifBlank { "TuneArk" }
        val artist = item?.mediaMetadata?.artist?.toString().orEmpty().ifBlank { "Оффлайн плеер" }
        val playing = player.isPlaying
        val existingBmp = if (tid != null && tid == lastWidgetTrackId) lastWidgetBitmap else null
        SaveWaveWidgetProvider.updateWidgetsFromService(this, title, artist, playing, existingBmp)
        if (tid != null && tid != lastWidgetTrackId) {
            lastWidgetTrackId = tid
            lastWidgetBitmap = null
            widgetCoverJob?.cancel()
            val coverUrl = item.mediaMetadata.extras?.getString("coverUrl")
            widgetCoverJob = serviceScope.launch {
                val resolvedUrl = coverUrl ?: app.artworkLyricsRepo.findCoverFallbackUrl(artist, title)
                val bmp = app.artworkLyricsRepo.loadCoverBitmap(resolvedUrl, maxPx = 192, preferRgb565 = true)
                if (tid == lastWidgetTrackId && bmp != null) {
                    lastWidgetBitmap = bmp
                    SaveWaveWidgetProvider.updateWidgetsFromService(
                        this@SaveWaveMediaService,
                        title,
                        artist,
                        ::player.isInitialized && player.isPlaying,
                        bmp
                    )
                }
            }
        }
    }

    private inner class LibraryCallback(private val app: SaveWaveApp) : MediaLibrarySession.Callback {

        @OptIn(UnstableApi::class)
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val base = super.onConnect(session, controller)
            val cmds = base.availableSessionCommands.buildUpon()
                .add(SessionCommand(ACTION_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(ACTION_SET_EQ, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmds)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_SLEEP_TIMER -> {
                    applySleepTimer(args.getInt(EXTRA_SLEEP_MINUTES, 0))
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_SET_EQ -> {
                    val enabled = args.getBoolean(EXTRA_EQ_ENABLED, false)
                    val preset = args.getInt(EXTRA_EQ_PRESET, 0)
                    val bass = args.getInt(EXTRA_EQ_BASS, 0)
                    val bands = args.getIntArray(EXTRA_EQ_BANDS)?.toList() ?: _eqState.value.bandLevelsMb
                    applyEqConfig(enabled, preset, bass, bands)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder()
                .setMediaId(ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("TuneArk Оффлайн")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val state = app.trackStore.state.value
            val children = when (parentId) {
                ROOT_ID -> {
                    val items = mutableListOf(
                        browsableFolder(ALL_OFFLINE_ID, "Вся оффлайн-музыка")
                    )
                    state.playlists.forEach { pl ->
                        items += browsableFolder("pl:${pl.id}", pl.name)
                    }
                    items
                }
                ALL_OFFLINE_ID -> playableItems(state.tracks)
                else -> {
                    val pid = parentId.removePrefix("pl:")
                    playableItems(state.tracks.filter { it.playlistId == pid })
                }
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(children), params))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val byId = app.trackStore.state.value.tracks.associateBy { it.id }
            val resolved = mediaItems.mapNotNull { item ->
                val track = byId[item.mediaId]
                if (track != null) toPlayableMediaItem(track) else item.takeIf { it.localConfiguration != null }
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val state = app.trackStore.state.value
            val playable = playableItems(state.tracks)
            if (playable.isEmpty()) {
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L))
            }
            val startIdx = playable.indexOfFirst { it.mediaId == state.playback.currentTrackId }.coerceAtLeast(0)
            val startPos = if (startIdx > 0 || playable[0].mediaId == state.playback.currentTrackId) {
                state.playback.positionMs
            } else {
                0L
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(playable, startIdx, startPos)
            )
        }

        private fun browsableFolder(id: String, title: String): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                        .build()
                )
                .build()

        private fun playableItems(tracks: List<TrackItem>): List<MediaItem> =
            tracks.mapNotNull { toPlayableMediaItem(it) }
    }

    data class EqUiState(
        val enabled: Boolean = false,
        val presetIndex: Int = 0,
        val bassStrength: Int = 0,
        val bandLevelsMb: List<Int> = listOf(0, 0, 0, 0, 0),
        val bandCentersHz: List<Int> = listOf(60, 230, 910, 3600, 14000),
        val minLevelMb: Int = -1500,
        val maxLevelMb: Int = 1500,
        val audioSessionId: Int = 0
    )

    companion object {
        private const val ROOT_ID = "savewave_root"
        private const val ALL_OFFLINE_ID = "savewave_all_offline"
        const val ACTION_SLEEP_TIMER = "com.savewave.app.ACTION_SLEEP_TIMER"
        const val EXTRA_SLEEP_MINUTES = "minutes"
        const val ACTION_SET_EQ = "com.savewave.app.ACTION_SET_EQ"
        const val EXTRA_EQ_ENABLED = "eq_enabled"
        const val EXTRA_EQ_PRESET = "eq_preset"
        const val EXTRA_EQ_BASS = "eq_bass"
        const val EXTRA_EQ_BANDS = "eq_bands"

        private val _sleepDeadlineElapsedMs = MutableStateFlow(0L)
        val sleepDeadlineElapsedMs: StateFlow<Long> = _sleepDeadlineElapsedMs.asStateFlow()

        private val _eqState = MutableStateFlow(EqUiState())
        val eqState: StateFlow<EqUiState> = _eqState.asStateFlow()

        fun toPlayableMediaItem(track: TrackItem): MediaItem? {
            val path = track.localPath ?: return null
            val file = File(path)
            if (!file.isFile || file.length() <= 0L) return null
            val extras = Bundle().apply {
                putString("playlistId", track.playlistId)
                track.coverUrl?.let { putString("coverUrl", it) }
            }
            return MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(Uri.fromFile(file))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist)
                        .setArtworkUri(track.coverUrl?.let { Uri.parse(it) })
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .setExtras(extras)
                        .build()
                )
                .build()
        }
    }
}
