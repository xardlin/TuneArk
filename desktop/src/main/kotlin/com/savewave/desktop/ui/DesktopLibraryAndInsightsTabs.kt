package com.savewave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.mix.LibraryInsightsEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus
import com.savewave.desktop.healer.DesktopHealQueueState
import com.savewave.desktop.healer.DesktopTrackDownloadProgress
import java.io.File
import javax.swing.JFileChooser

internal fun chooseMusicFolderDialog(onFolderChosen: (File) -> Unit) {
    val chooser = JFileChooser().apply {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        dialogTitle = "Выберите папку с музыкой"
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        chooser.selectedFile?.let(onFolderChosen)
    }
}

@Composable
fun DesktopLibraryTab(
    db: AppDatabaseState,
    currentTrackId: String?,
    favoritesOnly: Boolean,
    selectedPlaylistId: String?,
    isImporting: Boolean,
    healQueueState: DesktopHealQueueState,
    trackProgressMap: Map<String, DesktopTrackDownloadProgress> = emptyMap(),
    searchFocusSignal: Int,
    onSearchFocusChanged: (Boolean) -> Unit,
    onSearchOnline: (String) -> Unit,
    onAutoLoginYandex: () -> Unit,
    onAutoLoginVk: () -> Unit,
    onClearPlaylistFilter: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenImport: () -> Unit,
    onGoToSyncTab: () -> Unit,
    onPlayQueue: (List<TrackItem>, Int) -> Unit,
    onHealTrack: (TrackItem) -> Unit,
    onHealAllMissing: (List<TrackItem>) -> Unit,
    onCancelHeal: () -> Unit,
    onToggleLike: (TrackItem) -> Unit,
    onRequestRenamePlaylist: (PlaylistEntry) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onClearFiltered: (trackIds: List<String>, deleteFilesOnly: Boolean, pruneEmptyPlaylists: Boolean) -> Unit = { _, _, _ -> },
    isAppOwnedPath: (String?) -> Boolean = { false },
    onAddTrackToPlaylist: (String, String) -> Unit
) {
    val pal = LocalDesktopPalette.current
    var query by remember { mutableStateOf("") }
    var offlineOnly by remember { mutableStateOf(false) }
    var playlistForMenuTrack by remember { mutableStateOf<String?>(null) }
    var showBatchDialog by remember { mutableStateOf(false) }
    var showCleanupDialog by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }

    LaunchedEffect(searchFocusSignal) {
        if (searchFocusSignal > 0) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val selectedPl = remember(db.playlists, selectedPlaylistId) {
        db.playlists.firstOrNull { it.id == selectedPlaylistId }
    }
    val effectivePlaylistId = if (favoritesOnly || selectedPl == null) null else selectedPl.id

    val filtered = remember(db.tracks, db.likedTrackKeys, query, effectivePlaylistId, favoritesOnly, offlineOnly) {
        val q = query.trim().lowercase()
        db.tracks.filter { tr ->
            val inPlaylist = effectivePlaylistId == null || tr.playlistId == effectivePlaylistId
            val inFavorites = !favoritesOnly || DailyMixEngine.trackKey(tr.artist, tr.title) in db.likedTrackKeys
            val inOffline = !offlineOnly || tr.isPlayableOffline
            val matchesQuery = q.isBlank() ||
                tr.title.lowercase().contains(q) ||
                tr.artist.lowercase().contains(q) ||
                (tr.albumName?.lowercase()?.contains(q) == true)
            inPlaylist && inFavorites && inOffline && matchesQuery
        }
    }

    val headerTitle = when {
        favoritesOnly -> "Любимые треки"
        selectedPl != null -> selectedPl.name
        else -> "Медиатека"
    }
    val offlineCount = filtered.count { it.isPlayableOffline }
    val missingTracks = remember(filtered) { filtered.filter { !it.isPlayableOffline } }

    DesktopGlassCard(modifier = Modifier.fillMaxSize(), contentPadding = 16.dp) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(headerTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Треков: ${filtered.size} • Доступно офлайн: $offlineCount" +
                            if (missingTracks.isNotEmpty()) " • Не скачано: ${missingTracks.size}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (missingTracks.isNotEmpty() && !healQueueState.isRunning) {
                    DesktopTooltip("Найти и скачать недостающие треки офлайн с тегами и обложками") {
                        OutlinedButton(
                            onClick = {
                                if (missingTracks.size > 20) showBatchDialog = true
                                else onHealAllMissing(missingTracks)
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Скачать (${missingTracks.size})", maxLines = 1)
                        }
                    }
                }
                if (db.tracks.isNotEmpty()) {
                    DesktopTooltip("Выборочная очистка по источнику (ЯМ, ВК, файлы)") {
                        OutlinedButton(onClick = { showCleanupDialog = true }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Очистить…", color = MaterialTheme.colorScheme.error, maxLines = 1)
                        }
                    }
                }
                if (selectedPl != null && !favoritesOnly) {
                    DesktopTooltip("Переименовать плейлист") {
                        OutlinedButton(onClick = { onRequestRenamePlaylist(selectedPl) }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Переименовать", maxLines = 1)
                        }
                    }
                    DesktopTooltip("Удалить плейлист и его треки из списка") {
                        OutlinedButton(onClick = { onDeletePlaylist(selectedPl.id); onClearPlaylistFilter() }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Удалить", color = MaterialTheme.colorScheme.error, maxLines = 1)
                        }
                    }
                }
                if (offlineCount > 0) {
                    val playable = filtered.filter { it.isPlayableOffline }
                    DesktopTooltip("Воспроизвести офлайн-треки из текущего списка") {
                        Button(onClick = { onPlayQueue(playable, 0) }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Слушать", maxLines = 1)
                        }
                    }
                }
            }

            if (healQueueState.isRunning) {
                val progress = if (healQueueState.total > 0) {
                    (healQueueState.completed.toFloat() / healQueueState.total.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Audio Healer: ${healQueueState.completed} / ${healQueueState.total} (ок: ${healQueueState.succeeded}, ошибок: ${healQueueState.failed})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                healQueueState.activeTrackLabel.ifBlank { healQueueState.currentStage },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = onCancelHeal) {
                            Text("Остановить", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск треков, артистов… (Ctrl+F)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            DesktopTooltip("Очистить поиск") {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Очистить")
                                }
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(searchFocusRequester)
                        .onFocusChanged { onSearchFocusChanged(it.isFocused) }
                )
                FilterChip(selected = !offlineOnly, onClick = { offlineOnly = false }, label = { Text("Все", maxLines = 1) })
                FilterChip(selected = offlineOnly, onClick = { offlineOnly = true }, label = { Text("Офлайн", maxLines = 1) })
                if (query.isNotBlank()) {
                    DesktopTooltip("Найти этот трек в интернете (ЯМ, SoundCloud, YouTube, Deezer)") {
                        Button(onClick = { onSearchOnline(query) }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("В интернете", maxLines = 1)
                        }
                    }
                }
            }

            if (filtered.isEmpty() && db.tracks.isEmpty() && !favoritesOnly && selectedPl == null && query.isBlank()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(listOf(pal.glow1.copy(alpha = 0.30f), pal.glow2.copy(alpha = 0.28f)))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Добро пожаловать в TuneArk", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Перенесите музыку из Яндекс Музыки, ВК, Spotify, перетащите папки в окно или синхронизируйтесь с телефоном.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(enabled = !isImporting, onClick = onAutoLoginYandex, shape = RoundedCornerShape(12.dp)) {
                            Text("Войти в Яндекс Музыку")
                        }
                        Button(enabled = !isImporting, onClick = onAutoLoginVk, shape = RoundedCornerShape(12.dp)) {
                            Text("Войти во ВКонтакте")
                        }
                        OutlinedButton(onClick = { onSearchOnline("") }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Поиск песен онлайн")
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OnboardingActionCard(
                            title = "Перенести из ЯМ / ВК",
                            subtitle = "Яндекс Музыка (ссылки и лайки), ВК, Spotify, YouTube, M3U/CUE",
                            icon = Icons.Default.CloudDownload,
                            enabled = !isImporting,
                            onClick = onOpenImport,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        OnboardingActionCard(
                            title = "Открыть или перетащить",
                            subtitle = "Папка с MP3, FLAC, M4A, Opus — или перетащите файлы в окно",
                            icon = Icons.Default.FolderOpen,
                            enabled = !isImporting,
                            onClick = onPickFolder,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        OnboardingActionCard(
                            title = "Перенос с телефона",
                            subtitle = "Wi-Fi LAN Sync или E2EE Облако (для закрытых треков ВК и ЯМ)",
                            icon = Icons.Default.CloudSync,
                            enabled = true,
                            onClick = onGoToSyncTab,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                }
            } else if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (favoritesOnly) "В любимых пока пусто" else "В локальной библиотеке ничего не найдено",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    if (query.isNotBlank()) {
                        Button(
                            onClick = { onSearchOnline(query) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Искать «${query.trim()}» в интернете (ЯМ, SoundCloud, YouTube)")
                        }
                    } else {
                        Text(
                            "Измените фильтр или добавьте треки кнопками в левой панели.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(filtered, key = { _, t -> t.id }) { idx, tr ->
                        val active = tr.id == currentTrackId
                        val liked = DailyMixEngine.trackKey(tr.artist, tr.title) in db.likedTrackKeys
                        val isHealing = tr.status == TrackStatus.HEALING || tr.id in healQueueState.activeTrackIds
                        val rowBg = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(rowBg)
                                .clickable {
                                    if (tr.isPlayableOffline) onPlayQueue(filtered, idx)
                                    else if (!isHealing) onHealTrack(tr)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(modifier = Modifier.width(26.dp), contentAlignment = Alignment.Center) {
                                if (active) {
                                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                } else {
                                    Text("${idx + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    tr.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                val dlProg = if (isHealing) trackProgressMap[tr.id] else null
                                Text(
                                    buildString {
                                        append(tr.artist)
                                        tr.albumName?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                                        if (dlProg != null) {
                                            append(" • ")
                                            append(formatDesktopTrackProgressText(dlProg))
                                        } else if (isHealing) {
                                            append(" • Подготовка загрузки…")
                                        } else if (!tr.isPlayableOffline && !tr.lastError.isNullOrBlank()) {
                                            append(" • ${tr.lastError}")
                                        }
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        isHealing -> MaterialTheme.colorScheme.primary
                                        tr.status == TrackStatus.UNRESOLVED -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                if (isHealing) {
                                    val frac = dlProg?.resolvedFraction
                                    Spacer(Modifier.height(3.dp))
                                    if (frac != null) {
                                        LinearProgressIndicator(
                                            progress = { frac },
                                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                                        )
                                    }
                                }
                            }
                            if (tr.isPlayableOffline) {
                                tr.localExt?.takeIf { it.isNotBlank() }?.let { ext ->
                                    Text(
                                        ext.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            } else if (isHealing) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                DesktopTooltip("Скачать / восстановить трек офлайн") {
                                    IconButton(onClick = { onHealTrack(tr) }, modifier = Modifier.size(32.dp)) {
                                        Icon(
                                            Icons.Default.Download,
                                            contentDescription = "Скачать офлайн",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            if (tr.durationSec > 0L) {
                                Text(
                                    fmtMs(tr.durationSec * 1000L),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                DesktopTooltip("Добавить в плейлист или удалить") {
                                    IconButton(onClick = { playlistForMenuTrack = tr.id }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "В плейлист", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    }
                                }
                                DropdownMenu(
                                    expanded = playlistForMenuTrack == tr.id,
                                    onDismissRequest = { playlistForMenuTrack = null }
                                ) {
                                    if (!tr.isPlayableOffline && !isHealing) {
                                        DropdownMenuItem(
                                            text = { Text("Скачать / восстановить офлайн") },
                                            onClick = {
                                                playlistForMenuTrack = null
                                                onHealTrack(tr)
                                            }
                                        )
                                    }
                                    db.playlists.filter { it.id != tr.playlistId }.forEach { pl ->
                                        DropdownMenuItem(
                                            text = { Text("Копировать в «${pl.name}»") },
                                            onClick = {
                                                playlistForMenuTrack = null
                                                onAddTrackToPlaylist(tr.id, pl.id)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Удалить трек", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            playlistForMenuTrack = null
                                            onRemoveTrack(tr.id)
                                        }
                                    )
                                }
                            }
                            DesktopTooltip(if (liked) "Убрать из любимых" else "Добавить в любимые") {
                                IconButton(onClick = { onToggleLike(tr) }, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Нравится",
                                        tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBatchDialog) {
        DesktopBatchDownloadDialog(
            missingTracks = missingTracks,
            onDismiss = { showBatchDialog = false },
            onConfirm = { chosen ->
                showBatchDialog = false
                onHealAllMissing(chosen)
            }
        )
    }

    if (showCleanupDialog) {
        DesktopSelectiveCleanupDialog(
            allTracks = db.tracks,
            currentViewTracks = filtered,
            currentViewLabel = headerTitle,
            isSubset = filtered.size < db.tracks.size,
            isAppOwnedPath = isAppOwnedPath,
            onDismiss = { showCleanupDialog = false },
            onConfirm = { ids, filesOnly, pruneEmpty ->
                showCleanupDialog = false
                onClearFiltered(ids, filesOnly, pruneEmpty)
            }
        )
    }
}

@Composable
private fun OnboardingActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pal = LocalDesktopPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .border(0.8.dp, pal.cardBorder, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun DesktopInsightsTab(db: AppDatabaseState) {
    val insights = remember(db) { LibraryInsightsEngine.buildStats(db) }
    val maxPlays = (insights.topArtists.maxOfOrNull { it.plays } ?: 1).coerceAtLeast(1)
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightMetricCard("Всего треков", "${insights.totalTracks}", "офлайн: ${insights.offlineTracks}", Modifier.weight(1f))
            InsightMetricCard("Плейлистов", "${db.playlists.size}", "любимых: ${insights.likedTracks}", Modifier.weight(1f))
            InsightMetricCard("Прослушиваний", "${insights.totalPlays}", "${insights.totalListenedMs / 60_000L} мин", Modifier.weight(1f))
        }
        DesktopGlassCard(modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = 16.dp) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Топ исполнителей", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (insights.topArtists.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            "Статистика появится после первых прослушиваний.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    insights.topArtists.take(10).forEach { row ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(row.artist, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("${row.plays} просл. • ${row.trackCount} тр.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LinearProgressIndicator(
                                progress = { (row.plays.toFloat() / maxPlays.toFloat()).coerceIn(0.05f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InsightMetricCard(title: String, value: String, subtitle: String, modifier: Modifier = Modifier) {
    DesktopGlassCard(modifier = modifier, contentPadding = 14.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
