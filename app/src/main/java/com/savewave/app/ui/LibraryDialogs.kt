package com.savewave.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.savewave.app.model.SourcePlatform
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import java.util.Locale

enum class CleanupScope { CURRENT_VIEW, ALL_LIBRARY }

enum class CleanupStatus(val label: String) {
    ALL("Все"),
    DOWNLOADED("Скачанные"),
    NOT_DOWNLOADED("Не скачанные"),
    ERRORS("Ошибки")
}

fun sourcePlatformLabel(platform: SourcePlatform): String = when (platform) {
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
    SourcePlatform.LOCAL_FILE -> "Файлы телефона"
    SourcePlatform.M3U -> "M3U"
    SourcePlatform.MANUAL -> "Вручную"
    SourcePlatform.OPENSUBSONIC -> "OpenSubsonic"
}

/**
 * Single shared predicate used by both the SelectiveCleanupDialog live preview
 * and the actual cleanup action so counts and deleted tracks always match 1:1.
 */
fun filterTracksForCleanup(
    allTracks: List<TrackItem>,
    currentViewTracks: List<TrackItem>,
    scope: CleanupScope,
    platform: SourcePlatform?,
    status: CleanupStatus
): List<TrackItem> {
    val base = if (scope == CleanupScope.CURRENT_VIEW) currentViewTracks else allTracks
    return base.filter { t ->
        val okPlatform = platform == null || t.sourcePlatform == platform
        val okStatus = when (status) {
            CleanupStatus.ALL -> true
            CleanupStatus.DOWNLOADED -> t.isPlayableOffline
            CleanupStatus.NOT_DOWNLOADED -> !t.isPlayableOffline
            CleanupStatus.ERRORS -> t.status == TrackStatus.UNRESOLVED || (t.lastError != null && !t.isPlayableOffline)
        }
        okPlatform && okStatus
    }
}

fun filterDownloadableTracks(
    tracks: List<TrackItem>,
    onlyBlocked: Boolean
): List<TrackItem> = tracks.filter { t ->
    !t.isPlayableOffline &&
        t.status != TrackStatus.HEALING &&
        t.status != TrackStatus.METADATA_UNKNOWN &&
        (!onlyBlocked || !t.originalAvailable)
}

fun formatTrackDownloadProgressText(
    stage: String,
    bytesRead: Long,
    totalBytes: Long,
    percent: Int?
): String = when (stage) {
    "Поиск" -> "Поиск источника…"
    "Подключение" -> "Подключение к серверу…"
    "Теги" -> "Проверка и запись тегов…"
    else -> {
        val mbRead = bytesRead / (1024.0 * 1024.0)
        val mbTotal = totalBytes / (1024.0 * 1024.0)
        when {
            percent != null && totalBytes > 0L ->
                String.format(Locale.US, "Скачивание %d%% • %.1f / %.1f МБ", percent, mbRead, mbTotal)
            percent != null && bytesRead > 0L ->
                String.format(Locale.US, "Скачивание %d%% • %.1f МБ", percent, mbRead)
            percent != null -> "Скачивание $percent%"
            bytesRead > 0L -> String.format(Locale.US, "Скачивание • %.1f МБ", mbRead)
            else -> "Подготовка загрузки…"
        }
    }
}

