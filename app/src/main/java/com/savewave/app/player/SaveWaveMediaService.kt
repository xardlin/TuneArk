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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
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
    @OptIn(UnstableApi::class)
    private val replayGainProcessor = ReplayGainAudioProcessor()
    private var sleepFadeMult: Float = 1.0f
    private var crossfadeMult: Float = 1.0f
    private var suppressZeroResetOnce: Boolean = false
    private var btReceiverRegistered: Boolean = false
    private var audioDeviceCallback: AudioDeviceCallback? = null
    @Volatile
    private var activeOutputKey: String? = null
    private var activeOutputLabel: String = "Динамик / по умолчанию"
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

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(replayGainProcessor))
                .build()
        }
        val extractorsFactory = DefaultExtractorsFactory()
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, extractorsFactory))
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
        refreshActiveAudioOutput(applyProfile = true)
        registerAudioRouteCallback()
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
                    val needsLoop = _sleepDeadlineElapsedMs.value > 0L ||
                        _abLoopRange.value != null ||
                        app.trackStore.state.value.crossfadeSec > 0
                    if (needsLoop) {
                        mainHandler.post(volumeLoopRunnable)
                    }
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
        audioDeviceCallback?.let { cb ->
            runCatching { (getSystemService(AUDIO_SERVICE) as? AudioManager)?.unregisterAudioDeviceCallback(cb) }
            audioDeviceCallback = null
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
        equalizer = null
        bassBoost = null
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
        equalizer = null
        bassBoost = null
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return

        val eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        val bb = runCatching { BassBoost(0, sessionId) }.getOrNull()
        equalizer = eq
        bassBoost = bb
        applyEffectiveVolume()

        if (eq != null) {
            val bands = eq.numberOfBands.toInt().coerceIn(0, 10)
            val range = eq.bandLevelRange
            val minMb = range.getOrNull(0)?.toInt() ?: -1500
            val maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val centers = (0 until bands).map { b -> (eq.getCenterFreq(b.toShort()) / 1000).coerceAtLeast(20) }
            val app = applicationContext as? SaveWaveApp
            val stored = app?.trackStore?.getEqProfile(activeOutputKey)
            val baseCfg = _eqState.value
            val levels = if (stored != null) {
                resampleBands(stored.bandLevelsMb, bands, minMb, maxMb)
            } else if (baseCfg.bandLevelsMb.size == bands) {
                baseCfg.bandLevelsMb
            } else {
                List(bands) { 0 }
            }
            _eqState.value = baseCfg.copy(
                enabled = stored?.enabled ?: baseCfg.enabled,
                presetIndex = stored?.presetIndex ?: baseCfg.presetIndex,
                bassStrength = (stored?.bassStrength ?: baseCfg.bassStrength).coerceIn(0, 1000),
                bandLevelsMb = levels,
                bandCentersHz = if (centers.isNotEmpty()) centers else baseCfg.bandCentersHz,
                minLevelMb = minMb,
                maxLevelMb = maxMb,
                audioSessionId = sessionId,
                activeDeviceKey = activeOutputKey,
                activeDeviceLabel = activeOutputLabel
            )
            applyCurrentEqToHardware()
        } else {
            val app = applicationContext as? SaveWaveApp
            val stored = app?.trackStore?.getEqProfile(activeOutputKey)
            val baseCfg = _eqState.value
            _eqState.value = baseCfg.copy(
                enabled = stored?.enabled ?: baseCfg.enabled,
                presetIndex = stored?.presetIndex ?: baseCfg.presetIndex,
                bassStrength = (stored?.bassStrength ?: baseCfg.bassStrength).coerceIn(0, 1000),
                bandLevelsMb = stored?.bandLevelsMb ?: baseCfg.bandLevelsMb,
                audioSessionId = sessionId,
                activeDeviceKey = activeOutputKey,
                activeDeviceLabel = activeOutputLabel
            )
        }
    }

    private fun registerAudioRouteCallback() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshActiveAudioOutput(applyProfile = true)
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshActiveAudioOutput(applyProfile = true)
            }
        }
        audioDeviceCallback = cb
        am.registerAudioDeviceCallback(cb, mainHandler)
    }

    private fun refreshActiveAudioOutput(applyProfile: Boolean) {
        if (playerReleased) return
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        val (newKey, newLabel) = resolveActiveAudioOutput(am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
        val changed = newKey != activeOutputKey || newLabel != activeOutputLabel
        activeOutputKey = newKey
        activeOutputLabel = newLabel
        if (changed && applyProfile) {
            val app = applicationContext as? SaveWaveApp ?: return
            val cur = _eqState.value
            val profile = app.trackStore.getEqProfile(newKey)
            val targetBands = cur.bandLevelsMb.size.coerceAtLeast(1)
            val resampled = resampleBands(profile.bandLevelsMb, targetBands, cur.minLevelMb, cur.maxLevelMb)
            _eqState.value = cur.copy(
                enabled = profile.enabled,
                presetIndex = profile.presetIndex,
                bassStrength = profile.bassStrength.coerceIn(0, 1000),
                bandLevelsMb = resampled,
                activeDeviceKey = newKey,
                activeDeviceLabel = newLabel
            )
            applyCurrentEqToHardware()
        } else if (changed) {
            _eqState.value = _eqState.value.copy(activeDeviceKey = newKey, activeDeviceLabel = newLabel)
        }
    }

    private fun applyEqConfig(
        enabled: Boolean,
        presetIndex: Int,
        bassStrength: Int,
        bandLevelsMb: List<Int>,
        targetDeviceKey: String?
    ) {
        val cur = _eqState.value
        val clampedBass = bassStrength.coerceIn(0, 1000)
        val clampedBands = bandLevelsMb.map { it.coerceIn(cur.minLevelMb, cur.maxLevelMb) }
        val app = applicationContext as? SaveWaveApp
        app?.trackStore?.saveEqProfile(
            deviceKey = targetDeviceKey,
            config = com.savewave.app.model.EqProfileConfig(
                enabled = enabled,
                presetIndex = presetIndex,
                bassStrength = clampedBass,
                bandLevelsMb = clampedBands,
                bandCentersHz = cur.bandCentersHz
            ),
            activeDeviceKey = activeOutputKey
        )
        if (targetDeviceKey == activeOutputKey) {
            _eqState.value = cur.copy(
                enabled = enabled,
                presetIndex = presetIndex,
                bassStrength = clampedBass,
                bandLevelsMb = clampedBands
            )
            applyCurrentEqToHardware()
        }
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

    @OptIn(UnstableApi::class)
    private fun updateReplayGainForTrack(app: SaveWaveApp, trackId: String?) {
        val st = app.trackStore.state.value
        val track = if (!trackId.isNullOrBlank()) st.tracks.firstOrNull { it.id == trackId } else null
        replayGainProcessor.setTrackGain(
            enabled = st.replayGainEnabled && track != null,
            trackGainDb = track?.replayGainDb,
            trackPeak = track?.replayGainPeak
        )
        applyEffectiveVolume()
    }

    private fun applyEffectiveVolume() {
        if (!::player.isInitialized) return
        val combined = (sleepFadeMult * crossfadeMult).coerceIn(0.0f, 1.0f)
        player.volume = combined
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
                    val targetDeviceKey = if (args.containsKey(EXTRA_EQ_DEVICE_KEY)) {
                        args.getString(EXTRA_EQ_DEVICE_KEY)?.takeIf { it.isNotBlank() }
                    } else {
                        activeOutputKey
                    }
                    applyEqConfig(enabled, preset, bass, bands, targetDeviceKey)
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
                    if (player.isPlaying && (app.trackStore.state.value.crossfadeSec > 0 ||
                            _sleepDeadlineElapsedMs.value > 0L || _abLoopRange.value != null)
                    ) {
                        mainHandler.removeCallbacks(volumeLoopRunnable)
                        mainHandler.post(volumeLoopRunnable)
                    }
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

        @OptIn(UnstableApi::class)
        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val state = app.trackStore.state.value
            val item: MediaItem? = when {
                mediaId == ROOT_ID -> browsableFolder(ROOT_ID, "TuneArk Оффлайн", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                mediaId == ALL_OFFLINE_ID -> browsableFolder(ALL_OFFLINE_ID, "Вся оффлайн-музыка")
                mediaId == LIKED_AUTO_ID -> browsableFolder(LIKED_AUTO_ID, "Любимое")
                mediaId == DAILY_MIX_AUTO_ID -> browsableFolder(DAILY_MIX_AUTO_ID, "Микс дня")
                mediaId == SMART_ROOT_ID -> browsableFolder(SMART_ROOT_ID, "Умные подборки")
                mediaId.startsWith("smart:") -> {
                    val kind = com.savewave.app.model.SmartPlaylistKind.entries.firstOrNull {
                        it.name == mediaId.removePrefix("smart:")
                    }
                    kind?.let { browsableFolder(mediaId, it.label) }
                }
                mediaId.startsWith("pl:") -> {
                    val pid = mediaId.removePrefix("pl:")
                    state.playlists.firstOrNull { it.id == pid }?.let { browsableFolder(mediaId, it.name) }
                }
                else -> state.tracks.firstOrNull { it.id == mediaId }?.let { toPlayableMediaItem(it) }
            }
            return if (item != null) {
                Futures.immediateFuture(LibraryResult.ofItem(item, null))
            } else {
                Futures.immediateFuture(LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
            }
        }

        @OptIn(UnstableApi::class)
        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val state = app.trackStore.state.value
            val children: List<MediaItem> = when {
                parentId == ROOT_ID -> {
                    val items = mutableListOf(
                        browsableFolder(ALL_OFFLINE_ID, "Вся оффлайн-музыка"),
                        browsableFolder(LIKED_AUTO_ID, "Любимое"),
                        browsableFolder(DAILY_MIX_AUTO_ID, "Микс дня"),
                        browsableFolder(SMART_ROOT_ID, "Умные подборки")
                    )
                    state.playlists.forEach { pl ->
                        items += browsableFolder("pl:${pl.id}", pl.name)
                    }
                    items
                }
                parentId == ALL_OFFLINE_ID -> playableItems(state.tracks)
                parentId == LIKED_AUTO_ID -> playableItems(
                    state.tracks.filter { t ->
                        t.isPlayableOffline && (
                            t.playlistId == state.likedPlaylistId ||
                                com.savewave.app.mix.DailyMixEngine.trackKey(t.artist, t.title) in state.likedTrackKeys
                            )
                    }
                )
                parentId == DAILY_MIX_AUTO_ID -> {
                    val offlineByKey = state.tracks
                        .filter { it.isPlayableOffline }
                        .associateBy { com.savewave.app.mix.DailyMixEngine.trackKey(it.artist, it.title) }
                    val resolved = state.dailyMix.items.mapNotNull { item ->
                        offlineByKey[com.savewave.app.mix.DailyMixEngine.trackKey(item.artist, item.title)]
                    }.distinctBy { it.id }
                    playableItems(resolved)
                }
                parentId == SMART_ROOT_ID -> com.savewave.app.model.SmartPlaylistKind.entries.map { kind ->
                    browsableFolder("smart:${kind.name}", kind.label)
                }
                parentId.startsWith("smart:") -> {
                    val kind = com.savewave.app.model.SmartPlaylistKind.entries.firstOrNull {
                        it.name == parentId.removePrefix("smart:")
                    } ?: return Futures.immediateFuture(LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
                    playableItems(com.savewave.app.mix.LibraryInsightsEngine.filterSmartPlaylist(state.tracks, kind))
                }
                parentId.startsWith("pl:") -> {
                    val pid = parentId.removePrefix("pl:")
                    if (state.playlists.none { it.id == pid }) {
                        return Futures.immediateFuture(LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
                    }
                    playableItems(state.tracks.filter { it.playlistId == pid })
                }
                else -> return Futures.immediateFuture(LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(slicePage(children, page, pageSize)), params))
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
            val slice = slicePage(matches, page, pageSize)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(playableItems(slice)), params))
        }

        private fun <T> slicePage(items: List<T>, page: Int, pageSize: Int): List<T> {
            val safePage = page.coerceAtLeast(0)
            val safeSize = pageSize.coerceAtLeast(1)
            val from = (safePage.toLong() * safeSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
            return items.drop(from).take(safeSize)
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

        private fun browsableFolder(
            id: String,
            title: String,
            mediaType: Int = MediaMetadata.MEDIA_TYPE_PLAYLIST
        ): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(mediaType)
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
        val audioSessionId: Int = 0,
        val activeDeviceKey: String? = null,
        val activeDeviceLabel: String = "Динамик / по умолчанию"
    )

    companion object {
        private const val ROOT_ID = "savewave_root"
        private const val ALL_OFFLINE_ID = "savewave_all_offline"
        private const val LIKED_AUTO_ID = "savewave_liked"
        private const val DAILY_MIX_AUTO_ID = "savewave_daily_mix"
        private const val SMART_ROOT_ID = "savewave_smart_root"
        const val ACTION_SLEEP_TIMER = "com.savewave.app.ACTION_SLEEP_TIMER"
        const val EXTRA_SLEEP_MINUTES = "minutes"
        const val ACTION_SET_EQ = "com.savewave.app.ACTION_SET_EQ"
        const val EXTRA_EQ_ENABLED = "eq_enabled"
        const val EXTRA_EQ_PRESET = "eq_preset"
        const val EXTRA_EQ_BASS = "eq_bass"
        const val EXTRA_EQ_BANDS = "eq_bands"
        const val EXTRA_EQ_DEVICE_KEY = "eq_device_key"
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

        internal fun resampleBands(stored: List<Int>, targetBands: Int, minMb: Int, maxMb: Int): List<Int> {
            if (targetBands <= 0) return emptyList()
            if (stored.isEmpty()) return List(targetBands) { 0 }
            if (stored.size == targetBands) return stored.map { it.coerceIn(minMb, maxMb) }
            if (stored.size == 1) return List(targetBands) { stored[0].coerceIn(minMb, maxMb) }
            return List(targetBands) { i ->
                val fPos = if (targetBands == 1) 0f else i.toFloat() * (stored.size - 1).toFloat() / (targetBands - 1).toFloat()
                val lo = fPos.toInt().coerceIn(0, stored.lastIndex)
                val hi = (lo + 1).coerceIn(0, stored.lastIndex)
                val frac = fPos - lo
                val interp = stored[lo] + (stored[hi] - stored[lo]) * frac
                interp.toInt().coerceIn(minMb, maxMb)
            }
        }

        private fun resolveActiveAudioOutput(devices: Array<AudioDeviceInfo>): Pair<String?, String> {
            val btTypes = setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID
            )
            val wiredTypes = setOf(
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_DEVICE
            )
            val preferred = devices.firstOrNull { it.type in btTypes }
                ?: devices.firstOrNull { it.type in wiredTypes }
                ?: return null to "Динамик / по умолчанию"
            val name = preferred.productName?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "unnamed"
            val key = "${preferred.type}:${name.lowercase().take(48)}"
            val label = if (preferred.type in btTypes) "Bluetooth: $name" else "Провод / USB: $name"
            return key to label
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

        fun toDirectStreamMediaItem(track: TrackItem, streamUrl: String): MediaItem? {
            if (!com.savewave.app.healer.AudioHealer.isSafePublicHttpsUrl(streamUrl, vkHostsOnly = false)) return null
            val extras = Bundle().apply {
                putString("playlistId", track.playlistId)
                putString("queueUid", java.util.UUID.randomUUID().toString())
                putBoolean("isDirectStream", true)
                track.coverUrl?.let { putString("coverUrl", it) }
            }
            return MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(Uri.parse(streamUrl))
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

        fun toPlayableMediaItem(track: TrackItem): MediaItem? {
            val path = track.localPath
            val mediaUri = if (!path.isNullOrBlank()) {
                if (path.startsWith("content://")) {
                    Uri.parse(path)
                } else {
                    val file = File(path)
                    if (!file.isFile || file.length() <= 0L) return null
                    Uri.fromFile(file)
                }
            } else if (track.isStreamableSubsonic) {
                val streamUrl = track.directStreamUrl ?: return null
                if (!com.savewave.app.subsonic.OpenSubsonicClient.isAllowedServerUrl(streamUrl)) return null
                Uri.parse(streamUrl)
            } else {
                return null
            }
            val extras = Bundle().apply {
                putString("playlistId", track.playlistId)
                putString("queueUid", java.util.UUID.randomUUID().toString())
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
