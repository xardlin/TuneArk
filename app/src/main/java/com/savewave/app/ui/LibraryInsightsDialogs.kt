package com.savewave.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.media.LyricsSearchOption
import com.savewave.app.mix.ListeningStatsSummary
import com.savewave.app.model.TrackItem
import com.savewave.app.recognize.AudioDuplicateGroup
import java.io.File
import java.util.Locale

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

@Composable
fun AudioDuplicatesReviewDialog(
    groups: List<AudioDuplicateGroup>,
    onConfirmDelete: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val keptByGroup = remember(groups) {
        mutableStateMapOf<Int, String>().apply {
            groups.forEachIndexed { idx, g -> put(idx, g.keep.id) }
        }
    }
    val skippedGroups = remember(groups) { mutableStateMapOf<Int, Boolean>() }

    fun describeTrack(t: TrackItem): String {
        val ext = t.localExt?.uppercase() ?: "AUDIO"
        val sizeMb = t.localPath?.takeIf { !it.startsWith("content://") }?.let {
            val len = File(it).length()
            if (len > 0L) String.format(Locale.US, "%.1f МБ", len / (1024.0 * 1024.0)) else null
        }
        val dur = if (t.durationSec > 0L) "${t.durationSec / 60}:${"%02d".format(t.durationSec % 60)}" else ""
        return listOfNotNull(ext, dur.takeIf { it.isNotBlank() }, sizeMb, t.healedSource).joinToString(" • ")
    }

    val totalToDelete = groups.indices.sumOf { idx ->
        if (skippedGroups[idx] == true) 0
        else {
            val all = listOf(groups[idx].keep) + groups[idx].duplicates
            val keptId = keptByGroup[idx] ?: groups[idx].keep.id
            all.count { it.id != keptId }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Аудиодубликаты (${groups.size} групп)") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Выберите копию, которую нужно оставить в каждой группе. Остальные будут удалены (с возможностью Отменить).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                groups.forEachIndexed { idx, g ->
                    val all = remember(g) { listOf(g.keep) + g.duplicates }
                    val isSkipped = skippedGroups[idx] == true
                    val keepId = keptByGroup[idx] ?: g.keep.id
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Группа #${idx + 1} (${(g.similarity * 100).toInt()}% сходства)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = !isSkipped,
                                onCheckedChange = { checked -> skippedGroups[idx] = !checked }
                            )
                            Text("Объединить", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    all.forEach { t ->
                        val selected = !isSkipped && t.id == keepId
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                enabled = !isSkipped,
                                onClick = { keptByGroup[idx] = t.id }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${t.artist} — ${t.title}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    describeTrack(t),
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
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
        confirmButton = {
            Button(
                enabled = totalToDelete > 0,
                onClick = {
                    val removeIds = mutableListOf<String>()
                    groups.forEachIndexed { idx, g ->
                        if (skippedGroups[idx] != true) {
                            val keepId = keptByGroup[idx] ?: g.keep.id
                            (listOf(g.keep) + g.duplicates)
                                .filter { it.id != keepId }
                                .forEach { removeIds += it.id }
                        }
                    }
                    onConfirmDelete(removeIds)
                }
            ) { Text("Удалить ($totalToDelete)") }
        }
    )
}

internal fun stampCurrentLrcLine(text: String, cursor: Int, tag: String): Pair<String, Int> {
    val safeCursor = cursor.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', (safeCursor - 1).coerceAtLeast(0)).let { idx ->
        if (safeCursor == 0 || idx < 0) 0 else idx + 1
    }
    val rawLineEnd = text.indexOf('\n', safeCursor)
    val lineEnd = if (rawLineEnd < 0) text.length else rawLineEnd
    val currentLine = text.substring(lineStart, lineEnd)
    val stripped = currentLine.replace(Regex("""^\s*(?:\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]\s*)*"""), "")
    val stampedLine = "$tag $stripped"
    val updated = text.substring(0, lineStart) + stampedLine + text.substring(lineEnd)
    val delta = stampedLine.length - currentLine.length
    val shiftedEnd = (lineEnd + delta).coerceIn(0, updated.length)
    var nextPos = shiftedEnd + 1
    while (nextPos < updated.length && updated[nextPos] == '\n') {
        nextPos++
    }
    val targetCursor = if (nextPos <= updated.length && shiftedEnd < updated.length) nextPos else updated.length
    return updated to targetCursor
}

@Composable
fun LyricsEditorDialog(
    trackKeyId: String?,
    initialText: String,
    currentPositionMs: Long,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var field by remember(trackKeyId) {
        mutableStateOf(TextFieldValue(initialText, TextRange(0)))
    }
    fun formatLrcTag(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val mins = safe / 60_000L
        val secs = (safe % 60_000L) / 1000L
        val cs = (safe % 1000L) / 10L
        return String.format(Locale.US, "[%02d:%02d.%02d]", mins, secs, cs)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Редактор текста / LRC") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Обычный текст или [mm:ss.xx] Строка. «Таймкод строки» проставит метку на текущую строку и перейдёт к следующей.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val tag = formatLrcTag(currentPositionMs)
                            val (nextText, nextCursor) = stampCurrentLrcLine(field.text, field.selection.start, tag)
                            field = TextFieldValue(nextText, TextRange(nextCursor))
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("${formatLrcTag(currentPositionMs)} → след.") }
                }
                OutlinedTextField(
                    value = field,
                    onValueChange = { field = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 300.dp),
                    placeholder = { Text("[00:12.50] Первая строка…") }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
        confirmButton = {
            Button(onClick = { onSave(field.text) }) { Text("Сохранить") }
        }
    )
}
