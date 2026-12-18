package com.savewave.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.media.audiofx.AudioEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.savewave.app.cast.LanCastConnStatus
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.cast.LanCastState
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.player.SaveWaveMediaService
import com.savewave.app.station.DiscoveredStation
import com.savewave.app.station.StationCastUiState
import com.savewave.app.station.StationConnStatus
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private enum class PlayerViewMode(val label: String) {
    COVER("Обложка"),
    LYRICS("Текст"),
    QUEUE("Очередь")
}

@Composable
fun PlayerTab(viewModel: SaveWaveViewModel) {
    val player by viewModel.playerState.collectAsState()
    val coverBitmap by viewModel.coverBitmap.collectAsState()
    val lyricsState by viewModel.lyricsState.collectAsState()
    val eqState by viewModel.eqState.collectAsState()
    val stopAfterCurrent by viewModel.stopAfterCurrent.collectAsState()
    val stationCast by viewModel.stationCastState.collectAsState()
    val lanCast by viewModel.lanCastState.collectAsState()
    val db by viewModel.dbState.collectAsState()
    val lyricsOptions by viewModel.lyricsOptions.collectAsState()
    val isSearchingLyricsOptions by viewModel.isSearchingLyricsOptions.collectAsState()
    val isStationConnected = stationCast.status == StationConnStatus.CONNECTED
    val isLanCastConnected = lanCast.status == LanCastConnStatus.CONNECTED
    val isAnyCastConnected = isStationConnected || isLanCastConnected

    var viewMode by rememberSaveable { mutableStateOf(PlayerViewMode.COVER) }
    var dragPosMs by remember { mutableStateOf<Float?>(null) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showEqDialog by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showStationDialog by rememberSaveable { mutableStateOf(false) }
    var showYandexOAuth by rememberSaveable { mutableStateOf(false) }
    var showLyricsPicker by remember { mutableStateOf(false) }
    var showLyricsEditor by remember { mutableStateOf(false) }

    val castActiveTrack = stationCast.activeQueue.getOrNull(stationCast.activeIndex)
    val effectivePlayer = when {
        isStationConnected -> player.copy(
            isPlaying = stationCast.playerState.status == "playing",
            title = castActiveTrack?.title ?: stationCast.playerState.title.ifBlank { player.title },
            artist = castActiveTrack?.artist ?: stationCast.playerState.artist.ifBlank { player.artist },
            sourceLabel = "Станция: ${stationCast.connectedStation?.name ?: "Яндекс"}",
            positionMs = (stationCast.playerState.progressSec * 1000.0).toLong().coerceAtLeast(0L),
            durationMs = (stationCast.playerState.durationSec * 1000.0).toLong().coerceAtLeast((castActiveTrack?.durationSec ?: 0L) * 1000L)
        )
        isLanCastConnected -> player.copy(
            isPlaying = lanCast.isPlaying,
            title = lanCast.currentTitle.ifBlank { player.title },
            artist = lanCast.currentArtist.ifBlank { player.artist },
            sourceLabel = "${lanCast.connectedDevice?.protocol?.label ?: "LAN"}: ${lanCast.connectedDevice?.name ?: "Устройство"}",
            positionMs = lanCast.positionMs,
            durationMs = lanCast.durationMs.coerceAtLeast(player.durationMs)
        )
        else -> player
    }

    val durationFloat = effectivePlayer.durationMs.coerceAtLeast(1L).toFloat()
    val displayPosMs = (dragPosMs?.roundToLong() ?: effectivePlayer.positionMs).coerceIn(0L, effectivePlayer.durationMs.coerceAtLeast(0L))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(36.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val pal = LocalLiquidPalette.current
            val segShape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .clip(segShape)
                    .background(Brush.horizontalGradient(pal.pillFill))
                    .border(1.dp, Brush.linearGradient(pal.cardBorder), segShape)
                    .padding(2.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlayerViewMode.entries.forEach { mode ->
                    val selected = viewMode == mode
                    val modeIcon = when (mode) {
                        PlayerViewMode.COVER -> Icons.Default.Album
                        PlayerViewMode.LYRICS -> Icons.Default.Lyrics
                        PlayerViewMode.QUEUE -> Icons.AutoMirrored.Filled.QueueMusic
                    }
                    val badge = if (mode == PlayerViewMode.QUEUE && player.queue.isNotEmpty()) {
                        if (player.queue.size > 99) "99+" else player.queue.size.toString()
                    } else null
                    val itemShape = RoundedCornerShape(12.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .clip(itemShape)
                            .background(
                                if (selected) Brush.horizontalGradient(pal.pillSelectedFill)
                                else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
                            )
                            .clickable(role = Role.Tab) { viewMode = mode }
                            .padding(horizontal = if (badge != null) 9.dp else 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            modeIcon,
                            contentDescription = mode.label,
                            modifier = Modifier.size(17.dp),
                            tint = if (selected) pal.accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
                        )
                        if (badge != null) {
                            Text(
                                badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            PlayerGlassPill(
                text = null,
                contentDescription = "Режим авто",
                icon = Icons.Default.DirectionsCar,
                selected = false,
                onClick = { viewModel.setCarModeVisible(true) }
            )
            PlayerGlassPill(
                text = when {
                    isStationConnected -> "Станция"
                    isLanCastConnected -> lanCast.connectedDevice?.name?.take(10) ?: "Трансляция"
                    else -> "Колонка"
                },
                icon = if (isAnyCastConnected) Icons.Default.CastConnected else Icons.Default.Cast,
                selected = isAnyCastConnected,
                onClick = {
                    showStationDialog = true
                    if (!isStationConnected) viewModel.discoverStations()
                    if (!isLanCastConnected) viewModel.discoverLanCast()
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            val isLiked = remember(effectivePlayer.artist, effectivePlayer.title, db.likedTrackKeys) {
                val k = DailyMixEngine.trackKey(effectivePlayer.artist, effectivePlayer.title)
                k.isNotBlank() && k in db.likedTrackKeys
            }
            when (viewMode) {
                PlayerViewMode.COVER -> CoverArtworkPane(
                    player = effectivePlayer,
                    coverBitmap = coverBitmap,
                    isLiked = isLiked,
                    canPrev = player.currentIndex > 0 || effectivePlayer !== player,
                    canNext = (player.currentIndex >= 0 && player.currentIndex < player.queue.lastIndex) || effectivePlayer !== player,
                    onPrev = { viewModel.skipPrev() },
                    onNext = { viewModel.skipNext() },
                    onToggleLike = { viewModel.toggleLikeCurrentTrack() },
                    onStartSimilarWave = { viewModel.startSimilarWaveById(player.currentTrackId) }
                )
                PlayerViewMode.LYRICS -> LyricsPane(
                    lyricsState = lyricsState,
                    positionMs = displayPosMs,
                    onSeekTo = { viewModel.seekTo(it) },
                    onAdjustOffset = { delta -> viewModel.adjustLyricsOffset(player.currentTrackId, delta) },
                    onResetOffset = { viewModel.resetLyricsOffset(player.currentTrackId) },
                    onPickAlternative = {
                        showLyricsPicker = true
                        viewModel.searchLyricsAlternatives(player.currentTrackId)
                    },
                    onEditLyrics = { showLyricsEditor = true },
                    onRetry = { viewModel.refreshLyrics(player.currentTrackId) }
                )
                PlayerViewMode.QUEUE -> QueuePane(
                    player = player,
                    onSelectIndex = { viewModel.seekToQueueIndex(it) },
                    onMoveItem = { from, to -> viewModel.moveQueueItem(from, to) },
                    onRemoveItem = { idx -> viewModel.removeQueueItem(idx) }
                )
            }
        }

        GlassCard(cornerRadius = 22.dp, highlight = true, contentPadding = 10.dp) {
            Slider(
                value = displayPosMs.toFloat().coerceIn(0f, durationFloat),
                onValueChange = { dragPosMs = it },
                onValueChangeFinished = {
                    dragPosMs?.let { viewModel.seekTo(it.toLong()) }
                    dragPosMs = null
                },
                valueRange = 0f..durationFloat,
                enabled = effectivePlayer.durationMs > 0L
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatMmSs(displayPosMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatMmSs(effectivePlayer.durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { viewModel.toggleShuffle() }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = "Перемешать",
                        modifier = Modifier.size(20.dp),
                        tint = if (player.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { viewModel.skipPrev() }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Назад", modifier = Modifier.size(28.dp))
                }
                FilledIconButton(
                    onClick = { viewModel.togglePlayPause() },
                    modifier = Modifier
                        .size(56.dp)
                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                    shape = CircleShape
                ) {
                    Icon(
                        if (effectivePlayer.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Старт/Пауза",
                        modifier = Modifier.size(32.dp)
                    )
                }
                IconButton(onClick = { viewModel.skipNext() }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Вперёд", modifier = Modifier.size(28.dp))
                }
                IconButton(onClick = { viewModel.toggleRepeat() }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Default.Repeat,
                        contentDescription = "Повтор",
                        modifier = Modifier.size(20.dp),
                        tint = if (player.repeatAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().height(38.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val speedNonDefault = abs(player.playbackSpeed - 1.0f) >= 0.01f || abs(player.playbackPitch - 1.0f) >= 0.01f
                    val speedLabel = if (!speedNonDefault) "1.0x" else buildString {
                        append(String.format(Locale.US, "%.2f", player.playbackSpeed).trimEnd('0').trimEnd('.'))
                        append("x")
                        if (abs(player.playbackPitch - 1.0f) >= 0.01f) {
                            append("/p")
                            append(String.format(Locale.US, "%.2f", player.playbackPitch).trimEnd('0').trimEnd('.'))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showSpeedMenu = true }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            Icons.Default.Speed,
                            contentDescription = "Скорость и тональность",
                            modifier = Modifier.size(18.dp),
                            tint = if (speedNonDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            speedLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (speedNonDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val abActive = player.abLoopEndMs != null
                    val abPending = player.abLoopStartMs != null && !abActive
                    val abText = when {
                        abActive -> "A–B"
                        abPending -> "A…"
                        else -> "A–B"
                    }
                    Text(
                        text = abText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (abActive || abPending) FontWeight.Bold else FontWeight.Medium,
                        color = if (abActive || abPending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { viewModel.toggleAbLoopStep() }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
                IconButton(onClick = { showEqDialog = true }, modifier = Modifier.weight(1f).height(38.dp)) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "Эквалайзер",
                        modifier = Modifier.size(19.dp),
                        tint = if (eqState.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showSleepDialog = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Bedtime,
                            contentDescription = "Таймер сна",
                            modifier = Modifier.size(19.dp),
                            tint = if (player.sleepRemainingSec > 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (player.sleepRemainingSec > 0L) {
                            Text(
                                formatMmSs(player.sleepRemainingSec * 1000L),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                IconButton(onClick = { viewModel.toggleStopAfterCurrent() }, modifier = Modifier.weight(1f).height(38.dp)) {
                    Icon(
                        Icons.Default.StopCircle,
                        contentDescription = "Стоп после трека",
                        modifier = Modifier.size(19.dp),
                        tint = if (stopAfterCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showSpeedMenu) {
        SpeedPitchDialog(
            speed = player.playbackSpeed,
            pitch = player.playbackPitch,
            abStartMs = player.abLoopStartMs,
            abEndMs = player.abLoopEndMs,
            onApply = { spd, pit -> viewModel.setPlaybackParams(spd, pit) },
            onToggleAb = { viewModel.toggleAbLoopStep() },
            onClearAb = { viewModel.clearAbLoop() },
            onDismiss = { showSpeedMenu = false }
        )
    }

    if (showStationDialog) {
        StationCastDialog(
            castState = stationCast,
            lanCastState = lanCast,
            hasYandexToken = viewModel.getYmToken().isNotBlank(),
            hasLocalTrack = player.currentTrackId != null,
            onLoginYandex = { showYandexOAuth = true },
            onDiscover = { viewModel.discoverStations() },
            onConnect = { st -> viewModel.connectStation(st) },
            onResetPin = { st -> viewModel.resetStationPinAndConnect(st) },
            onHandoffToStation = { viewModel.handoffToStation() },
            onHandoffFromStation = { viewModel.handoffFromStation() },
            onVolumeChange = { v -> viewModel.setStationVolume(v) },
            onSwitchBluetooth = { viewModel.switchStationToBluetooth() },
            onDisconnect = { viewModel.disconnectStation() },
            onDiscoverLanCast = { viewModel.discoverLanCast() },
            onConnectLanCast = { dev -> viewModel.connectLanCast(dev) },
            onLanCastVolume = { v -> viewModel.setLanCastVolume(v) },
            onDisconnectLanCast = { viewModel.disconnectLanCast() },
            onDismiss = { showStationDialog = false }
        )
    }

    if (showYandexOAuth) {
        YandexOAuthDialog(
            onDismiss = { showYandexOAuth = false },
            onTokenCaptured = { token ->
                showYandexOAuth = false
                viewModel.saveYmOAuthToken(token)
            }
        )
    }

    if (showSleepDialog) {
        SleepTimerDialog(
            activeSeconds = player.sleepRemainingSec,
            onSelectMinutes = { mins ->
                showSleepDialog = false
                viewModel.setSleepTimer(mins)
            },
            onDismiss = { showSleepDialog = false }
        )
    }

    if (showEqDialog) {
        EqualizerDialog(
            eqState = eqState,
            onUpdate = { enabled, preset, bass, bands, deviceKey ->
                viewModel.updateEqualizer(enabled, preset, bass, bands, deviceKey)
            },
            onDismiss = { showEqDialog = false }
        )
    }

    if (showLyricsPicker) {
        LyricsPickerDialog(
            options = lyricsOptions,
            isLoading = isSearchingLyricsOptions,
            onSelect = { opt ->
                showLyricsPicker = false
                viewModel.applyLyricsAlternative(player.currentTrackId, opt)
            },
            onDismiss = { showLyricsPicker = false }
        )
    }

    if (showLyricsEditor) {
        LyricsEditorDialog(
            trackKeyId = player.currentTrackId,
            initialText = lyricsState.rawText ?: lyricsState.plainText.orEmpty(),
            currentPositionMs = displayPosMs,
            onSave = { raw ->
                showLyricsEditor = false
                viewModel.saveCustomLyrics(player.currentTrackId, raw)
            },
            onDismiss = { showLyricsEditor = false }
        )
    }
}

@Composable
private fun CoverArtworkPane(
    player: PlayerUiState,
    coverBitmap: Bitmap?,
    isLiked: Boolean = false,
    canPrev: Boolean = false,
    canNext: Boolean = false,
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
    onToggleLike: () -> Unit = {},
    onStartSimilarWave: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragOffsetPx = remember { Animatable(0f) }
    val swipeThresholdPx = remember(density) { with(density) { 72.dp.toPx() } }
    LaunchedEffect(player.currentTrackId) {
        dragOffsetPx.snapTo(0f)
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.62f)
                .widthIn(max = 220.dp)
                .aspectRatio(1f)
                .pointerInput(player.currentTrackId, canPrev, canNext) {
                    detectHorizontalDragGestures(
                        onDragCancel = {
                            scope.launch { dragOffsetPx.animateTo(0f, spring()) }
                        },
                        onDragEnd = {
                            val offset = dragOffsetPx.value
                            scope.launch {
                                when {
                                    offset <= -swipeThresholdPx && canNext -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onNext()
                                        dragOffsetPx.animateTo(0f, spring())
                                    }
                                    offset >= swipeThresholdPx && canPrev -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onPrev()
                                        dragOffsetPx.animateTo(0f, spring())
                                    }
                                    else -> dragOffsetPx.animateTo(0f, spring())
                                }
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                val nextVal = dragOffsetPx.value + dragAmount
                                val damped = when {
                                    nextVal < 0f && !canNext -> nextVal * 0.25f
                                    nextVal > 0f && !canPrev -> nextVal * 0.25f
                                    else -> nextVal
                                }
                                dragOffsetPx.snapTo(damped.coerceIn(-swipeThresholdPx * 2f, swipeThresholdPx * 2f))
                            }
                        }
                    )
                }
                .graphicsLayer {
                    val off = dragOffsetPx.value
                    translationX = off
                    rotationZ = (off / 48f).coerceIn(-6f, 6f)
                    alpha = (1f - (abs(off) / (swipeThresholdPx * 3.5f))).coerceIn(0.65f, 1f)
                }
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF2B2246), Color(0xFF1A2D42), Color(0xFF0E1322))
                    )
                )
                .border(
                    width = 1.5.dp,
                    brush = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.40f), Color(0xFF67E8F9).copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f))
                    ),
                    shape = RoundedCornerShape(24.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (coverBitmap != null && !coverBitmap.isRecycled) {
                Image(
                    bitmap = coverBitmap.asImageBitmap(),
                    contentDescription = player.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.45f),
                    modifier = Modifier.size(84.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = player.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = player.artist,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Row(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!player.sourceLabel.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = player.sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            if (player.currentTrackId != null) {
                CompactGlassChip(
                    label = if (isLiked) "В аудиотеке" else "В «Мне нравится»",
                    selected = isLiked,
                    leadingIcon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    onClick = onToggleLike
                )
                CompactGlassChip(
                    label = "Волна",
                    selected = false,
                    leadingIcon = Icons.Default.AutoAwesome,
                    onClick = onStartSimilarWave
                )
            }
        }
    }
}
@Composable
private fun LyricsPane(
    lyricsState: LyricsUiState,
    positionMs: Long,
    onSeekTo: (Long) -> Unit,
    onAdjustOffset: (Int) -> Unit,
    onResetOffset: () -> Unit,
    onPickAlternative: () -> Unit,
    onEditLyrics: () -> Unit,
    onRetry: () -> Unit
) {
    when {
        lyricsState.isLoading -> {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator()
                Text("Ищем текст песни…", style = MaterialTheme.typography.bodyMedium)
            }
        }
        lyricsState.syncedLines.isNotEmpty() -> {
            val lines = lyricsState.syncedLines
            val adjustedPosMs = (positionMs + lyricsState.offsetMs).coerceAtLeast(0L)
            val activeIndex = remember(lines, adjustedPosMs) {
                var idx = -1
                for (i in lines.indices) {
                    if (lines[i].timeMs <= adjustedPosMs) idx = i else break
                }
                idx
            }
            val listState = rememberLazyListState()
            LaunchedEffect(activeIndex) {
                if (activeIndex >= 0) {
                    listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
                }
            }
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val secLabel = if (lyricsState.offsetMs == 0) "Синхр.: 0.0с" else String.format(Locale.US, "Синхр.: %+.1fс", lyricsState.offsetMs / 1000f)
                    Text(secLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(onClick = { onAdjustOffset(-500) }) { Text("-0.5с") }
                        if (lyricsState.offsetMs != 0) {
                            TextButton(onClick = onResetOffset) { Text("Сброс") }
                        }
                        TextButton(onClick = { onAdjustOffset(500) }) { Text("+0.5с") }
                        TextButton(onClick = onPickAlternative) { Text("Другой") }
                        TextButton(onClick = onEditLyrics) { Text("Редакт.") }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(lines.size) { i ->
                        val line = lines[i]
                        val isActive = i == activeIndex
                        Text(
                            text = line.text,
                            style = if (isActive) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSeekTo((line.timeMs - lyricsState.offsetMs).coerceAtLeast(0L)) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
        !lyricsState.plainText.isNullOrBlank() -> {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onPickAlternative) { Text("Другой вариант") }
                    TextButton(onClick = onEditLyrics) { Text("Редакт.") }
                }
                Text(
                    text = lyricsState.plainText,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp)
                )
            }
        }
        else -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                Text(
                    lyricsState.error ?: "Текст для этого трека пока не загружен.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onRetry) { Text("Найти текст") }
                    OutlinedButton(onClick = onPickAlternative) { Text("Варианты") }
                    OutlinedButton(onClick = onEditLyrics) { Text("Редакт.") }
                }
            }
        }
    }
}

@Composable
private fun QueuePane(
    player: PlayerUiState,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit
) {
    if (player.queue.isEmpty()) {
        Text(
            "Очередь воспроизведения пуста. Запустите любой плейлист.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        return
    }
    val listState = rememberLazyListState()
    LaunchedEffect(player.currentIndex, player.queue.size) {
        if (player.queue.isNotEmpty() && player.currentIndex in player.queue.indices) {
            listState.scrollToItem((player.currentIndex - 2).coerceIn(0, player.queue.lastIndex))
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(player.queue, key = { it.queueKey }) { item ->
            val current = item.index == player.currentIndex
            GlassCard(
                cornerRadius = 16.dp,
                highlight = current,
                contentPadding = 12.dp,
                onClick = { onSelectIndex(item.index) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "${item.index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            item.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (current) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    if (item.index > 0) {
                        IconButton(onClick = { onMoveItem(item.index, item.index - 1) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Выше", modifier = Modifier.size(16.dp))
                        }
                    }
                    if (item.index < player.queue.lastIndex) {
                        IconButton(onClick = { onMoveItem(item.index, item.index + 1) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Ниже", modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = { onRemoveItem(item.index) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Убрать", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SleepTimerDialog(
    activeSeconds: Long,
    onSelectMinutes: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Таймер сна") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (activeSeconds > 0L) {
                    Text("Осталось: ${formatMmSs(activeSeconds * 1000L)}", style = MaterialTheme.typography.bodySmall)
                }
                listOf(15, 30, 45, 60).forEach { mins ->
                    OutlinedButton(onClick = { onSelectMinutes(mins) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Через $mins мин")
                    }
                }
                if (activeSeconds > 0L) {
                    TextButton(onClick = { onSelectMinutes(0) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Отключить таймер")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}

@Composable
private fun EqualizerDialog(
    eqState: SaveWaveMediaService.EqUiState,
    onUpdate: (Boolean, Int, Int, List<Int>, String?) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val targetDeviceKey = eqState.activeDeviceKey
    val presets = listOf(
        "Ровно" to listOf(0, 0, 0, 0, 0),
        "Бас" to listOf(650, 400, 0, 100, 200),
        "Рок" to listOf(500, 250, -150, 350, 550),
        "Вокал" to listOf(-200, 150, 550, 450, 100),
        "Электро" to listOf(550, 350, 50, 300, 600)
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Эквалайзер")
                    Text(
                        eqState.activeDeviceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = eqState.enabled,
                    onCheckedChange = { onUpdate(it, eqState.presetIndex, eqState.bassStrength, eqState.bandLevelsMb, targetDeviceKey) }
                )
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    presets.forEachIndexed { idx, (label, values) ->
                        FilterChip(
                            selected = eqState.presetIndex == idx + 1,
                            onClick = {
                                val resized = eqState.bandLevelsMb.indices.map { i -> values.getOrElse(i) { 0 }.coerceIn(eqState.minLevelMb, eqState.maxLevelMb) }
                                onUpdate(true, idx + 1, eqState.bassStrength, resized, targetDeviceKey)
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Text("Bass Boost: ${eqState.bassStrength / 10}%", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = eqState.bassStrength.toFloat(),
                    onValueChange = { onUpdate(eqState.enabled, eqState.presetIndex, it.toInt(), eqState.bandLevelsMb, targetDeviceKey) },
                    valueRange = 0f..1000f
                )
                eqState.bandLevelsMb.forEachIndexed { idx, levelMb ->
                    val hz = eqState.bandCentersHz.getOrElse(idx) { 1000 }
                    val freqLabel = if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz"
                    Text("$freqLabel (${levelMb / 100} dB)", style = MaterialTheme.typography.labelSmall)
                    Slider(
                        value = levelMb.toFloat().coerceIn(eqState.minLevelMb.toFloat(), eqState.maxLevelMb.toFloat()),
                        onValueChange = { next ->
                            val updated = eqState.bandLevelsMb.toMutableList()
                            updated[idx] = next.toInt()
                            onUpdate(eqState.enabled, 0, eqState.bassStrength, updated, targetDeviceKey)
                        },
                        valueRange = eqState.minLevelMb.toFloat()..eqState.maxLevelMb.toFloat()
                    )
                }
                if (eqState.audioSessionId > 0) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
                                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, eqState.audioSessionId)
                                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                                    putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                                }
                                ctx.startActivity(intent)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Системный эквалайзер") }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                val flat = List(eqState.bandLevelsMb.size.coerceAtLeast(1)) { 0 }
                onUpdate(false, 0, 0, flat, targetDeviceKey)
            }) { Text("Сбросить") }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Готово") }
        }
    )
}

@Composable
private fun PlayerGlassPill(
    text: String?,
    selected: Boolean,
    icon: ImageVector? = null,
    contentDescription: String? = text,
    onClick: () -> Unit
) {
    val pal = LocalLiquidPalette.current
    val shape = RoundedCornerShape(14.dp)
    val fill = Brush.horizontalGradient(if (selected) pal.pillSelectedFill else pal.pillFill)
    val border = Brush.linearGradient(if (selected) pal.cardHighlightBorder else pal.cardBorder)
    val hasText = !text.isNullOrBlank()
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = if (hasText) 11.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(17.dp),
                tint = if (selected) pal.accent else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (hasText) {
            Text(
                text = text!!,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatMmSs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

@Composable
fun CarModeScreen(
    player: PlayerUiState,
    stopAfterCurrent: Boolean,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeekRelative: (Long) -> Unit,
    onToggleStopAfterCurrent: () -> Unit,
    onDismiss: () -> Unit
) {
    val pal = LocalLiquidPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(pal.backdrop))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val compactLandscape = maxHeight < 480.dp
            Column(
                modifier = if (compactLandscape) {
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                } else {
                    Modifier.fillMaxSize()
                },
                verticalArrangement = if (compactLandscape) Arrangement.spacedBy(16.dp) else Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Режим авто", style = MaterialTheme.typography.titleMedium, color = pal.accent)
                    OutlinedButton(onClick = onDismiss) { Text("Закрыть") }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        player.title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        player.artist,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledIconButton(onClick = onPrev, modifier = Modifier.size(68.dp)) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Назад", modifier = Modifier.size(38.dp))
                    }
                    FilledIconButton(onClick = onTogglePlayPause, modifier = Modifier.size(92.dp), shape = CircleShape) {
                        Icon(
                            if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Старт/Пауза",
                            modifier = Modifier.size(50.dp)
                        )
                    }
                    FilledIconButton(onClick = onNext, modifier = Modifier.size(68.dp)) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Вперёд", modifier = Modifier.size(38.dp))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onSeekRelative(-15_000L) },
                        modifier = Modifier.weight(1f).height(54.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.Replay10, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("-15с", fontSize = 15.sp, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onToggleStopAfterCurrent,
                        modifier = Modifier.weight(1.25f).height(54.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(
                            Icons.Default.StopCircle,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (stopAfterCurrent) Color(0xFF67E8F9) else Color.White
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (stopAfterCurrent) "Стоп: ВКЛ" else "Стоп трек", fontSize = 14.sp, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { onSeekRelative(15_000L) },
                        modifier = Modifier.weight(1f).height(54.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.Forward10, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("+15с", fontSize = 15.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedPitchDialog(
    speed: Float,
    pitch: Float,
    abStartMs: Long?,
    abEndMs: Long?,
    onApply: (Float, Float) -> Unit,
    onToggleAb: () -> Unit,
    onClearAb: () -> Unit,
    onDismiss: () -> Unit
) {
    var curSpeed by remember(speed) { mutableStateOf(speed.coerceIn(0.5f, 2.0f)) }
    var curPitch by remember(pitch) { mutableStateOf(pitch.coerceIn(0.5f, 2.0f)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Темп, тональность и петля") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Скорость: ${String.format(Locale.US, "%.2fx", curSpeed)}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = curSpeed,
                    onValueChange = { curSpeed = (it * 20f).toInt() / 20f },
                    onValueChangeFinished = { onApply(curSpeed, curPitch) },
                    valueRange = 0.5f..2.0f
                )
                Text("Тональность (Pitch): ${String.format(Locale.US, "%.2fx", curPitch)}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = curPitch,
                    onValueChange = { curPitch = (it * 20f).toInt() / 20f },
                    onValueChangeFinished = { onApply(curSpeed, curPitch) },
                    valueRange = 0.5f..2.0f
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { curSpeed = 1f; curPitch = 1f; onApply(1f, 1f) }, modifier = Modifier.weight(1f)) {
                        Text("1.0x", maxLines = 1)
                    }
                    OutlinedButton(onClick = { curSpeed = 0.85f; curPitch = 0.85f; onApply(0.85f, 0.85f) }, modifier = Modifier.weight(1f)) {
                        Text("Slowed", maxLines = 1)
                    }
                    OutlinedButton(onClick = { curSpeed = 1.25f; curPitch = 1.15f; onApply(1.25f, 1.15f) }, modifier = Modifier.weight(1f)) {
                        Text("Nightcore", maxLines = 1)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onToggleAb, modifier = Modifier.weight(1f)) {
                        Text(
                            when {
                                abEndMs != null -> "Сбросить A–B (${abStartMs!! / 1000L}с–${abEndMs / 1000L}с)"
                                abStartMs != null -> "Задать B (A=${abStartMs / 1000L}с)"
                                else -> "Поставить точку A"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (abStartMs != null || abEndMs != null) {
                        TextButton(onClick = onClearAb) { Text("Сброс") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Готово") }
        }
    )
}

@Composable
private fun StationCastDialog(
    castState: StationCastUiState,
    lanCastState: LanCastState,
    hasYandexToken: Boolean,
    hasLocalTrack: Boolean,
    onLoginYandex: () -> Unit,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredStation) -> Unit,
    onResetPin: (DiscoveredStation) -> Unit,
    onHandoffToStation: () -> Unit,
    onHandoffFromStation: () -> Unit,
    onVolumeChange: (Double) -> Unit,
    onSwitchBluetooth: () -> Unit,
    onDisconnect: () -> Unit,
    onDiscoverLanCast: () -> Unit,
    onConnectLanCast: (LanCastDevice) -> Unit,
    onLanCastVolume: (Float) -> Unit,
    onDisconnectLanCast: () -> Unit,
    onDismiss: () -> Unit
) {
    var volSlider by remember(castState.playerState.volume) { mutableStateOf(castState.playerState.volume.toFloat().coerceIn(0f, 1f)) }
    var lanVolSlider by remember(lanCastState.volume01) { mutableStateOf(lanCastState.volume01.coerceIn(0f, 1f)) }
    var castTab by rememberSaveable { mutableIntStateOf(if (lanCastState.status == LanCastConnStatus.CONNECTED) 1 else 0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Трансляция в Wi-Fi") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(selected = castTab == 0, onClick = { castTab = 0 }, label = { Text("Яндекс Станция") }, modifier = Modifier.weight(1f))
                    FilterChip(selected = castTab == 1, onClick = { castTab = 1 }, label = { Text("DLNA / Cast / ТВ") }, modifier = Modifier.weight(1f))
                }
                if (castTab == 0) {
                if (!hasYandexToken) {
                    Text(
                        "Войдите в Яндекс-аккаунт (к которому привязана Станция), чтобы получить локальный ключ Glagol.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(onClick = onLoginYandex, modifier = Modifier.fillMaxWidth()) {
                        Text("Войти в Яндекс (OAuth)")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onDiscover,
                        enabled = !castState.isDiscovering,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (castState.isDiscovering) "Ищем в Wi-Fi…" else "Найти в Wi-Fi")
                    }
                    if (hasYandexToken) {
                        OutlinedButton(onClick = onLoginYandex) { Text("Аккаунт") }
                    }
                }
                castState.lastError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                val connected = castState.connectedStation
                if (connected != null && castState.status == StationConnStatus.CONNECTED) {
                    Text(
                        "Подключено: ${connected.name} (${connected.lanIp})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text("Громкость Станции: ${(volSlider * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = volSlider,
                        onValueChange = { volSlider = it },
                        onValueChangeFinished = { onVolumeChange(volSlider.toDouble()) }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onHandoffToStation,
                            enabled = hasLocalTrack,
                            modifier = Modifier.weight(1f)
                        ) { Text("С телефона →", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        OutlinedButton(
                            onClick = onHandoffFromStation,
                            modifier = Modifier.weight(1f)
                        ) { Text("← На телефон", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if (connected.supportsBluetoothSink) {
                        OutlinedButton(onClick = onSwitchBluetooth, modifier = Modifier.fillMaxWidth()) {
                            Text("Включить Bluetooth на Станции (для Opus / без Плюса)")
                        }
                    } else {
                        Text("У Станции Лайт 1 нет классического Bluetooth — передача только MP3/M4A/FLAC по Wi-Fi.", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                        Text("Отключиться", color = MaterialTheme.colorScheme.error)
                    }
                } else if (connected != null && castState.status == StationConnStatus.PIN_MISMATCH) {
                    OutlinedButton(onClick = { onResetPin(connected) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Сбросить ключ и переподключиться к ${connected.name}")
                    }
                }
                if (castState.stations.isEmpty() && !castState.isDiscovering) {
                    Text(
                        "Станции в текущей Wi-Fi сети не найдены. Убедитесь, что телефон и колонка в одном роутере (без гостевой изоляции).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    castState.stations.forEach { st ->
                        val isSel = connected?.deviceId == st.deviceId && castState.status == StationConnStatus.CONNECTED
                        OutlinedButton(
                            onClick = { onConnect(st) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isSel) "✓ ${st.name} (${st.lanIp})" else "${st.name} • ${st.platform.ifBlank { "Glagol" }} (${st.lanIp})")
                        }
                    }
                }
                } else {
                    OutlinedButton(
                        onClick = onDiscoverLanCast,
                        enabled = lanCastState.status != LanCastConnStatus.DISCOVERING,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (lanCastState.status == LanCastConnStatus.DISCOVERING) "Ищем DLNA и Google Cast…" else "Найти ТВ / колонки в Wi-Fi")
                    }
                    lanCastState.lastError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    val lanDev = lanCastState.connectedDevice
                    if (lanDev != null && lanCastState.status == LanCastConnStatus.CONNECTED) {
                        Text(
                            "Подключено: ${lanDev.name} (${lanDev.protocol.label})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text("Громкость: ${(lanVolSlider * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = lanVolSlider,
                            onValueChange = { lanVolSlider = it },
                            onValueChangeFinished = { onLanCastVolume(lanVolSlider) }
                        )
                        OutlinedButton(onClick = onDisconnectLanCast, modifier = Modifier.fillMaxWidth()) {
                            Text("Отключиться", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    lanCastState.devices.forEach { dev ->
                        val isSel = lanDev?.id == dev.id && lanCastState.status == LanCastConnStatus.CONNECTED
                        OutlinedButton(onClick = { onConnectLanCast(dev) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (isSel) "✓ ${dev.name} (${dev.protocol.label})" else "${dev.name} • ${dev.protocol.label} (${dev.host})")
                        }
                    }
                    Text(
                        "Для Apple TV / HomePod / AirPlay 2 откройте Web Remote на вкладке «Ещё» в Safari на iPhone/Mac и направьте звук в AirPlay через Пункт управления.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Готово") }
        }
    )
}
