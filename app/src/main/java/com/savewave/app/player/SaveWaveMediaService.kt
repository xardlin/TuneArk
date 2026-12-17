package com.savewave.app.player

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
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
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var sleepFadeMult: Float = 1.0f
    private var crossfadeMult: Float = 1.0f
    private var replayGainMult: Float = 1.0f
    private var replayGainBoostMb: Int = 0
    private var suppressZeroResetOnce: Boolean = false
    private var btReceiverRegistered: Boolean = false
    @Volatile
    private var playerReleased: Boolean = false

    private val sleepRunnable = Runnable {
        if (::player.isInitialized && player.isPlaying) {
            player.pause()
        }
        sleepFadeMult = 1.0f
        crossfadeMult = 1.0f
        applyEffectiveVolume()
        _sleepDeadlineElapsedMs.value = 0L
    }

    private val volumeLoopRunnable = object : Runnable {
        override fun run() {
            if (playerReleased || !::player.isInitialized) return
            val app = applicationContext as? SaveWaveApp ?: return
            val deadline = _sleepDeadlineElapsedMs.value
            val now = SystemClock.elapsedRealtime()
            val activeDeadline = if (deadline > 0L) {
                val remMs = deadline - now
                if (remMs <= 0L) {
                    _sleepDeadlineElapsedMs.value = 0L
                    sleepFadeMult = 1.0f
                    0L
                } else {
                    sleepFadeMult = if (remMs in 1L..15_000L) (remMs / 15_000f).coerceIn(0.02f, 1.0f) else 1.0f
                    deadline
                }
            } else {
                sleepFadeMult = 1.0f
                0L
            }
            val ab = _abLoopRange.value
            val isClip = player.currentMediaItem?.mediaMetadata?.extras?.getBoolean("isVirtualClip", false) == true
            val cfSec = if (isClip) 0 else app.trackStore.state.value.crossfadeSec
            if (ab != null && player.isPlaying) {
                crossfadeMult = 1.0f
                val pos = player.currentPosition
                if (pos >= ab.second) {
                    player.seekTo(ab.first)
                }
            } else if (cfSec > 0 && player.isPlaying) {
                val dur = player.duration
                val pos = player.currentPosition
                val windowMs = cfSec * 1000L
                crossfadeMult = when {
                    dur > windowMs * 2 && pos >= 0L && pos < 1200L ->
                        (0.25f + 0.75f * (pos / 1200f)).coerceIn(0.25f, 1.0f)
                    dur > windowMs * 2 && (dur - pos) in 1L..windowMs ->
                        (0.20f + 0.80f * ((dur - pos).toFloat() / windowMs.toFloat())).coerceIn(0.20f, 1.0f)
                    else -> 1.0f
                }
            } else {
                crossfadeMult = 1.0f
            }
            applyEffectiveVolume()
            if (ab != null && player.isPlaying) {
                mainHandler.postDelayed(this, 120L)
            } else if (activeDeadline > 0L || (cfSec > 0 && player.isPlaying)) {
                mainHandler.postDelayed(this, 200L)
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (playerReleased) return
            val app = applicationContext as? SaveWaveApp ?: return
            if (!app.trackStore.state.value.autoResumeBluetooth) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) return
            val shouldStart = when (intent.action) {
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ->
                    intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED
                BluetoothDevice.ACTION_ACL_CONNECTED -> true
                else -> false
            }
            if (shouldStart && !playerReleased && ::player.isInitialized && !player.isPlaying && !player.playWhenReady && player.mediaItemCount > 0) {
                mainHandler.postDelayed({
                    if (!playerReleased && ::player.isInitialized && !player.isPlaying && !player.playWhenReady && player.mediaItemCount > 0) {
                        player.prepare()
                        player.play()
                    }
                }, 400L)
            }
        }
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
        player.playbackParameters = PlaybackParameters(
            snap.playbackSpeed.coerceIn(0.5f, 2.0f),
            snap.playbackPitch.coerceIn(0.5f, 2.0f)
        )
        player.skipSilenceEnabled = store.state.value.skipSilence
        attachAudioEffects(player.audioSessionId)
        val btFilter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(this, btReceiver, btFilter, ContextCompat.RECEIVER_EXPORTED)
            btReceiverRegistered = true
        }

        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachAudioEffects(audioSessionId)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val tid = mediaItem?.mediaId
                _abLoopRange.value = null
                updateReplayGainForTrack(app, tid)
                if (_stopAfterCurrent.value && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    _stopAfterCurrent.value = false
                    mainHandler.post { if (::player.isInitialized) player.pause() }
                }
                if (suppressZeroResetOnce) {
                    suppressZeroResetOnce = false
                } else {
                    store.updatePlayback { it.copy(currentTrackId = tid, positionMs = 0L) }
                }
                pushWidgetUpdate(app)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    consecutiveErrors = 0
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    consecutiveErrors = 0
                    sleepFadeMult = 1.0f
                    applyEffectiveVolume()
                    mainHandler.removeCallbacks(volumeLoopRunnable)
                    mainHandler.post(volumeLoopRunnable)
                } else {
                    mainHandler.removeCallbacks(volumeLoopRunnable)
                    crossfadeMult = 1.0f
                    applyEffectiveVolume()
                    val curId = player.currentMediaItem?.mediaId
                    val curPos = player.currentPosition.coerceAtLeast(0L)
                    val curDur = player.duration.coerceAtLeast(0L)
                    if (curId != null && curDur >= 600_000L) {
                        store.updateTrackResumePosition(curId, curPos, curDur)
                    }
                    store.updatePlayback {
                        it.copy(
                            currentTrackId = curId,
                            positionMs = curPos
                        )
                    }
                }
                pushWidgetUpdate(app)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (playerReleased || !::player.isInitialized) return
                val curId = player.currentMediaItem?.mediaId ?: return
                val curDur = player.duration.coerceAtLeast(0L)
                if (curDur >= 600_000L) {
                    store.updateTrackResumePosition(curId, player.currentPosition.coerceAtLeast(0L), curDur)
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                store.updatePlayback {
                    it.copy(
                        playbackSpeed = playbackParameters.speed,
                        playbackPitch = playbackParameters.pitch
                    )
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                store.updatePlayback { it.copy(shuffleEnabled = shuffleModeEnabled) }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                store.updatePlayback { it.copy(repeatAll = repeatMode != Player.REPEAT_MODE_OFF) }
            }

            override fun onPlayerError(error: PlaybackException) {
                consecutiveErrors++
                if (shouldSkipAfterPlaybackError(consecutiveErrors, player.mediaItemCount, player.hasNextMediaItem())) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                } else {
                    consecutiveErrors = 0
                    player.stop()
                }
            }
        })

        librarySession = MediaLibrarySession.Builder(this, player, LibraryCallback(app))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = librarySession

    override fun onDestroy() {
        playerReleased = true
        mainHandler.removeCallbacksAndMessages(null)
        _sleepDeadlineElapsedMs.value = 0L
        _stopAfterCurrent.value = false
        if (btReceiverRegistered) {
            runCatching { unregisterReceiver(btReceiver) }
            btReceiverRegistered = false
        }
        widgetCoverJob?.cancel()
        serviceScope.cancel()
        val app = applicationContext as? SaveWaveApp
        if (::player.isInitialized && app != null) {
            val curId = player.currentMediaItem?.mediaId
            val curPos = player.currentPosition.coerceAtLeast(0L)
            val curDur = player.duration.coerceAtLeast(0L)
            if (curId != null && curDur >= 600_000L) {
                app.trackStore.updateTrackResumePosition(curId, curPos, curDur)
            }
            app.trackStore.updatePlayback {
                it.copy(
                    currentTrackId = curId,
                    positionMs = curPos
                )
            }
        }
        librarySession?.release()
        librarySession = null
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
        if (::player.isInitialized) {
            player.volume = 1.0f
            player.release()
        }
        super.onDestroy()
    }

    @OptIn(UnstableApi::class)
    private fun attachAudioEffects(sessionId: Int) {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return

        val eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        val bb = runCatching { BassBoost(0, sessionId) }.getOrNull()
        val le = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        equalizer = eq
        bassBoost = bb
        loudnessEnhancer = le
        applyEffectiveVolume()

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

    private fun updateReplayGainForTrack(app: SaveWaveApp, trackId: String?) {
        val st = app.trackStore.state.value
        if (!st.replayGainEnabled || trackId.isNullOrBlank()) {
            replayGainMult = 1.0f
            replayGainBoostMb = 0
            applyEffectiveVolume()
            return
        }
        val rgDb = st.tracks.firstOrNull { it.id == trackId }?.replayGainDb
        if (rgDb == null) {
            replayGainMult = 0.85f
            replayGainBoostMb = 0
        } else {
            val adjDb = (rgDb - 3.0f).coerceIn(-12.0f, 5.0f)
            if (adjDb >= 0f) {
                replayGainMult = 1.0f
                replayGainBoostMb = (adjDb * 100f).toInt().coerceIn(0, 500)
            } else {
                replayGainBoostMb = 0
                replayGainMult = Math.pow(10.0, adjDb / 20.0).toFloat().coerceIn(0.20f, 1.0f)
            }
        }
        applyEffectiveVolume()
    }

    private fun applyEffectiveVolume() {
        if (!::player.isInitialized) return
        val combined = (sleepFadeMult * crossfadeMult * replayGainMult).coerceIn(0.0f, 1.0f)
        player.volume = combined
        runCatching {
            loudnessEnhancer?.let { le ->
                le.enabled = replayGainBoostMb > 0
                if (replayGainBoostMb > 0) le.setTargetGain(replayGainBoostMb)
            }
        }
    }

    private fun applySleepTimer(minutes: Int) {
        mainHandler.removeCallbacks(sleepRunnable)
        sleepFadeMult = 1.0f
        if (minutes <= 0) {
            _sleepDeadlineElapsedMs.value = 0L
            applyEffectiveVolume()
            return
        }
        val delayMs = minutes * 60_000L
        _sleepDeadlineElapsedMs.value = SystemClock.elapsedRealtime() + delayMs
        mainHandler.postDelayed(sleepRunnable, delayMs)
        mainHandler.removeCallbacks(volumeLoopRunnable)
        mainHandler.post(volumeLoopRunnable)
    }

    private fun pushWidgetUpdate(app: SaveWaveApp) {
        if (playerReleased || !::player.isInitialized) return
        val item = player.currentMediaItem
        val tid = item?.mediaId
        val title = item?.mediaMetadata?.title?.toString().orEmpty().ifBlank { "TuneArk" }
        val artist = item?.mediaMetadata?.artist?.toString().orEmpty().ifBlank { "Оффлайн плеер" }
        val playing = player.isPlaying
        val st = app.trackStore.state.value
        val track = tid?.let { id -> st.tracks.firstOrNull { it.id == id } }
        val badge = track?.healedSource?.takeIf { it.isNotBlank() }
            ?: track?.localExt?.uppercase()?.takeIf { it.isNotBlank() }
            ?: "TuneArk"
        val isLiked = if (track != null) {
            val k = com.savewave.app.mix.DailyMixEngine.trackKey(track.artist, track.title)
            k.isNotBlank() && k in st.likedTrackKeys
        } else false
        val existingBmp = if (tid != null && tid == lastWidgetTrackId) lastWidgetBitmap else null
        SaveWaveWidgetProvider.updateWidgetsFromService(this, title, artist, playing, existingBmp, badge, isLiked)
        if (tid != null && tid != lastWidgetTrackId) {
            lastWidgetTrackId = tid
            lastWidgetBitmap = null
            widgetCoverJob?.cancel()
            val coverUrl = item.mediaMetadata.extras?.getString("coverUrl")
            widgetCoverJob = serviceScope.launch {
                val bmp = app.artworkLyricsRepo.loadTrackArtwork(
                    localPath = track?.localPath,
                    coverUrl = coverUrl ?: track?.coverUrl,
                    artist = artist,
                    title = title,
                    maxPx = 192,
                    allowFallbackLookup = true
                )
                if (tid == lastWidgetTrackId && bmp != null && !playerReleased) {
                    lastWidgetBitmap = bmp
                    val latestSt = app.trackStore.state.value
                    val likedNow = if (track != null) {
                        val k = com.savewave.app.mix.DailyMixEngine.trackKey(track.artist, track.title)
                        k.isNotBlank() && k in latestSt.likedTrackKeys
                    } else false
                    SaveWaveWidgetProvider.updateWidgetsFromService(
                        this@SaveWaveMediaService,
                        title,
                        artist,
                        !playerReleased && ::player.isInitialized && player.isPlaying,
                        bmp,
                        badge,
                        likedNow
                    )
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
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
                .add(SessionCommand(ACTION_TOGGLE_STOP_AFTER_CURRENT, Bundle.EMPTY))
                .add(SessionCommand(ACTION_APPLY_DSP, Bundle.EMPTY))
                .add(SessionCommand(ACTION_RESTORE_LAST_POSITION, Bundle.EMPTY))
                .add(SessionCommand(ACTION_SET_PLAYBACK_PARAMS, Bundle.EMPTY))
                .add(SessionCommand(ACTION_SET_AB_LOOP, Bundle.EMPTY))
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
                ACTION_TOGGLE_STOP_AFTER_CURRENT -> {
                    val explicit = if (args.containsKey(EXTRA_STOP_AFTER_CURRENT)) args.getBoolean(EXTRA_STOP_AFTER_CURRENT) else !_stopAfterCurrent.value
                    _stopAfterCurrent.value = explicit
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_APPLY_DSP -> {
                    player.skipSilenceEnabled = app.trackStore.state.value.skipSilence
                    updateReplayGainForTrack(app, player.currentMediaItem?.mediaId)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_RESTORE_LAST_POSITION -> {
                    val posMs = args.getLong(EXTRA_POSITION_MS, 0L).coerceAtLeast(0L)
                    suppressZeroResetOnce = true
                    if (posMs > 0L) player.seekTo(posMs)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_SET_PLAYBACK_PARAMS -> {
                    val spd = args.getFloat(EXTRA_SPEED, player.playbackParameters.speed).coerceIn(0.5f, 2.0f)
                    val pit = args.getFloat(EXTRA_PITCH, player.playbackParameters.pitch).coerceIn(0.5f, 2.0f)
                    player.playbackParameters = PlaybackParameters(spd, pit)
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_SET_AB_LOOP -> {
                    val startMs = args.getLong(EXTRA_AB_START_MS, -1L)
                    val endMs = args.getLong(EXTRA_AB_END_MS, -1L)
                    if (startMs >= 0L && endMs > startMs + 250L) {
                        _abLoopRange.value = startMs to endMs
                        if (player.isPlaying) {
                            mainHandler.removeCallbacks(volumeLoopRunnable)
                            mainHandler.post(volumeLoopRunnable)
                        }
                    } else {
                        _abLoopRange.value = null
                    }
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

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val matches = findMatchingOfflineTracks(query)
            session.notifySearchResultChanged(browser, query, matches.size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val matches = findMatchingOfflineTracks(query)
            val from = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(matches.size)
            val slice = matches.drop(from).take(pageSize.coerceAtLeast(1))
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(playableItems(slice)), params))
        }

        private fun findMatchingOfflineTracks(rawQuery: String): List<TrackItem> {
            val offline = app.trackStore.state.value.tracks.filter { it.isPlayableOffline }
            return offline.filter { matchesTrackQuery(it, rawQuery) }.take(50)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val byId = app.trackStore.state.value.tracks.associateBy { it.id }
            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val track = byId[item.mediaId]
                if (track != null) {
                    toPlayableMediaItem(track)?.let { resolved += it }
                    continue
                }
                val voiceQuery = item.requestMetadata.searchQuery?.trim().orEmpty()
                if (voiceQuery.isNotBlank()) {
                    resolved += playableItems(findMatchingOfflineTracks(voiceQuery))
                    continue
                }
                if (item.localConfiguration != null) resolved += item
            }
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
        const val ACTION_TOGGLE_STOP_AFTER_CURRENT = "com.savewave.app.ACTION_STOP_AFTER_CURRENT"
        const val EXTRA_STOP_AFTER_CURRENT = "stop_after_current"
        const val ACTION_APPLY_DSP = "com.savewave.app.ACTION_APPLY_DSP"
        const val ACTION_RESTORE_LAST_POSITION = "com.savewave.app.ACTION_RESTORE_LAST_POSITION"
        const val EXTRA_POSITION_MS = "position_ms"
        const val ACTION_SET_PLAYBACK_PARAMS = "com.savewave.app.ACTION_SET_PLAYBACK_PARAMS"
        const val EXTRA_SPEED = "playback_speed"
        const val EXTRA_PITCH = "playback_pitch"
        const val ACTION_SET_AB_LOOP = "com.savewave.app.ACTION_SET_AB_LOOP"
        const val EXTRA_AB_START_MS = "ab_start_ms"
        const val EXTRA_AB_END_MS = "ab_end_ms"

        private val _sleepDeadlineElapsedMs = MutableStateFlow(0L)
        val sleepDeadlineElapsedMs: StateFlow<Long> = _sleepDeadlineElapsedMs.asStateFlow()

        private val _stopAfterCurrent = MutableStateFlow(false)
        val stopAfterCurrent: StateFlow<Boolean> = _stopAfterCurrent.asStateFlow()

        private val _abLoopRange = MutableStateFlow<Pair<Long, Long>?>(null)
        val abLoopRange: StateFlow<Pair<Long, Long>?> = _abLoopRange.asStateFlow()

        private val _eqState = MutableStateFlow(EqUiState())
        val eqState: StateFlow<EqUiState> = _eqState.asStateFlow()

        const val MAX_CONSECUTIVE_SKIP_ERRORS = 25

        fun matchesTrackQuery(track: TrackItem, rawQuery: String): Boolean {
            val q = rawQuery.trim().lowercase()
            if (q.isBlank()) return true
            val tokens = q.split(Regex("""\s+""")).filter { it.isNotBlank() }
            val hay = "${track.artist} ${track.title} ${track.albumName.orEmpty()} ${track.folderName.orEmpty()}".lowercase()
            return tokens.all { tok -> hay.contains(tok) }
        }

        fun shouldSkipAfterPlaybackError(
            consecutiveErrorsAfterIncrement: Int,
            mediaItemCount: Int,
            hasNext: Boolean
        ): Boolean {
            if (!hasNext) return false
            val maxSkips = minOf(mediaItemCount.coerceAtLeast(1), MAX_CONSECUTIVE_SKIP_ERRORS)
            return consecutiveErrorsAfterIncrement < maxSkips
        }

        fun toPlayableMediaItem(track: TrackItem): MediaItem? {
            val path = track.localPath ?: return null
            val mediaUri = if (path.startsWith("content://")) {
                Uri.parse(path)
            } else {
                val file = File(path)
                if (!file.isFile || file.length() <= 0L) return null
                Uri.fromFile(file)
            }
            val extras = Bundle().apply {
                putString("playlistId", track.playlistId)
                track.coverUrl?.let { putString("coverUrl", it) }
                if (track.isVirtualClip) putBoolean("isVirtualClip", true)
            }
            val builder = MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(mediaUri)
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
            val startMs = track.clipStartMs?.coerceAtLeast(0L)
            val endMs = track.clipEndMs
            if (startMs != null || endMs != null) {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs ?: 0L)
                if (endMs != null && endMs > (startMs ?: 0L)) {
                    clipBuilder.setEndPositionMs(endMs)
                }
                builder.setClippingConfiguration(clipBuilder.build())
            }
            return builder.build()
        }
    }
}
