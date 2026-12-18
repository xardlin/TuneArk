package com.savewave.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.desktop.healer.DesktopTrackDownloadProgress
import java.util.Locale

fun desktopSourcePlatformLabel(platform: SourcePlatform): String = when (platform) {
    SourcePlatform.YANDEX_MUSIC -> "Яндекс Музыка"
    SourcePlatform.VK -> "ВКонтакте"
    SourcePlatform.SPOTIFY -> "Spotify"
    SourcePlatform.YOUTUBE -> "YouTube"
    SourcePlatform.SOUNDCLOUD -> "SoundCloud"
    SourcePlatform.DEEZER -> "Deezer"
    SourcePlatform.APPLE_MUSIC -> "Apple Music"
    SourcePlatform.BANDCAMP -> "Bandcamp"
    SourcePlatform.ZVUK -> "Звук"
    SourcePlatform.PROMODJ -> "PromoDJ"
    SourcePlatform.TELEGRAM -> "Telegram"
    SourcePlatform.TIKTOK -> "TikTok"
    SourcePlatform.CUE -> "CUE"
    SourcePlatform.LOCAL_FILE -> "Локальные файлы"
    SourcePlatform.M3U -> "M3U"
    SourcePlatform.MANUAL -> "Вручную"
    SourcePlatform.OPENSUBSONIC -> "OpenSubsonic"
}

fun formatDesktopTrackProgressText(prog: DesktopTrackDownloadProgress): String = when (prog.stage) {
    "Поиск" -> "Поиск источника…"
    "Подключение" -> "Подключение…"
    "Теги" -> "Запись тегов и обложки…"
    else -> {
        val pct = prog.percent
        val mbRead = prog.bytesRead / (1024.0 * 1024.0)
        val mbTot = prog.totalBytes / (1024.0 * 1024.0)
        when {
            pct != null && prog.totalBytes > 0L -> String.format(Locale.US, "Скачивание %d%% • %.1f / %.1f МБ", pct, mbRead, mbTot)
            pct != null && prog.bytesRead > 0L -> String.format(Locale.US, "Скачивание %d%% • %.1f МБ", pct, mbRead)
            pct != null -> "Скачивание $pct%"
            prog.bytesRead > 0L -> String.format(Locale.US, "Скачивание • %.1f МБ", mbRead)
            else -> "Подготовка…"
        }
    }
}

