package com.savewave.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.mix.LibraryInsightsEngine
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.TrackItem
import java.io.File
import javax.swing.JFileChooser

@Composable
fun DesktopLibraryTab(
    db: AppDatabaseState,
    currentTrackId: String?,
    onScanFolder: (File) -> Unit,
    onPlayQueue: (List<TrackItem>, Int) -> Unit,
    onToggleLike: (TrackItem) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onRenamePlaylist: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onAddTrackToPlaylist: (String, String) -> Unit,
    isImporting: Boolean,
    onImportUrl: (String) -> Unit,
    onImportPlaylistFile: (File) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var playlistToRename by remember { mutableStateOf<com.savewave.app.model.PlaylistEntry?>(null) }
    var playlistForMenuTrack by remember { mutableStateOf<String?>(null) }
    val selectedPl = remember(db.playlists, selectedPlaylistId) { db.playlists.firstOrNull { it.id == selectedPlaylistId } }
    if (selectedPlaylistId != null && selectedPl == null) selectedPlaylistId = null

    val filtered = remember(db.tracks, query, selectedPlaylistId) {
        val q = query.trim().lowercase()
        db.tracks.filter { tr ->
            (selectedPlaylistId == null || tr.playlistId == selectedPlaylistId) && (
                q.isBlank() ||
                    tr.title.lowercase().contains(q) ||
                    tr.artist.lowercase().contains(q) ||
                    (tr.albumName?.lowercase()?.contains(q) == true)
                )
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Поиск по библиотеке (${filtered.size})") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { showCreatePlaylist = true }, shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text(" Плейлист")
                    }
                    OutlinedButton(enabled = !isImporting, onClick = { showImportDialog = true }, shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Text(if (isImporting) " Импорт…" else " Ссылка/M3U")
                    }
                    Button(
                        onClick = {
                            val chooser = JFileChooser().apply {
                                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                                dialogTitle = "Выберите папку с музыкой"
                            }
                            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                chooser.selectedFile?.let(onScanFolder)
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Text("  Папка")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = selectedPlaylistId == null,
                        onClick = { selectedPlaylistId = null },
                        label = { Text("Все (${db.tracks.size})") }
                    )
                    db.playlists.forEach { pl ->
                        FilterChip(
                            selected = selectedPlaylistId == pl.id,
                            onClick = { selectedPlaylistId = pl.id },
                            label = { Text(pl.name) }
                        )
                    }
                }
                if (selectedPl != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Плейлист: ${selectedPl.name}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { playlistToRename = selectedPl }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.Edit, contentDescription = null)
                            Text(" Переименовать")
                        }
                        OutlinedButton(onClick = { onDeletePlaylist(selectedPl.id); selectedPlaylistId = null }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text(" Удалить", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        DesktopGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Нет треков", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Выберите локальную папку с аудиофайлами или примите библиотеку по LAN Sync.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(filtered, key = { _, t -> t.id }) { idx, tr ->
                        val active = tr.id == currentTrackId
                        val liked = DailyMixEngine.trackKey(tr.artist, tr.title) in db.likedTrackKeys
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlayQueue(filtered, idx) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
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
                                        tr.localExt?.let { append(" • ${it.uppercase()}") }
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                IconButton(onClick = { playlistForMenuTrack = tr.id }) {
                                    Icon(Icons.Default.DriveFileMove, contentDescription = "В плейлист", tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            IconButton(onClick = { onToggleLike(tr) }) {
                                Icon(
                                    if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    contentDescription = "Нравится",
                                    tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylist = false },
            title = { Text("Новый плейлист") },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Название") }, singleLine = true) },
            confirmButton = {
                Button(enabled = newName.isNotBlank(), onClick = { onCreatePlaylist(newName); showCreatePlaylist = false }) { Text("Создать") }
            },
            dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Отмена") } }
        )
    }

    playlistToRename?.let { targetPl ->
        var editName by remember(targetPl.id) { mutableStateOf(targetPl.name) }
        AlertDialog(
            onDismissRequest = { playlistToRename = null },
            title = { Text("Переименовать плейлист") },
            text = { OutlinedTextField(value = editName, onValueChange = { editName = it }, label = { Text("Название") }, singleLine = true) },
            confirmButton = {
                Button(enabled = editName.isNotBlank(), onClick = { onRenamePlaylist(targetPl.id, editName); playlistToRename = null }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { playlistToRename = null }) { Text("Отмена") } }
        )
    }

    if (showImportDialog) {
        var linkText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Импорт плейлиста или трека") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Вставьте ссылку ЯМ, ВК, Spotify, Deezer, YouTube, SoundCloud, Bandcamp или выберите файл M3U/M3U8/CUE.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = linkText,
                        onValueChange = { linkText = it },
                        label = { Text("HTTPS-ссылка") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            val chooser = JFileChooser().apply { dialogTitle = "Выберите M3U / M3U8 / CUE файл" }
                            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                showImportDialog = false
                                chooser.selectedFile?.let(onImportPlaylistFile)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Выбрать файл (.m3u / .m3u8 / .cue)") }
                }
            },
            confirmButton = {
                Button(
                    enabled = linkText.isNotBlank(),
                    onClick = {
                        val u = linkText
                        showImportDialog = false
                        onImportUrl(u)
                    }
                ) { Text("Импортировать") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("Отмена") } }
        )
    }
}

@Composable
fun DesktopInsightsTab(db: AppDatabaseState) {
    val insights = remember(db) { LibraryInsightsEngine.buildStats(db) }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DesktopGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Аналитика медиатеки", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Всего треков: ${insights.totalTracks} • Оффлайн: ${insights.offlineTracks} • Прослушиваний: ${insights.totalPlays}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Плейлистов: ${db.playlists.size} • Лайков: ${insights.likedTracks} • Время: ${insights.totalListenedMs / 60_000L} мин",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        DesktopGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Топ исполнителей", style = MaterialTheme.typography.titleMedium)
                if (insights.topArtists.isEmpty()) {
                    Text(
                        "Статистика появится после прослушивания треков.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    insights.topArtists.take(10).forEach { row ->
                        Text("${row.artist} — ${row.plays} просл. (${row.trackCount} тр.)", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
