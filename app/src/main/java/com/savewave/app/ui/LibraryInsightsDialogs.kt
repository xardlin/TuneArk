package com.savewave.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.media.LyricsSearchOption
import com.savewave.app.mix.ListeningStatsSummary

@Composable
fun BatchEditTagsDialog(
    trackCount: Int,
    onDismiss: () -> Unit,
    onApply: (artist: String?, album: String?, coverUrl: String?) -> Unit
) {
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    var coverUrl by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Пакетные теги ($trackCount)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Оставьте поле пустым, чтобы не менять его у выбранных треков. Для оффлайн-файлов теги и обложка запишутся внутрь файла.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Исполнитель (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Альбом (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = coverUrl,
                    onValueChange = { coverUrl = it },
                    label = { Text("HTTPS URL обложки (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(artist.ifBlank { null }, album.ifBlank { null }, coverUrl.ifBlank { null }) },
                enabled = artist.isNotBlank() || album.isNotBlank() || coverUrl.isNotBlank()
            ) { Text("Применить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun ListeningStatsDialog(
    stats: ListeningStatsSummary,
    onDismiss: () -> Unit
) {
    val totalMin = (stats.totalListenedMs / 60_000L).coerceAtLeast(0L)
    val hours = totalMin / 60L
    val mins = totalMin % 60L
    val timeLabel = if (hours > 0L) "$hours ч $mins мин" else "$mins мин"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Итоги и статистика (оффлайн)") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Треков: ${stats.totalTracks} • Оффлайн: ${stats.offlineTracks} • Lossless: ${stats.losslessCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Прослушиваний: ${stats.totalPlays} • В любимом: ${stats.likedTracks}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Время прослушивания: $timeLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (stats.topArtists.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Топ исполнителей", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    stats.topArtists.forEachIndexed { idx, row ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                "${idx + 1}. ${row.artist}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${row.plays} просл. (${row.trackCount} тр.)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (stats.topTracks.isNotEmpty()) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Топ треков", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    stats.topTracks.forEachIndexed { idx, tr ->
                        val playsTag = if (tr.playCount > 0) " (${tr.playCount})" else ""
                        Text(
                            "${idx + 1}. ${tr.artist} — ${tr.title}$playsTag",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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
fun LyricsPickerDialog(
    options: List<LyricsSearchOption>,
    isLoading: Boolean,
    onSelect: (LyricsSearchOption) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выбор варианта текста (lrclib)") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                if (isLoading) {
                    Text("Ищем варианты на lrclib…", style = MaterialTheme.typography.bodySmall)
                } else if (options.isEmpty()) {
                    Text("Альтернативных текстов не найдено.", style = MaterialTheme.typography.bodySmall)
                } else {
                    options.forEach { opt ->
                        val syncTag = if (!opt.syncedLyrics.isNullOrBlank()) "LRC ✓" else "Plain"
                        val durTag = if (opt.durationSec > 0L) " • ${opt.durationSec / 60}:${"%02d".format(opt.durationSec % 60)}" else ""
                        OutlinedButton(
                            onClick = { onSelect(opt) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "${opt.artistName} — ${opt.trackName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "$syncTag$durTag${opt.albumName?.let { " • $it" }.orEmpty()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}
