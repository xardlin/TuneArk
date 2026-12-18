package com.savewave.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.media.LrcParser
import com.savewave.app.player.PlaybackEngineState
import com.savewave.desktop.media.DesktopLyricsResult
import java.util.Locale

@Composable
fun DesktopNowPlayingPane(
    player: PlaybackEngineState,
    artworkBitmap: ImageBitmap?,
    lyrics: DesktopLyricsResult,
    lyricsLoading: Boolean,
    volume01: Float,
    eqBandsDb: List<Float>,
    mpvAvailable: Boolean,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onEqBandChange: (Int, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var paneTab by remember { mutableIntStateOf(0) } // 0=Обложка, 1=Текст, 2=Звук
    val pal = LocalDesktopPalette.current

    DesktopGlassCard(modifier = modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier.fillMaxHeight().padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("Обложка", "Текст", "Звук").forEachIndexed { idx, label ->
                    FilterChip(
                        selected = paneTab == idx,
                        onClick = { paneTab = idx },
                        label = { Text(label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (!mpvAvailable) {
                Text(
                    "Режим без libmpv: установите libmpv или используйте Windows-установщик.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when (paneTab) {
                    0 -> Box(
                        modifier = Modifier
                            .widthIn(max = 260.dp)
                            .fillMaxWidth(0.78f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Brush.linearGradient(listOf(pal.glow1.copy(alpha = 0.28f), pal.glow2.copy(alpha = 0.22f))))
                            .border(1.dp, pal.cardBorder, RoundedCornerShape(22.dp)),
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
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                modifier = Modifier.size(64.dp)
                            )
                        }
                    }
                    1 -> DesktopLyricsView(lyrics = lyrics, lyricsLoading = lyricsLoading, positionMs = player.positionMs, onSeek = onSeek)
                    else -> DesktopSoundControls(
                        volume01 = volume01,
                        playbackSpeed = player.playbackSpeed,
                        eqBandsDb = eqBandsDb,
                        onVolumeChange = onVolumeChange,
                        onSpeedChange = onSpeedChange,
                        onEqBandChange = onEqBandChange
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    player.title.ifBlank { "Выберите трек" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    player.artist.ifBlank { "TuneArk Desktop" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val dur = player.durationMs.coerceAtLeast(1L)
            val pos = player.positionMs.coerceIn(0L, dur)
            Slider(
                value = pos.toFloat() / dur.toFloat(),
                onValueChange = { frac -> onSeek((frac * dur).toLong()) },
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmtMs(pos), style = MaterialTheme.typography.labelSmall)
                Text(fmtMs(player.durationMs), style = MaterialTheme.typography.labelSmall)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = "Случайно",
                        tint = if (player.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onPrev) { Icon(Icons.Default.SkipPrevious, contentDescription = "Назад") }
                Button(onClick = onTogglePlayPause, shape = RoundedCornerShape(20.dp)) {
                    Icon(
                        if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Пауза/Играть"
                    )
                }
                IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, contentDescription = "Вперёд") }
                IconButton(onClick = onToggleRepeat) {
                    Icon(
                        Icons.Default.Repeat,
                        contentDescription = "Повтор",
                        tint = if (player.repeatAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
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
                    color = if (isCur) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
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
        Text("Текст песни не найден.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DesktopSoundControls(
    volume01: Float,
    playbackSpeed: Float,
    eqBandsDb: List<Float>,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onEqBandChange: (Int, Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Громкость (${(volume01 * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium)
        Slider(value = volume01, onValueChange = onVolumeChange, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(0.85f, 1.0f, 1.15f, 1.25f).forEach { spd ->
                FilterChip(
                    selected = kotlin.math.abs(playbackSpeed - spd) < 0.02f,
                    onClick = { onSpeedChange(spd) },
                    label = { Text("${spd}x") }
                )
            }
        }
        Text("Эквалайзер (5 полос)", style = MaterialTheme.typography.labelMedium)
        val labels = listOf("60", "230", "910", "3.6k", "14k")
        eqBandsDb.forEachIndexed { i, dbVal ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(labels.getOrElse(i) { "" }, style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth(0.16f))
                Slider(value = dbVal, onValueChange = { onEqBandChange(i, it) }, valueRange = -12f..12f, modifier = Modifier.weight(1f))
            }
        }
    }
}

private fun fmtMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
}