@Composable
fun BatchDownloadDialog(
    sourceTracks: List<TrackItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit
) {
    var onlyBlocked by remember { mutableStateOf(false) }
    val allEligible = remember(sourceTracks) { filterDownloadableTracks(sourceTracks, onlyBlocked = false) }
    val blockedEligible = remember(sourceTracks) { filterDownloadableTracks(sourceTracks, onlyBlocked = true) }
    val eligible = if (onlyBlocked) blockedEligible else allEligible
    val maxCount = eligible.size

    var countText by remember(maxCount) { mutableStateOf(maxCount.toString()) }
    val parsedCount = countText.toIntOrNull()?.coerceIn(1, maxCount.coerceAtLeast(1)) ?: maxCount
    val presets = remember(maxCount) {
        buildList {
            if (maxCount > 0) add(maxCount to "Все ($maxCount)")
            listOf(50, 100, 250).filter { it < maxCount }.forEach { add(it to "$it") }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Скачать треки") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Доступно к скачиванию в текущем списке: $maxCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (presets.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        presets.forEach { (value, label) ->
                            CompactGlassChip(
                                label = label,
                                selected = parsedCount == value,
                                onClick = { countText = value.toString() }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = countText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(5)
                        countText = digits
                    },
                    label = { Text("Сколько скачать (1–${maxCount.coerceAtLeast(1)})") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                if (blockedEligible.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onlyBlocked = !onlyBlocked }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = onlyBlocked, onCheckedChange = { onlyBlocked = it })
                        Text(
                            "Только заблокированные (${blockedEligible.size})",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Text(
                    "Треки ставятся в очередь по текущему порядку списка. Загрузка идёт в фоне, прогресс виден на каждой песне.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = maxCount > 0 && parsedCount > 0,
                onClick = {
                    val chosen = eligible.take(parsedCount).map { it.id }
                    onConfirm(chosen)
                }
            ) {
                Text("Скачать ($parsedCount)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun SelectiveCleanupDialog(
    allTracks: List<TrackItem>,
    currentViewTracks: List<TrackItem>,
    currentViewLabel: String,
    isCurrentViewSubset: Boolean,
    isAppOwnedFile: (String?) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (trackIds: List<String>, deleteFilesOnly: Boolean, pruneEmptyPlaylists: Boolean) -> Unit
) {
    var scope by remember {
        mutableStateOf(if (isCurrentViewSubset) CleanupScope.CURRENT_VIEW else CleanupScope.ALL_LIBRARY)
    }
    var selectedPlatform by remember { mutableStateOf<SourcePlatform?>(null) }
    var selectedStatus by remember { mutableStateOf(CleanupStatus.ALL) }
    var deleteFilesOnly by remember { mutableStateOf(false) }
    var pruneEmptyPlaylists by remember { mutableStateOf(true) }

    val scopeTracks = if (scope == CleanupScope.CURRENT_VIEW) currentViewTracks else allTracks
    val platformCounts = remember(scopeTracks) {
        scopeTracks.groupingBy { it.sourcePlatform }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
    }
    if (selectedPlatform != null && platformCounts.none { it.key == selectedPlatform }) {
        selectedPlatform = null
    }

    val matchedTracks = remember(allTracks, currentViewTracks, scope, selectedPlatform, selectedStatus) {
        filterTracksForCleanup(allTracks, currentViewTracks, scope, selectedPlatform, selectedStatus)
    }
    val appOwnedFileTracks = remember(matchedTracks) {
        matchedTracks.filter { isAppOwnedFile(it.localPath) }
    }
    if (deleteFilesOnly && appOwnedFileTracks.isEmpty()) {
        deleteFilesOnly = false
    }

    val effectiveCount = if (deleteFilesOnly) appOwnedFileTracks.size else matchedTracks.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Очистка медиатеки") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isCurrentViewSubset) {
                    Text("Область", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompactGlassChip(
                            label = "$currentViewLabel (${currentViewTracks.size})",
                            selected = scope == CleanupScope.CURRENT_VIEW,
                            onClick = { scope = CleanupScope.CURRENT_VIEW }
                        )
                        CompactGlassChip(
                            label = "Вся библиотека (${allTracks.size})",
                            selected = scope == CleanupScope.ALL_LIBRARY,
                            onClick = { scope = CleanupScope.ALL_LIBRARY }
                        )
                    }
                }

                Text("Источник", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompactGlassChip(
                        label = "Все (${scopeTracks.size})",
                        selected = selectedPlatform == null,
                        onClick = { selectedPlatform = null }
                    )
                    platformCounts.forEach { (platform, count) ->
                        CompactGlassChip(
                            label = "${sourcePlatformLabel(platform)} ($count)",
                            selected = selectedPlatform == platform,
                            onClick = { selectedPlatform = platform }
                        )
                    }
                }

                Text("Статус", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CleanupStatus.entries.forEach { st ->
                        CompactGlassChip(
                            label = st.label,
                            selected = selectedStatus == st,
                            onClick = { selectedStatus = st }
                        )
                    }
                }

                Text("Действие", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { deleteFilesOnly = false },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = !deleteFilesOnly, onClick = { deleteFilesOnly = false })
                    Column {
                        Text("Удалить треки и скачанные файлы", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Убирает треки из списка и освобождает память приложения",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                val canFilesOnly = appOwnedFileTracks.isNotEmpty()
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(enabled = canFilesOnly) { deleteFilesOnly = true },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = deleteFilesOnly, onClick = { if (canFilesOnly) deleteFilesOnly = true }, enabled = canFilesOnly)
                    Column {
                        Text(
                            "Только скачанные файлы (${appOwnedFileTracks.size})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (canFilesOnly) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Оставляет список песен как «Не скачано»",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (!deleteFilesOnly) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { pruneEmptyPlaylists = !pruneEmptyPlaylists },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = pruneEmptyPlaylists, onCheckedChange = { pruneEmptyPlaylists = it })
                        Text("Удалять опустевшие плейлисты", style = MaterialTheme.typography.bodySmall)
                    }
                }

                Text(
                    "Подходит треков: ${matchedTracks.size} • Скачано в памяти приложения: ${appOwnedFileTracks.size}\nВнешние файлы телефона не удаляются.",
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
                    val targetIds = (if (deleteFilesOnly) appOwnedFileTracks else matchedTracks).map { it.id }
                    onConfirm(targetIds, deleteFilesOnly, pruneEmptyPlaylists)
                }
            ) {
                Text(if (deleteFilesOnly) "Удалить файлы ($effectiveCount)" else "Удалить ($effectiveCount)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
