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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    onClearPlaylistFilter: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenImport: () -> Unit,
    onGoToSyncTab: () -> Unit,
    onPlayQueue: (List<TrackItem>, Int) -> Unit,
    onToggleLike: (TrackItem) -> Unit,
    onRequestRenamePlaylist: (PlaylistEntry) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onAddTrackToPlaylist: (String, String) -> Unit
) {
    val pal = LocalDesktopPalette.current
    var query by remember { mutableStateOf("") }
    var offlineOnly by remember { mutableStateOf(false) }
    var playlistForMenuTrack by remember { mutableStateOf<String?>(null) }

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
                        "Треков: ${filtered.size} • Доступно офлайн: $offlineCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (selectedPl != null && !favoritesOnly) {
                    OutlinedButton(onClick = { onRequestRenamePlaylist(selectedPl) }, shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Переименовать", maxLines = 1)
                    }
                    OutlinedButton(onClick = { onDeletePlaylist(selectedPl.id); onClearPlaylistFilter() }, shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Удалить", color = MaterialTheme.colorScheme.error, maxLines = 1)
                    }
                }
                if (filtered.isNotEmpty()) {
                    Button(onClick = { onPlayQueue(filtered, 0) }, shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Слушать", maxLines = 1)
                    }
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
                    placeholder = { Text("Поиск по трекам, исполнителям, альбомам…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Очистить")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
                FilterChip(selected = !offlineOnly, onClick = { offlineOnly = false }, label = { Text("Все", maxLines = 1) })
                FilterChip(selected = offlineOnly, onClick = { offlineOnly = true }, label = { Text("Офлайн", maxLines = 1) })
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
                        "Выберите, как наполнить медиатеку — с компьютера, по ссылке или с телефона по Wi-Fi.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OnboardingActionCard(
                            title = "Открыть папку",
                            subtitle = "Сканировать MP3, FLAC, M4A, Opus",
                            icon = Icons.Default.FolderOpen,
                            enabled = !isImporting,
                            onClick = onPickFolder,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        OnboardingActionCard(
                            title = "Ссылка или M3U",
                            subtitle = "ЯМ, ВК, Spotify, YouTube, CUE",
                            icon = Icons.Default.CloudDownload,
                            enabled = !isImporting,
                            onClick = onOpenImport,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        OnboardingActionCard(
                            title = "Перенос с телефона",
                            subtitle = "Быстрый Wi-Fi LAN Sync",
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
                        if (favoritesOnly) "В любимых пока пусто" else "Треки не найдены",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Измените поисковый запрос или добавьте треки кнопками в левой панели.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(filtered, key = { _, t -> t.id }) { idx, tr ->
                        val active = tr.id == currentTrackId
                        val liked = DailyMixEngine.trackKey(tr.artist, tr.title) in db.likedTrackKeys
                        val rowBg = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(rowBg)
                                .clickable { onPlayQueue(filtered, idx) }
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
                                Text(
                                    buildString {
                                        append(tr.artist)
                                        tr.albumName?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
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
                            if (tr.durationSec > 0L) {
                                Text(
                                    fmtMs(tr.durationSec * 1000L),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                IconButton(onClick = { playlistForMenuTrack = tr.id }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "В плейлист", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(
                                    expanded = playlistForMenuTrack == tr.id,
                                    onDismissRequest = { playlistForMenuTrack = null }
                                ) {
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
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