@Composable
fun DesktopBatchDownloadDialog(
    missingTracks: List<TrackItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<TrackItem>) -> Unit
) {
    var onlyBlocked by remember { mutableStateOf(false) }
    val blocked = remember(missingTracks) { missingTracks.filter { !it.originalAvailable } }
    val eligible = if (onlyBlocked) blocked else missingTracks
    val maxCount = eligible.size
    var countText by remember(maxCount) { mutableStateOf(maxCount.toString()) }
    val parsed = countText.toIntOrNull()?.coerceIn(1, maxCount.coerceAtLeast(1)) ?: maxCount
    val presets = remember(maxCount) {
        buildList {
            if (maxCount > 0) add(maxCount to "Все ($maxCount)")
            listOf(50, 100, 250).filter { it < maxCount }.forEach { add(it to "$it") }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Массовое скачивание треков") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Не скачано в текущем списке: $maxCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { (v, lbl) ->
                        FilterChip(selected = parsed == v, onClick = { countText = v.toString() }, label = { Text(lbl) })
                    }
                }
                OutlinedTextField(
                    value = countText,
                    onValueChange = { raw -> countText = raw.filter { it.isDigit() }.take(5) },
                    label = { Text("Сколько скачать (1–${maxCount.coerceAtLeast(1)})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (blocked.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onlyBlocked = !onlyBlocked },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = onlyBlocked, onCheckedChange = { onlyBlocked = it })
                        Text("Только заблокированные (${blocked.size})", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = maxCount > 0 && parsed > 0, onClick = { onConfirm(eligible.take(parsed)) }) {
                Text("Скачать ($parsed)")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
fun DesktopSelectiveCleanupDialog(
    allTracks: List<TrackItem>,
    currentViewTracks: List<TrackItem>,
    currentViewLabel: String,
    isSubset: Boolean,
    isAppOwnedPath: (String?) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (trackIds: List<String>, deleteFilesOnly: Boolean, pruneEmptyPlaylists: Boolean) -> Unit
) {
    var useAll by remember { mutableStateOf(!isSubset) }
    var selectedPlatform by remember { mutableStateOf<SourcePlatform?>(null) }
    var statusMode by remember { mutableStateOf(0) } // 0=all, 1=downloaded, 2=not downloaded, 3=errors
    var deleteFilesOnly by remember { mutableStateOf(false) }
    var pruneEmpty by remember { mutableStateOf(true) }

    val base = if (useAll) allTracks else currentViewTracks
    val platformCounts = remember(base) {
        base.groupingBy { it.sourcePlatform }.eachCount().entries.sortedByDescending { it.value }
    }
    if (selectedPlatform != null && platformCounts.none { it.key == selectedPlatform }) {
        selectedPlatform = null
    }
    val matched = remember(base, selectedPlatform, statusMode) {
        base.filter { t ->
            val okPl = selectedPlatform == null || t.sourcePlatform == selectedPlatform
            val okSt = when (statusMode) {
                1 -> t.isPlayableOffline
                2 -> !t.isPlayableOffline
                3 -> t.status == TrackStatus.UNRESOLVED || (!t.isPlayableOffline && t.lastError != null)
                else -> true
            }
            okPl && okSt
        }
    }
    val appOwned = remember(matched) { matched.filter { isAppOwnedPath(it.localPath) } }
    if (deleteFilesOnly && appOwned.isEmpty()) deleteFilesOnly = false
    val effectiveCount = if (deleteFilesOnly) appOwned.size else matched.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выборочная очистка медиатеки") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isSubset) {
                    Text("Область", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = !useAll, onClick = { useAll = false }, label = { Text("$currentViewLabel (${currentViewTracks.size})") })
                        FilterChip(selected = useAll, onClick = { useAll = true }, label = { Text("Вся библиотека (${allTracks.size})") })
                    }
                }
                Text("Источник", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(selected = selectedPlatform == null, onClick = { selectedPlatform = null }, label = { Text("Все (${base.size})") })
                    platformCounts.forEach { (pl, cnt) ->
                        FilterChip(
                            selected = selectedPlatform == pl,
                            onClick = { selectedPlatform = pl },
                            label = { Text("${desktopSourcePlatformLabel(pl)} ($cnt)") }
                        )
                    }
                }
                Text("Статус", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Все", 1 to "Скачанные", 2 to "Не скачанные", 3 to "Ошибки").forEach { (idx, lbl) ->
                        FilterChip(selected = statusMode == idx, onClick = { statusMode = idx }, label = { Text(lbl) })
                    }
                }
                Text("Действие", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { deleteFilesOnly = false },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = !deleteFilesOnly, onClick = { deleteFilesOnly = false })
                    Text("Удалить треки и скачанные TuneArk файлы", style = MaterialTheme.typography.bodyMedium)
                }
                val canFilesOnly = appOwned.isNotEmpty()
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = canFilesOnly) { deleteFilesOnly = true },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = deleteFilesOnly, onClick = { if (canFilesOnly) deleteFilesOnly = true }, enabled = canFilesOnly)
                    Text(
                        "Только скачанные файлы (${appOwned.size}) — оставить в списке",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (canFilesOnly) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!deleteFilesOnly) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { pruneEmpty = !pruneEmpty },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = pruneEmpty, onCheckedChange = { pruneEmpty = it })
                        Text("Удалять опустевшие плейлисты", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    "Подходит треков: ${matched.size} • Скачано TuneArk: ${appOwned.size}. Ваши локальные папки на диске не затрагиваются.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = effectiveCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                onClick = {
                    val ids = (if (deleteFilesOnly) appOwned else matched).map { it.id }
                    onConfirm(ids, deleteFilesOnly, pruneEmpty)
                }
            ) { Text(if (deleteFilesOnly) "Удалить файлы ($effectiveCount)" else "Удалить ($effectiveCount)") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
