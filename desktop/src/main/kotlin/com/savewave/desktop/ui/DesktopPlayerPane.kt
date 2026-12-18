package com.savewave.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.player.PlaybackEngineState
import java.util.Locale

@Composable
fun DesktopNowPlayingPane(
    player: PlaybackEngineState,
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
    DesktopGlassCard(modifier = modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier.fillMaxHeight().padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Сейчас играет", style = MaterialTheme.typography.titleMedium)
            if (!mpvAvailable) {
                Text(
                    "Режим без libmpv: подключите библиотеку mpv в настройках для воспроизведения звука.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    player.title.ifBlank { "Выберите трек" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    player.artist.ifBlank { "TuneArk Desktop" },
                    style = MaterialTheme.typography.bodyMedium,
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

            Text("Громкость (${(volume01 * 100).toInt()}%)", style = MaterialTheme.typography.labelMedium)
            Slider(value = volume01, onValueChange = onVolumeChange, modifier = Modifier.fillMaxWidth())

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(0.85f, 1.0f, 1.15f, 1.25f).forEach { spd ->
                    FilterChip(
                        selected = kotlin.math.abs(player.playbackSpeed - spd) < 0.02f,
                        onClick = { onSpeedChange(spd) },
                        label = { Text("${spd}x") }
                    )
                }
            }

            Spacer(Modifier.height(2.dp))
            Text("Эквалайзер (5 полос)", style = MaterialTheme.typography.labelMedium)
            val labels = listOf("60", "230", "910", "3.6k", "14k")
            eqBandsDb.forEachIndexed { i, dbVal ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(labels.getOrElse(i) { "" }, style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth(0.16f))
                    Slider(
                        value = dbVal,
                        onValueChange = { onEqBandChange(i, it) },
                        valueRange = -12f..12f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private fun fmtMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
}
