package com.savewave.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.cast.LanCastDevice
import com.savewave.app.cast.LanCastProtocol
import com.savewave.app.media.LrcParser
import com.savewave.app.player.PlaybackEngineState
import com.savewave.desktop.media.DesktopLyricsResult
import java.util.Locale

@Composable
fun DesktopBottomPlayerDock(
    player: PlaybackEngineState,
    artworkBitmap: ImageBitmap?,
    isLiked: Boolean,
    volume01: Float,
    inspectorOpen: Boolean,
    inspectorTab: Int,
    onToggleLikeCurrent: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSelectInspectorTab: (Int) -> Unit,
    onToggleInspector: () -> Unit,
    castDevices: List<LanCastDevice> = emptyList(),
    activeCastDevice: LanCastDevice? = null,
    isDiscoveringCast: Boolean = false,
    onDiscoverCast: () -> Unit = {},
    onPlayOnCast: (LanCastDevice) -> Unit = {},
    onStopCast: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val pal = LocalDesktopPalette.current
    DesktopGlassCard(modifier = modifier.fillMaxWidth().height(92.dp), contentPadding = 10.dp) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left: Artwork + Title + Artist + Like
            Row(
                modifier = Modifier.weight(0.30f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DesktopTooltip("Показать обложку трека") {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.linearGradient(listOf(pal.glow1.copy(alpha = 0.35f), pal.glow2.copy(alpha = 0.25f))))
                            .border(0.8.dp, pal.cardBorder, RoundedCornerShape(12.dp))
                            .clickable(onClick = { onSelectInspectorTab(0) }),
                        contentAlignment = Alignment.Center
                    ) {
                        if (artworkBitmap != null) {
                            Image(bitmap = artworkBitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        player.title.ifBlank { "Ничего не играет" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        player.artist.ifBlank { "Выберите трек в медиатеке" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (player.currentTrackId != null) {
                    DesktopTooltip(if (isLiked) "Убрать из любимых" else "Добавить в любимые") {
                        IconButton(onClick = onToggleLikeCurrent, modifier = Modifier.size(34.dp)) {
                            Icon(
                                if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Нравится",
                                tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            // Center: Transport Controls + Seekbar
            Column(
                modifier = Modifier.weight(0.42f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DesktopTooltip(if (player.shuffleEnabled) "Случайный порядок: вкл" else "Перемешать очередь") {
                        IconButton(onClick = onToggleShuffle, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Shuffle,
                                contentDescription = "Случайно",
                                tint = if (player.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    DesktopTooltip("Предыдущий трек (Ctrl+←)") {
                        IconButton(onClick = onPrev, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Назад")
                        }
                    }
                    DesktopTooltip(if (player.isPlaying) "Пауза (Space)" else "Воспроизвести (Space)") {
                        Button(
                            onClick = onTogglePlayPause,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.size(38.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
                        ) {
                            Icon(
                                if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Пауза / Воспроизвести",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    DesktopTooltip("Следующий трек (Ctrl+→)") {
                        IconButton(onClick = onNext, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Вперёд")
                        }
                    }
                    DesktopTooltip(if (player.repeatAll) "Повтор плейлиста: вкл" else "Повтор плейлиста") {
                        IconButton(onClick = onToggleRepeat, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Repeat,
                                contentDescription = "Повтор",
                                tint = if (player.repeatAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                val dur = player.durationMs.coerceAtLeast(1L)
                val pos = player.positionMs.coerceIn(0L, dur)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(fmtMs(pos), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    DesktopSlimSlider(
                        value = pos.toFloat() / dur.toFloat(),
                        onValueChange = { frac -> onSeek((frac * dur).toLong()) },
                        modifier = Modifier.weight(1f)
                    )
                    Text(fmtMs(player.durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Right: Inspector Toggles + Volume
            var lastNonZeroVolume by remember { androidx.compose.runtime.mutableFloatStateOf(1.0f) }
            if (volume01 > 0.01f) lastNonZeroVolume = volume01
            Row(
                modifier = Modifier.weight(0.28f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                var speakersMenuOpen by remember { mutableStateOf(false) }
                Box {
                    DesktopTooltip(
                        if (activeCastDevice != null) "Колонки: ${activeCastDevice.name}" else "Колонки (Яндекс Станция, Cast, DLNA)"
                    ) {
                        IconButton(
                            onClick = {
                                val nextOpen = !speakersMenuOpen
                                speakersMenuOpen = nextOpen
                                if (nextOpen && castDevices.isEmpty() && !isDiscoveringCast) {
                                    onDiscoverCast()
                                }
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                if (activeCastDevice != null) Icons.Default.CastConnected else Icons.Default.Speaker,
                                contentDescription = "Колонки",
                                tint = if (activeCastDevice != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = speakersMenuOpen,
                        onDismissRequest = { speakersMenuOpen = false },
                        modifier = Modifier.widthIn(min = 260.dp, max = 320.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Колонки",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(
                                onClick = { onDiscoverCast() },
                                enabled = !isDiscoveringCast
                            ) {
                                if (isDiscoveringCast) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Поиск…")
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Обновить")
                                }
                            }
                        }
                        HorizontalDivider()
                        Column(
                            modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())
                        ) {
                            if (castDevices.isEmpty()) {
                                Text(
                                    if (isDiscoveringCast) "Ищем Яндекс Станции, Cast и DLNA…"
                                    else "Устройства не найдены.\nПроверьте общую Wi-Fi сеть и доступ «Локальная сеть».",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                )
                            } else {
                                val groups = listOf(
                                    LanCastProtocol.YANDEX_STATION to "Яндекс Станции",
                                    LanCastProtocol.GOOGLE_CAST to "Google Cast",
                                    LanCastProtocol.DLNA to "DLNA / UPnP"
                                )
                                groups.forEach { (proto, header) ->
                                    val items = castDevices.filter { it.protocol == proto }
                                    if (items.isNotEmpty()) {
                                        Text(
                                            header,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                        )
                                        items.forEach { dev ->
                                            val isActive = activeCastDevice?.id == dev.id
                                            DropdownMenuItem(
                                                modifier = Modifier.semantics { selected = isActive },
                                                text = {
                                                    Column {
                                                        Text(
                                                            dev.name,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                                        )
                                                        Text(
                                                            if (dev.modelName.isNotBlank()) "${dev.host} • ${dev.modelName}" else dev.host,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        if (proto == LanCastProtocol.YANDEX_STATION) Icons.Default.Speaker else Icons.Default.Cast,
                                                        contentDescription = null,
                                                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                trailingIcon = if (isActive) {
                                                    { Icon(Icons.Default.Check, contentDescription = "Активно", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)) }
                                                } else null,
                                                onClick = {
                                                    speakersMenuOpen = false
                                                    onPlayOnCast(dev)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (activeCastDevice != null) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Остановить трансляцию", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(Icons.Default.Stop, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    speakersMenuOpen = false
                                    onStopCast()
                                }
                            )
                        }
                    }
                }
                DesktopTooltip("Текст песни (синхронный LRC)") {
                    IconButton(
                        onClick = { onSelectInspectorTab(1) },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Lyrics,
                            contentDescription = "Текст песни",
                            tint = if (inspectorOpen && inspectorTab == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                DesktopTooltip("Эквалайзер и настройки звука") {
                    IconButton(
                        onClick = { onSelectInspectorTab(2) },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Equalizer,
                            contentDescription = "Эквалайзер",
                            tint = if (inspectorOpen && inspectorTab == 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                DesktopTooltip(if (inspectorOpen) "Скрыть правую панель" else "Показать правую панель") {
                    IconButton(onClick = onToggleInspector, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Default.ViewSidebar,
                            contentDescription = "Боковая панель",
                            tint = if (inspectorOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                DesktopTooltip(if (volume01 <= 0.01f) "Включить звук" else "Выключить звук") {
                    IconButton(
                        onClick = { onVolumeChange(if (volume01 <= 0.01f) lastNonZeroVolume.coerceAtLeast(0.2f) else 0f) },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            if (volume01 <= 0.01f) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Громкость",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                DesktopSlimSlider(
                    value = volume01.coerceIn(0f, 1f),
                    onValueChange = onVolumeChange,
                    modifier = Modifier.width(92.dp)
                )
            }
        }
    }
}

@Composable
fun DesktopInspectorPane(
    player: PlaybackEngineState,
    artworkBitmap: ImageBitmap?,
    lyrics: DesktopLyricsResult,
    lyricsLoading: Boolean,
    volume01: Float,
    eqBandsDb: List<Float>,
    mpvAvailable: Boolean,
    inspectorTab: Int,
    onSelectTab: (Int) -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onEqBandChange: (Int, Float) -> Unit,
    onResetEq: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pal = LocalDesktopPalette.current
    DesktopGlassCard(modifier = modifier.width(304.dp).fillMaxHeight(), contentPadding = 12.dp) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf("Обложка", "Текст", "Звук").forEachIndexed { idx, label ->
                    val sel = inspectorTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                            .border(0.8.dp, if (sel) MaterialTheme.colorScheme.primary else pal.cardBorder, RoundedCornerShape(10.dp))
                            .clickable { onSelectTab(idx) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }

            if (!mpvAvailable) {
                Text(
                    "Аудиодвижок libmpv не подключён — подробности в Настройках.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (inspectorTab) {
                    0 -> Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .fillMaxWidth(0.88f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Brush.linearGradient(listOf(pal.glow1.copy(alpha = 0.30f), pal.glow2.copy(alpha = 0.24f))))
                                .border(1.dp, pal.cardBorder, RoundedCornerShape(20.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (artworkBitmap != null) {
                                Image(
                                    bitmap = artworkBitmap,
                                    contentDescription = player.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.78f),
                                    modifier = Modifier.size(64.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            player.title.ifBlank { "Трек не выбран" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            player.artist.ifBlank { "Выберите композицию слева" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    1 -> DesktopLyricsView(lyrics = lyrics, lyricsLoading = lyricsLoading, positionMs = player.positionMs, onSeek = onSeek)
                    else -> DesktopSoundControls(
                        volume01 = volume01,
                        playbackSpeed = player.playbackSpeed,
                        eqBandsDb = eqBandsDb,
                        onVolumeChange = onVolumeChange,
                        onSpeedChange = onSpeedChange,
                        onEqBandChange = onEqBandChange,
                        onResetEq = onResetEq
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopLyricsView(
    lyrics: DesktopLyricsResult,
    lyricsLoading: Boolean,
    positionMs: Long,
    onSeek: (Long) -> Unit
) {
    if (lyricsLoading) {
        Text("Загружаем текст песни…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (lyrics.syncedLines.isNotEmpty()) {
        val listState = rememberLazyListState()
        val activeIdx = LrcParser.activeLineIndex(lyrics.syncedLines, positionMs)
        LaunchedEffect(activeIdx) {
            if (activeIdx >= 0) {
                runCatching { listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0)) }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(lyrics.syncedLines) { idx, line ->
                val isCur = idx == activeIdx
                Text(
                    line.text,
                    textAlign = TextAlign.Center,
                    fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal,
                    color = if (isCur) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    style = if (isCur) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSeek(line.timeMs) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    } else if (!lyrics.plainText.isNullOrBlank()) {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(lyrics.plainText, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    } else {
        Text(
            "Текст песни не найден.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun DesktopSoundControls(
    volume01: Float,
    playbackSpeed: Float,
    eqBandsDb: List<Float>,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onEqBandChange: (Int, Float) -> Unit,
    onResetEq: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Громкость (${(volume01 * 100).toInt()}%)", style = MaterialTheme.typography.labelLarge)
        Slider(value = volume01.coerceIn(0f, 1f), onValueChange = onVolumeChange, modifier = Modifier.fillMaxWidth())
        Text("Скорость", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(0.85f, 1.0f, 1.15f, 1.25f).forEach { spd ->
                FilterChip(
                    selected = kotlin.math.abs(playbackSpeed - spd) < 0.02f,
                    onClick = { onSpeedChange(spd) },
                    label = { Text("${spd}x") }
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Эквалайзер (5 полос)", style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = onResetEq) { Text("Сброс") }
        }
        val labels = listOf("60", "230", "910", "3.6k", "14k")
        eqBandsDb.forEachIndexed { i, dbVal ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(labels.getOrElse(i) { "" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(38.dp))
                Slider(value = dbVal, onValueChange = { onEqBandChange(i, it) }, valueRange = -12f..12f, modifier = Modifier.weight(1f))
                Text("${dbVal.toInt()} дБ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(40.dp))
            }
        }
    }
}

@Composable
private fun DesktopSlimSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val clamped = value.coerceIn(0f, 1f)
    val latestOnChange = rememberUpdatedState(onValueChange)
    var widthPx by remember { mutableIntStateOf(1) }
    val thumbSizePx = with(LocalDensity.current) { 12.dp.toPx() }
    val trackBg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val fillCol = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .height(20.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    latestOnChange.value((offset.x / widthPx.toFloat()).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    latestOnChange.value((change.position.x / widthPx.toFloat()).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(trackBg)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .height(4.dp)
                .clip(CircleShape)
                .background(fillCol)
        )
        val travel = (widthPx - thumbSizePx).coerceAtLeast(0f)
        Box(
            modifier = Modifier
                .offset { androidx.compose.ui.unit.IntOffset((travel * clamped).toInt(), 0) }
                .size(12.dp)
                .clip(CircleShape)
                .background(Color.White)
                .border(2.dp, fillCol, CircleShape)
        )
    }
}

internal fun fmtMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
}
