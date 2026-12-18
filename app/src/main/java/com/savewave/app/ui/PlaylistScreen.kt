package com.savewave.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.savewave.app.data.TrackStore
import com.savewave.app.healer.HealWorker
import com.savewave.app.healer.TrackMatcher
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.mix.LibraryInsightsEngine
import com.savewave.app.model.LibraryGrouping
import com.savewave.app.model.LibrarySort
import com.savewave.app.model.SmartPlaylistKind
import com.savewave.app.model.TrackFilter
import com.savewave.app.model.TrackItem
import com.savewave.app.model.TrackStatus

@Composable
fun PlaylistsTab(
    viewModel: SaveWaveViewModel,
    onOpenImport: () -> Unit = {}
) {
    val db by viewModel.dbState.collectAsState()
    val selectedId by viewModel.selectedPlaylistId.collectAsState()
    val grouping by viewModel.libraryGrouping.collectAsState()
    val selectedFolder by viewModel.selectedFolder.collectAsState()
    val selectedArtist by viewModel.selectedArtist.collectAsState()
    val selectedSmartKind by viewModel.selectedSmartKind.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val statusFilter by viewModel.statusFilter.collectAsState()
    val selectedTrackIds by viewModel.selectedTrackIds.collectAsState()
    val batchStatus by viewModel.batchStatus.collectAsState()
    val trackDownloadProgress by viewModel.trackDownloadProgress.collectAsState()
    val activeCoverBitmap by viewModel.coverBitmap.collectAsState()
    val artworkRevision by viewModel.artworkRevision.collectAsState()
    val isGeneratingMix by viewModel.isGeneratingMix.collectAsState()
    val duplicateGroups by viewModel.duplicateGroups.collectAsState()

    val playlistTracks = remember(db.tracks, selectedId, grouping, selectedFolder, selectedArtist, selectedSmartKind) {
        when (grouping) {
            LibraryGrouping.DAILY_MIX -> emptyList()
            LibraryGrouping.SMART -> LibraryInsightsEngine.filterSmartPlaylist(db.tracks, selectedSmartKind)
            LibraryGrouping.ALL_TRACKS -> db.tracks
            LibraryGrouping.PLAYLISTS -> db.tracks.filter { selectedId == null || it.playlistId == selectedId }
            LibraryGrouping.FOLDERS -> db.tracks.filter {
                selectedFolder == null || (it.folderName ?: "Без папки") == selectedFolder
            }
            LibraryGrouping.ARTISTS -> db.tracks.filter {
                selectedArtist == null || it.artist == selectedArtist
            }
        }
    }
    val trackCountsByPlaylist = remember(db.tracks) { db.tracks.groupingBy { it.playlistId }.eachCount() }
    val statusCounts = remember(playlistTracks) {
        var ready = 0
        var blocked = 0
        var confirm = 0
        var healing = 0
        var error = 0
        var notDl = 0
        for (t in playlistTracks) {
            if (t.isPlayableOffline) ready++
            else if (t.status != TrackStatus.HEALING) notDl++
            if (!t.originalAvailable) blocked++
            when (t.status) {
                TrackStatus.NEEDS_CONFIRMATION -> confirm++
                TrackStatus.HEALING -> healing++
                TrackStatus.UNRESOLVED -> error++
                else -> Unit
            }
        }
        intArrayOf(ready, blocked, confirm, healing, error, notDl)
    }
    val readyCount = statusCounts[0]
    val blockedCount = statusCounts[1]
    val confirmCount = statusCounts[2]
    val healingCount = statusCounts[3]
    val errorCount = statusCounts[4]
    val notDownloadedCount = statusCounts[5]

    val normalizedSearchIndex = remember(playlistTracks) {
        playlistTracks.associate { t ->
            t.id to "${t.artist.lowercase()} ${t.title.lowercase()} ${t.albumName?.lowercase().orEmpty()} ${TrackMatcher.normalize("${t.artist} ${t.title}")}"
        }
    }
    val normQuery = remember(searchQuery) { TrackMatcher.normalize(searchQuery) }
    val filteredTracks = remember(playlistTracks, normalizedSearchIndex, statusFilter, normQuery, searchQuery, db.offlineOnly, db.librarySort, db.librarySortAscending) {
        val rawLower = searchQuery.trim().lowercase()
        val matched = playlistTracks.filter { t ->
            if (db.offlineOnly && !t.isPlayableOffline) return@filter false
            val okFilter = when (statusFilter) {
                TrackFilter.ALL -> true
                TrackFilter.NOT_DOWNLOADED -> !t.isPlayableOffline && t.status != TrackStatus.HEALING
                TrackFilter.READY_OFFLINE -> t.isPlayableOffline
                TrackFilter.BLOCKED -> !t.originalAvailable
                TrackFilter.ERRORS -> t.status == TrackStatus.UNRESOLVED
                TrackFilter.NEEDS_CONFIRMATION -> t.status == TrackStatus.NEEDS_CONFIRMATION
            }
            if (!okFilter) return@filter false
            if (rawLower.isBlank()) return@filter true
            val hay = normalizedSearchIndex[t.id].orEmpty()
            hay.contains(rawLower) || (normQuery.isNotBlank() && hay.contains(normQuery))
        }
        TrackStore.sortTracks(matched, db.librarySort, db.librarySortAscending)
    }

    var showClearDialog by remember { mutableStateOf(false) }
    var showBatchDownloadDialog by remember { mutableStateOf(false) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showCustomThemeDialog by remember { mutableStateOf(false) }
    var showGroupingMenu by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var pendingGroupByFoldersScan by remember { mutableStateOf(false) }
    var pendingAssignIds by remember { mutableStateOf<List<String>?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<List<String>?>(null) }
    var pendingDeleteLabel by remember { mutableStateOf("") }
    var editingTrack by remember { mutableStateOf<TrackItem?>(null) }
    var pendingBatchEditIds by remember { mutableStateOf<List<String>?>(null) }
    var showStatsDialog by remember { mutableStateOf(false) }

    val ctx = LocalContext.current
    val audioPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val localAudioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.scanLocalAudioLibrary(groupByFolders = pendingGroupByFoldersScan)
    }
    val customBgPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.setCustomBackground(uri)
    }
    val triggerScan: (Boolean) -> Unit = { byFolders ->
        pendingGroupByFoldersScan = byFolders
        if (ContextCompat.checkSelfPermission(ctx, audioPerm) == PackageManager.PERMISSION_GRANTED) {
            viewModel.scanLocalAudioLibrary(groupByFolders = byFolders)
        } else {
            localAudioPermLauncher.launch(audioPerm)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.reconcileDownloads()
    }

    if (pendingDeleteIds != null) {
        val ids = pendingDeleteIds!!
        val hasDownloaded = ids.any { id -> db.tracks.firstOrNull { it.id == id }?.isPlayableOffline == true }
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = { Text(if (ids.size == 1) "Удаление трека" else "Удаление треков (${ids.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (ids.size == 1) "Трек: «$pendingDeleteLabel»"
                        else "Выбрано треков: ${ids.size}"
                    )
                    if (hasDownloaded) {
                        Text(
                            "Можно удалить только скачанный аудиофайл (трек вернётся в «Не скачаны»), либо удалить запись из списка.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                pendingDeleteIds = null
                                viewModel.deleteDownloadedFiles(ids)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Удалить файл (вернуть в «Не скачаны»)") }
                    }
                    OutlinedButton(
                        onClick = {
                            pendingDeleteIds = null
                            viewModel.deleteTracks(ids)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Удалить из списка навсегда", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { pendingDeleteIds = null }) { Text("Отмена") }
            }
        )
    }

    if (showClearDialog) {
        val currentViewLabel = when (grouping) {
            LibraryGrouping.PLAYLISTS -> db.playlists.firstOrNull { it.id == selectedId }?.name ?: "Текущий список"
            LibraryGrouping.FOLDERS -> selectedFolder ?: "Папка"
            LibraryGrouping.ARTISTS -> selectedArtist ?: "Исполнитель"
            LibraryGrouping.SMART -> selectedSmartKind.label
            else -> "Текущий список"
        }
        val isSubset = playlistTracks.size < db.tracks.size
        SelectiveCleanupDialog(
            allTracks = db.tracks,
            currentViewTracks = playlistTracks,
            currentViewLabel = currentViewLabel,
            isCurrentViewSubset = isSubset,
            isAppOwnedFile = { path -> viewModel.isAppOwnedAudioPath(path) },
            onDismiss = { showClearDialog = false },
            onConfirm = { targetIds, deleteFilesOnly, pruneEmptyPlaylists ->
                showClearDialog = false
                viewModel.clearFilteredTracks(targetIds, deleteFilesOnly, pruneEmptyPlaylists)
            }
        )
    }

    val batchDownloadPool = remember(filteredTracks, playlistTracks, db.librarySort, db.librarySortAscending) {
        val visibleEligible = filterDownloadableTracks(filteredTracks, onlyBlocked = false)
        if (visibleEligible.isNotEmpty()) filteredTracks
        else TrackStore.sortTracks(playlistTracks, db.librarySort, db.librarySortAscending)
    }
    if (showBatchDownloadDialog) {
        BatchDownloadDialog(
            sourceTracks = batchDownloadPool,
            onDismiss = { showBatchDownloadDialog = false },
            onConfirm = { chosenIds ->
                showBatchDownloadDialog = false
                viewModel.enqueueDownloadBatch(chosenIds, selectedId)
            }
        )
    }

    val fallbackArtTrack = remember(filteredTracks, db.dailyMix.items, db.customBgPath) {
        if (!db.customBgPath.isNullOrBlank()) null to null
        else {
            val libWithArt = filteredTracks.firstOrNull { !it.localPath.isNullOrBlank() || !it.coverUrl.isNullOrBlank() }
            val mixCover = db.dailyMix.items.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
            (libWithArt?.localPath to (libWithArt?.coverUrl ?: mixCover))
        }
    }
    var fallbackBitmap by remember(fallbackArtTrack, db.customBgPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(fallbackArtTrack, db.customBgPath) {
        val (lp, cu) = fallbackArtTrack
        fallbackBitmap = if (db.customBgPath.isNullOrBlank() && (!lp.isNullOrBlank() || !cu.isNullOrBlank())) {
            viewModel.loadArtworkBitmapForUi(lp, cu, maxPx = 256)
        } else null
    }
    val backdropBitmap = if (db.customBgPath.isNullOrBlank()) {
        activeCoverBitmap?.takeIf { !it.isRecycled } ?: fallbackBitmap?.takeIf { !it.isRecycled }
    } else null
    val pal = LocalLiquidPalette.current

    Box(modifier = Modifier.fillMaxSize()) {
        if (backdropBitmap != null) {
            val artMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Modifier.fillMaxSize().blur(26.dp).alpha(if (pal.isLight) 0.16f else 0.28f)
            } else {
                Modifier.fillMaxSize().alpha(if (pal.isLight) 0.12f else 0.20f)
            }
            Image(
                bitmap = backdropBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = artMod
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                pal.backdrop.first().copy(alpha = 0.42f),
                                pal.backdrop[1].copy(alpha = 0.72f),
                                pal.backdrop.last().copy(alpha = 0.90f)
                            )
                        )
                    )
            )
        }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
        if (db.playlists.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 20.dp)) {
                Text(
                    "Пока нет плейлистов. Импортируйте из ВК/ЯМ или просканируйте музыку на телефоне.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { triggerScan(false) }, modifier = Modifier.weight(1f)) {
                        Text("С телефона")
                    }
                    OutlinedButton(onClick = { triggerScan(true) }, modifier = Modifier.weight(1f)) {
                        Text("По папкам")
                    }
                }
                OutlinedButton(onClick = { showCreatePlaylistDialog = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("+ Создать плейлист")
                }
            }
            if (showCreatePlaylistDialog) {
                CreatePlaylistDialog(
                    onDismiss = { showCreatePlaylistDialog = false },
                    onCreate = { name -> showCreatePlaylistDialog = false; viewModel.createUserPlaylist(name) }
                )
            }
        } else {

        Row(
            modifier = Modifier.fillMaxWidth().height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(modifier = Modifier.weight(1f, fill = false)) {
                val grpIcon = when (grouping) {
                    LibraryGrouping.DAILY_MIX -> Icons.Default.AutoAwesome
                    LibraryGrouping.SMART -> Icons.Default.AutoAwesome
                    LibraryGrouping.PLAYLISTS -> Icons.AutoMirrored.Filled.QueueMusic
                    LibraryGrouping.FOLDERS -> Icons.Default.Folder
                    LibraryGrouping.ARTISTS -> Icons.Default.Person
                    LibraryGrouping.ALL_TRACKS -> Icons.Default.LibraryMusic
                }
                CompactGlassChip(
                    label = grouping.label,
                    selected = true,
                    onClick = { showGroupingMenu = true },
                    leadingIcon = grpIcon,
                    trailingIcon = Icons.Default.ArrowDropDown
                )
                DropdownMenu(expanded = showGroupingMenu, onDismissRequest = { showGroupingMenu = false }) {
                    LibraryGrouping.entries.forEach { g ->
                        val gIcon = when (g) {
                            LibraryGrouping.DAILY_MIX -> Icons.Default.AutoAwesome
                            LibraryGrouping.SMART -> Icons.Default.AutoAwesome
                            LibraryGrouping.PLAYLISTS -> Icons.AutoMirrored.Filled.QueueMusic
                            LibraryGrouping.FOLDERS -> Icons.Default.Folder
                            LibraryGrouping.ARTISTS -> Icons.Default.Person
                            LibraryGrouping.ALL_TRACKS -> Icons.Default.LibraryMusic
                        }
                        DropdownMenuItem(
                            text = { Text(g.label) },
                            leadingIcon = { Icon(gIcon, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = if (grouping == g) ({ Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }) else null,
                            onClick = {
                                showGroupingMenu = false
                                viewModel.setLibraryGrouping(g)
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            CompactGlassIcon(
                icon = Icons.Default.CloudDownload,
                contentDescription = "Импорт ЯМ / ВК",
                onClick = onOpenImport
            )
            CompactGlassIcon(
                icon = Icons.Default.Search,
                contentDescription = "Поиск",
                active = showSearchBar || searchQuery.isNotEmpty(),
                onClick = {
                    if (showSearchBar && searchQuery.isNotEmpty()) viewModel.setSearchQuery("")
                    showSearchBar = !showSearchBar
                }
            )
            Box {
                CompactGlassIcon(
                    icon = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = "Сортировка",
                    active = db.librarySort != LibrarySort.RECENT || db.librarySortAscending,
                    onClick = { showSortMenu = true }
                )
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    LibrarySort.entries.forEach { s ->
                        val active = db.librarySort == s
                        val arrow = if (active) (if (db.librarySortAscending) " ↑" else " ↓") else ""
                        DropdownMenuItem(
                            text = { Text("${s.label}$arrow") },
                            trailingIcon = if (active) ({ Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }) else null,
                            onClick = {
                                showSortMenu = false
                                viewModel.setLibrarySort(s)
                            }
                        )
                    }
                }
            }
            CompactGlassIcon(
                icon = Icons.Default.Add,
                contentDescription = "Создать плейлист",
                onClick = { showCreatePlaylistDialog = true }
            )
            Box {
                CompactGlassIcon(
                    icon = Icons.Default.MoreVert,
                    contentDescription = "Действия",
                    onClick = { showMoreMenu = true }
                )
                DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Импорт из ЯМ / ВК / ссылки…") },
                        leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = { showMoreMenu = false; onOpenImport() }
                    )
                    DropdownMenuItem(
                        text = { Text("Сканировать телефон") },
                        onClick = { showMoreMenu = false; triggerScan(false) }
                    )
                    DropdownMenuItem(
                        text = { Text("Импорт по папкам") },
                        onClick = { showMoreMenu = false; triggerScan(true) }
                    )
                    if (selectedId != null && grouping == LibraryGrouping.PLAYLISTS) {
                        DropdownMenuItem(
                            text = { Text("Обновить плейлист") },
                            onClick = { showMoreMenu = false; viewModel.syncPlaylistByUrl(selectedId!!) }
                        )
                    }
                    if (errorCount > 0) {
                        DropdownMenuItem(
                            text = { Text("Повторить сетевые ошибки") },
                            onClick = { showMoreMenu = false; viewModel.retryNetworkErrorsOnly(selectedId) }
                        )
                    }
                    if (readyCount > 0) {
                        DropdownMenuItem(
                            text = { Text("Докачать обложки и тексты") },
                            onClick = { showMoreMenu = false; viewModel.enrichMissingArtworkAndLyrics(selectedId) }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Убрать дубли (метаданные)") },
                        onClick = { showMoreMenu = false; viewModel.dedupeLibrary(selectedId) }
                    )
                    DropdownMenuItem(
                        text = { Text("Найти аудиодубликаты (по звуку)") },
                        onClick = { showMoreMenu = false; viewModel.findAndMergeAudioDuplicates(selectedId) }
                    )
                    DropdownMenuItem(
                        text = { Text("Автотеги неизвестных (Shazam)") },
                        onClick = { showMoreMenu = false; viewModel.autoTagUnknownTracksWithShazam(selectedId) }
                    )
                    DropdownMenuItem(
                        text = { Text("Статистика / Итоги года") },
                        onClick = { showMoreMenu = false; showStatsDialog = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Выбрать видимые (${filteredTracks.size})") },
                        onClick = { showMoreMenu = false; viewModel.selectTracks(filteredTracks.map { it.id }) }
                    )
                    DropdownMenuItem(
                        text = { Text("Тема оформления…") },
                        leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = { showMoreMenu = false; showThemeDialog = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Очистить список…", color = MaterialTheme.colorScheme.error) },
                        onClick = { showMoreMenu = false; showClearDialog = true }
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        if (grouping == LibraryGrouping.PLAYLISTS) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CompactGlassChip(
                    label = "Плейлист дня",
                    selected = false,
                    leadingIcon = Icons.Default.AutoAwesome,
                    onClick = { viewModel.setLibraryGrouping(LibraryGrouping.DAILY_MIX) }
                )
                if (db.playlists.size > 1) {
                    CompactGlassChip(
                        label = "Все плейлисты (${db.tracks.size})",
                        selected = selectedId == null,
                        onClick = { viewModel.selectPlaylist(null) }
                    )
                }
                db.playlists.forEach { pl ->
                    val cnt = trackCountsByPlaylist[pl.id] ?: 0
                    val isPlSelected = selectedId == pl.id || (db.playlists.size == 1 && selectedId == null)
                    CompactGlassChip(
                        label = "${pl.name} ($cnt)",
                        selected = isPlSelected,
                        onClick = { viewModel.selectPlaylist(pl.id) }
                    )
                }
            }
        } else if (grouping == LibraryGrouping.SMART) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmartPlaylistKind.entries.forEach { kind ->
                    CompactGlassChip(
                        label = kind.label,
                        selected = selectedSmartKind == kind,
                        onClick = { viewModel.selectSmartKind(kind) }
                    )
                }
            }
        } else if (grouping == LibraryGrouping.FOLDERS && selectedFolder != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(34.dp)) {
                TextButton(onClick = { viewModel.selectFolder(null) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Папки")
                }
                Text(selectedFolder!!, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { pendingAssignIds = filteredTracks.map { it.id } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("В плейлист")
                }
            }
        } else if (grouping == LibraryGrouping.ARTISTS && selectedArtist != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(34.dp)) {
                TextButton(onClick = { viewModel.selectArtist(null) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Артисты")
                }
                Text(selectedArtist!!, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { pendingAssignIds = filteredTracks.map { it.id } }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("В плейлист")
                }
            }
        }

        AnimatedVisibility(visible = showSearchBar || searchQuery.isNotEmpty()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.setSearchQuery(it) },
                placeholder = { Text("Поиск трека или артиста") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = {
                        viewModel.setSearchQuery("")
                        showSearchBar = false
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть поиск")
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            )
        }

        val showBucketOverview = (grouping == LibraryGrouping.FOLDERS && selectedFolder == null) ||
            (grouping == LibraryGrouping.ARTISTS && selectedArtist == null)
        if (grouping == LibraryGrouping.DAILY_MIX) {
            LaunchedEffect(Unit) { viewModel.ensureDailyMix(force = false) }
            DailyMixPane(
                mix = db.dailyMix,
                likedTrackKeys = db.likedTrackKeys,
                isGenerating = isGeneratingMix,
                viewModel = viewModel,
                modifier = Modifier.weight(1f)
            )
        } else if (showBucketOverview) {
            val qLower = searchQuery.trim().lowercase()
            val buckets = remember(db.tracks, grouping, qLower, db.librarySort, db.librarySortAscending) {
                val grouped = if (grouping == LibraryGrouping.FOLDERS) {
                    db.tracks.groupBy { it.folderName?.takeIf { f -> f.isNotBlank() } ?: "Без папки" }
                } else {
                    db.tracks.groupBy { it.artist.takeIf { a -> a.isNotBlank() } ?: "Неизвестный" }
                }
                grouped.entries
                    .filter { qLower.isBlank() || it.key.lowercase().contains(qLower) }
                    .map { (name, items) -> LibraryBucket(name, TrackStore.sortTracks(items, db.librarySort, db.librarySortAscending)) }
                    .sortedWith(compareByDescending<LibraryBucket> { it.tracks.size }.thenBy { it.name.lowercase() })
            }
            LibraryBucketList(
                buckets = buckets,
                bucketIcon = if (grouping == LibraryGrouping.FOLDERS) Icons.Default.Folder else Icons.Default.Person,
                modifier = Modifier.weight(1f).padding(top = 8.dp),
                onOpenBucket = { name ->
                    if (grouping == LibraryGrouping.FOLDERS) viewModel.selectFolder(name)
                    else viewModel.selectArtist(name)
                },
                onPlayBucket = { tracks -> viewModel.playTracks(tracks) },
                onAddBucketToPlaylist = { tracks -> pendingAssignIds = tracks.map { it.id } }
            )
        } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TrackFilter.entries.forEach { f ->
                val count = when (f) {
                    TrackFilter.ALL -> playlistTracks.size
                    TrackFilter.NOT_DOWNLOADED -> notDownloadedCount
                    TrackFilter.READY_OFFLINE -> readyCount
                    TrackFilter.BLOCKED -> blockedCount
                    TrackFilter.ERRORS -> errorCount
                    TrackFilter.NEEDS_CONFIRMATION -> confirmCount
                }
                val essential = f == TrackFilter.ALL || f == TrackFilter.NOT_DOWNLOADED || f == TrackFilter.READY_OFFLINE
                if (essential || count > 0 || statusFilter == f) {
                    CompactGlassChip(
                        label = "${f.label} ($count)",
                        selected = statusFilter == f,
                        onClick = { viewModel.setStatusFilter(f) }
                    )
                }
            }
        }

        GlassCard(
            cornerRadius = 16.dp,
            contentPadding = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
        ) {
            if (selectedTrackIds.isNotEmpty()) {
                val visibleIds = remember(filteredTracks) { filteredTracks.map { it.id } }
                val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { it in selectedTrackIds }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Выбрано: ${selectedTrackIds.size}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                    )
                    CompactGlassChip(
                        label = if (allVisibleSelected) "Снять" else "Все",
                        selected = allVisibleSelected,
                        onClick = {
                            if (allVisibleSelected) viewModel.clearSelection()
                            else viewModel.selectTracks(visibleIds)
                        }
                    )
                    CompactGlassChip(
                        label = "Скачать",
                        selected = true,
                        onClick = { viewModel.downloadSelected(selectedId, visibleIds) }
                    )
                    IconButton(onClick = { pendingBatchEditIds = selectedTrackIds.toList() }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Пакетные теги", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = { pendingAssignIds = selectedTrackIds.toList() }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "В плейлист", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(
                        onClick = {
                            pendingDeleteIds = selectedTrackIds.toList()
                            pendingDeleteLabel = ""
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.error)
                    }
                    IconButton(onClick = { viewModel.clearSelection() }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Снять выделение")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(
                            "Оффлайн: $readyCount/${playlistTracks.size}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Text(
                            "${db.librarySort.label} ${if (db.librarySortAscending) "↑" else "↓"}" +
                                (if (blockedCount > 0) " • ВК: $blockedCount" else "") +
                                if (errorCount > 0) " • Ош.: $errorCount" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (notDownloadedCount > 0) {
                        CompactGlassChip(
                            label = "Скачать ($notDownloadedCount)",
                            selected = true,
                            onClick = {
                                val eligible = filterDownloadableTracks(batchDownloadPool, onlyBlocked = false)
                                if (eligible.size > 20) {
                                    showBatchDownloadDialog = true
                                } else if (eligible.isNotEmpty()) {
                                    viewModel.enqueueDownloadBatch(eligible.map { it.id }, selectedId)
                                } else {
                                    viewModel.startHealAndDownload(selectedId, includeAvailable = true)
                                }
                            }
                        )
                    }
                    if (blockedCount > 0) {
                        CompactGlassChip(
                            label = "ВК ($blockedCount)",
                            selected = false,
                            onClick = { viewModel.startHealAndDownload(selectedId, includeAvailable = false) }
                        )
                    }
                    if (errorCount > 0) {
                        CompactGlassChip(
                            label = "Повтор",
                            selected = false,
                            onClick = { viewModel.retryFailed(selectedId) }
                        )
                    }
                    CompactGlassChip(
                        label = "Играть",
                        selected = readyCount > 0,
                        leadingIcon = Icons.Default.PlayArrow,
                        onClick = { if (readyCount > 0) viewModel.playTracks(filteredTracks) }
                    )
                }
            }
        }

        if (batchStatus != null || healingCount > 0) {
            GlassCard(cornerRadius = 18.dp, highlight = true, contentPadding = 12.dp, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                val b = batchStatus
                val activeDownloadCount = trackDownloadProgress.size.coerceAtLeast(healingCount)
                val activeSample = trackDownloadProgress.entries.firstOrNull()
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    val headerText = if (b != null && b.totalCount > 0) {
                        val pct = ((b.doneCount.toFloat() / b.totalCount.toFloat()).coerceIn(0f, 1f) * 100f).toInt()
                        "Загрузка: ${b.doneCount} из ${b.totalCount} ($pct%)"
                    } else if (activeSample != null && activeSample.value.percent != null) {
                        "Скачивание трека: ${activeSample.value.percent}%"
                    } else {
                        "Загружается треков: $activeDownloadCount"
                    }
                    Text(
                        headerText,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    TextButton(onClick = { viewModel.stopHealing() }) {
                        Text("Стоп", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (b != null && b.totalCount > 0) {
                    LinearProgressIndicator(
                        progress = { (b.doneCount.toFloat() / b.totalCount.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    )
                    val detailLine = buildString {
                        if (b.currentTrack.isNotBlank()) append(b.currentTrack)
                        if (activeDownloadCount > 1) {
                            if (isNotEmpty()) append(" • ")
                            append("потоков: $activeDownloadCount")
                        }
                    }
                    if (detailLine.isNotBlank()) {
                        Text(
                            detailLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    val frac = activeSample?.value?.resolvedFraction
                    if (frac != null) {
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    if (activeSample != null) {
                        val p = activeSample.value
                        Text(
                            formatTrackDownloadProgressText(p.stage, p.bytesRead, p.totalBytes, p.percent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        val selectionMode = selectedTrackIds.isNotEmpty()
        val listState = rememberLazyListState()
        val isAlphabeticalSort = db.librarySort in setOf(LibrarySort.TITLE, LibrarySort.ARTIST, LibrarySort.ALBUM)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 12.dp, end = if (filteredTracks.size >= 15) 18.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                items(filteredTracks, key = { it.id }) { track ->
                    val isLiked = remember(track.artist, track.title, db.likedTrackKeys) {
                        val k = DailyMixEngine.trackKey(track.artist, track.title)
                        k.isNotBlank() && k in db.likedTrackKeys
                    }
                    TrackRowCard(
                        track = track,
                        isSelected = track.id in selectedTrackIds,
                        selectionMode = selectionMode,
                        isLiked = isLiked,
                        artworkRevision = artworkRevision,
                        downloadProgress = trackDownloadProgress[track.id],
                        viewModel = viewModel,
                        onToggleSelect = { viewModel.toggleTrackSelection(track.id) },
                        onToggleLike = { viewModel.toggleLikeTrack(track) },
                        onPlay = { viewModel.playOrDownloadTrack(filteredTracks, track) },
                        onPlayNext = { viewModel.playNextTrack(track) },
                        onStartSimilarWave = { viewModel.startSimilarWave(track) },
                        onAddToPlaylist = { pendingAssignIds = listOf(track.id) },
                        onEdit = { editingTrack = track },
                        onCancelDownload = { viewModel.cancelSingleDownload(track.id) },
                        onDelete = {
                            pendingDeleteIds = listOf(track.id)
                            pendingDeleteLabel = "${track.artist} — ${track.title}"
                        },
                        onConfirm = { cand -> viewModel.confirmCandidate(track.id, cand) }
                    )
                }
            }
            TrackListFastScroller(
                listState = listState,
                tracks = filteredTracks,
                sort = db.librarySort
            )
        }
        }
        }
    }
    }

    if (showThemeDialog) {
        ThemePickerDialog(
            selectedTheme = db.effectiveTheme,
            customTheme = db.customTheme,
            fogSpeed = db.effectiveFogSpeed,
            fogIntensity = db.effectiveFogIntensity,
            subtleAnimations = db.subtleAnimations,
            dynamicCoverFog = db.dynamicCoverFog,
            hasCustomBackground = !db.customBgPath.isNullOrBlank(),
            customBgDim = db.effectiveCustomBgDim,
            customBgBlurDp = db.effectiveCustomBgBlurDp,
            customBgFogOverlay = db.customBgFogOverlay,
            onSelect = { viewModel.updateTheme(it) },
            onUpdateAtmosphere = { spd, intens, anim, dyn -> viewModel.updateAtmosphere(spd, intens, anim, dyn) },
            onPickCustomBackground = {
                customBgPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onClearCustomBackground = { viewModel.clearCustomBackground() },
            onUpdateCustomBackground = { dim, blurDp, fog -> viewModel.updateCustomBackgroundParams(dim, blurDp, fog) },
            onOpenCustomEditor = {
                showThemeDialog = false
                showCustomThemeDialog = true
            },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showCustomThemeDialog) {
        CustomThemeEditorDialog(
            initial = db.customTheme,
            onDismiss = { showCustomThemeDialog = false },
            onApply = { cfg ->
                showCustomThemeDialog = false
                viewModel.saveCustomTheme(cfg, activate = true)
            }
        )
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylistDialog = false },
            onCreate = { name -> showCreatePlaylistDialog = false; viewModel.createUserPlaylist(name) }
        )
    }

    pendingAssignIds?.let { idsToAssign ->
        AssignToPlaylistDialog(
            trackCount = idsToAssign.size,
            playlists = db.playlists,
            trackCountsByPlaylist = trackCountsByPlaylist,
            onDismiss = { pendingAssignIds = null },
            onAssign = { targetPid, copy ->
                pendingAssignIds = null
                viewModel.assignTracksToPlaylist(idsToAssign, targetPid, copy)
            },
            onCreateAndAssign = { newName, copy ->
                pendingAssignIds = null
                viewModel.createPlaylistWithTracks(newName, idsToAssign, copy)
            }
        )
    }

    editingTrack?.let { tr ->
        EditTrackDialog(
            track = tr,
            onDismiss = { editingTrack = null },
            onPickGalleryCover = { uri ->
                editingTrack = null
                viewModel.embedTrackCoverFromUri(tr.id, uri)
            },
            onSave = { artist, title, album, cover, url, redownload ->
                editingTrack = null
                viewModel.editTrackMetadataAndRetag(tr.id, artist, title, album, cover, url, redownload)
            }
        )
    }

    pendingBatchEditIds?.let { idsToEdit ->
        BatchEditTagsDialog(
            trackCount = idsToEdit.size,
            onDismiss = { pendingBatchEditIds = null },
            onApply = { artist, album, cover ->
                pendingBatchEditIds = null
                viewModel.batchEditTrackMetadata(idsToEdit, artist, album, cover)
            }
        )
    }

    if (showStatsDialog) {
        val stats = remember(db.tracks, db.feedbackEvents, db.likedTrackKeys) {
            LibraryInsightsEngine.buildStats(db)
        }
        ListeningStatsDialog(
            stats = stats,
            onDismiss = { showStatsDialog = false }
        )
    }

    if (duplicateGroups.isNotEmpty()) {
        AudioDuplicatesReviewDialog(
            groups = duplicateGroups,
            onConfirmDelete = { ids -> viewModel.confirmMergeAudioDuplicates(ids) },
            onDismiss = { viewModel.dismissAudioDuplicates() }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRowCard(
    track: TrackItem,
    isSelected: Boolean,
    selectionMode: Boolean,
    isLiked: Boolean,
    artworkRevision: Int,
    downloadProgress: HealWorker.TrackDownloadProgress?,
    viewModel: SaveWaveViewModel,
    onToggleSelect: () -> Unit,
    onToggleLike: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onStartSimilarWave: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onEdit: () -> Unit,
    onCancelDownload: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: (com.savewave.app.model.MatchCandidate) -> Unit
) {
    var showRowMenu by remember { mutableStateOf(false) }
    val pal = LocalLiquidPalette.current
    val artSeed = remember(track.artist, track.title) { "${track.artist}|${track.title}" }
    val tintCacheKey = remember(track.id, track.localPath, track.coverUrl, artworkRevision) {
        "${track.id}|${track.localPath.orEmpty()}|${track.coverUrl.orEmpty()}|$artworkRevision"
    }
    var coverBmp by remember(track.localPath, track.coverUrl, artworkRevision) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(track.localPath, track.coverUrl, artworkRevision) {
        coverBmp = if (!track.localPath.isNullOrBlank() || !track.coverUrl.isNullOrBlank()) {
            viewModel.loadArtworkBitmapForUi(track.localPath, track.coverUrl, maxPx = 160)
        } else null
    }
    val fallbackTint = remember(artSeed) { deterministicArtworkPair(artSeed).first }
    var dominantTint by remember(tintCacheKey, fallbackTint) {
        mutableStateOf(cachedTrackTintArgb(tintCacheKey)?.let { Color(it) } ?: fallbackTint)
    }
    LaunchedEffect(coverBmp, tintCacheKey) {
        val cached = cachedTrackTintArgb(tintCacheKey)
        if (cached != null) {
            dominantTint = Color(cached)
            return@LaunchedEffect
        }
        val loaded = coverBmp
        if (loaded != null && !loaded.isRecycled) {
            val extracted = withContext(Dispatchers.Default) {
                if (!loaded.isRecycled) extractBitmapTintColor(loaded) else null
            }
            if (extracted != null) {
                cacheTrackTintArgb(tintCacheKey, extracted.toArgb())
                dominantTint = extracted
            }
        }
    }
    val hasCover = coverBmp != null && !coverBmp!!.isRecycled
    val tintAlpha = when {
        hasCover && pal.isLight -> 0.13f
        hasCover -> 0.25f
        pal.isLight -> 0.05f
        else -> 0.09f
    }
    val dur = remember(track.durationSec) { formatTrackDuration(track.durationSec) }
    val (statusLabel, statusColor) = when (track.status) {
        TrackStatus.READY_OFFLINE -> null to Color(0xFF34D399)
        TrackStatus.BLOCKED_NEEDS_HEAL -> "Удалён — ждёт замены" to Color(0xFFFBBF24)
        TrackStatus.AVAILABLE_ORIGINAL -> "Не скачан" to MaterialTheme.colorScheme.onSurfaceVariant
        TrackStatus.HEALING -> {
            val label = if (downloadProgress != null) {
                formatTrackDownloadProgressText(
                    downloadProgress.stage,
                    downloadProgress.bytesRead,
                    downloadProgress.totalBytes,
                    downloadProgress.percent
                )
            } else {
                "Подготовка загрузки…"
            }
            label to MaterialTheme.colorScheme.primary
        }
        TrackStatus.NEEDS_CONFIRMATION -> "Выберите совпадение" to MaterialTheme.colorScheme.secondary
        TrackStatus.UNRESOLVED -> "Ошибка: ${track.lastError ?: "не найдено"}" to MaterialTheme.colorScheme.error
        TrackStatus.METADATA_UNKNOWN -> "Не удалось определить" to MaterialTheme.colorScheme.error
    }
    val cardShape = RoundedCornerShape(18.dp)
    val cardFill = Brush.verticalGradient(if (isSelected) pal.cardHighlightFill else pal.cardFill)
    val baseCardMod = Modifier
        .fillMaxWidth()
        .clip(cardShape)
        .background(cardFill)
        .background(
            Brush.horizontalGradient(
                listOf(
                    dominantTint.copy(alpha = tintAlpha),
                    dominantTint.copy(alpha = tintAlpha * 0.36f),
                    Color.Transparent
                )
            )
        )
    val borderedMod = if (isSelected) {
        baseCardMod.border(
            1.dp,
            Brush.linearGradient(listOf(pal.accent.copy(alpha = 0.72f), pal.accent.copy(alpha = 0.35f))),
            cardShape
        )
    } else {
        baseCardMod
    }
    Box(
        modifier = borderedMod
            .combinedClickable(
                onClick = {
                    when {
                        selectionMode -> onToggleSelect()
                        track.status == TrackStatus.HEALING || track.status == TrackStatus.METADATA_UNKNOWN -> Unit
                        else -> onPlay()
                    }
                },
                onLongClick = onToggleSelect
            )
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedVisibility(visible = selectionMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggleSelect() },
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                }
                TrackArtworkBox(
                    bitmap = coverBmp,
                    size = 48.dp,
                    tintSeed = artSeed,
                    cornerRadius = 12.dp
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        track.title.ifBlank { track.artist },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        if (track.status == TrackStatus.READY_OFFLINE) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color(0xFF34D399))
                            )
                        }
                        val subMeta = buildString {
                            append(track.artist)
                            if (dur.isNotBlank()) append(" • $dur")
                            val folder = track.folderName?.takeIf { it.isNotBlank() && it != "Музыка" }
                            if (folder != null) append(" • $folder")
                        }
                        Text(
                            subMeta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (statusLabel != null) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (track.status == TrackStatus.HEALING) {
                                    CircularProgressIndicator(modifier = Modifier.size(11.dp), strokeWidth = 1.6.dp)
                                }
                                Text(
                                    statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(statusColor.copy(alpha = 0.14f))
                                        .border(1.dp, statusColor.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                            if (track.status == TrackStatus.HEALING) {
                                val frac = downloadProgress?.resolvedFraction
                                if (frac != null) {
                                    LinearProgressIndicator(
                                        progress = { frac },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                    )
                                }
                            }
                        }
                    }
                }
                if (track.status == TrackStatus.HEALING) {
                    IconButton(onClick = onCancelDownload, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Остановить", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    }
                } else if (!selectionMode && track.status != TrackStatus.METADATA_UNKNOWN) {
                    IconButton(onClick = onPlay, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = if (track.isPlayableOffline) "Слушать" else "Скачать и слушать",
                            tint = if (track.isPlayableOffline) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                IconButton(onClick = onToggleLike, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (isLiked) "Убрать из «Мне нравится»" else "Добавить в «Мне нравится»",
                        modifier = Modifier.size(18.dp),
                        tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box {
                    IconButton(onClick = { showRowMenu = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Опции трека", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = showRowMenu, onDismissRequest = { showRowMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (isSelected) "Снять выбор" else "Выбрать") },
                            onClick = { showRowMenu = false; onToggleSelect() }
                        )
                        if (!track.isPlayableOffline && track.status != TrackStatus.HEALING && track.status != TrackStatus.METADATA_UNKNOWN) {
                            DropdownMenuItem(
                                text = { Text("Скачать и включить") },
                                onClick = { showRowMenu = false; onPlay() }
                            )
                        }
                        if (track.isPlayableOffline) {
                            DropdownMenuItem(
                                text = { Text("Играть следующим") },
                                onClick = { showRowMenu = false; onPlayNext() }
                            )
                            DropdownMenuItem(
                                text = { Text("Похожая волна") },
                                onClick = { showRowMenu = false; onStartSimilarWave() }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("В плейлист…") },
                            onClick = { showRowMenu = false; onAddToPlaylist() }
                        )
                        DropdownMenuItem(
                            text = { Text("Правка / теги") },
                            onClick = { showRowMenu = false; onEdit() }
                        )
                        DropdownMenuItem(
                            text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                            onClick = { showRowMenu = false; onDelete() }
                        )
                    }
                }
            }
            if (track.status == TrackStatus.NEEDS_CONFIRMATION && track.pendingCandidates.isNotEmpty()) {
                track.pendingCandidates.take(3).forEach { cand ->
                    OutlinedButton(
                        onClick = { onConfirm(cand) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "[${cand.source} ${(cand.confidence * 100).toInt()}%] ${cand.title} (${cand.durationSec}с)",
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditTrackDialog(
    track: TrackItem,
    onDismiss: () -> Unit,
    onPickGalleryCover: (android.net.Uri) -> Unit,
    onSave: (String, String, String?, String?, String?, Boolean) -> Unit
) {
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var title by remember(track.id) { mutableStateOf(track.title) }
    var album by remember(track.id) { mutableStateOf(track.albumName.orEmpty()) }
    var coverUrl by remember(track.id) { mutableStateOf(track.coverUrl.orEmpty()) }
    var customUrl by remember(track.id) { mutableStateOf(track.healedUrl.orEmpty()) }
    val galleryCoverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onPickGalleryCover(uri)
    }
    val canEmbedLocalCover = remember(track.localPath) {
        val lp = track.localPath
        !lp.isNullOrBlank() && !lp.startsWith("content://")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Правка и замена источника") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Исполнитель") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Альбом") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = coverUrl, onValueChange = { coverUrl = it }, label = { Text("HTTPS URL обложки") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (canEmbedLocalCover) {
                    OutlinedButton(
                        onClick = {
                            galleryCoverPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Выбрать обложку с телефона")
                    }
                }
                OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Своя HTTPS ссылка (YT / SC)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onSave(artist, title, album.ifBlank { null }, coverUrl.ifBlank { null }, customUrl.ifBlank { null }, true) }) {
                    Text("Перекачать")
                }
                Button(onClick = { onSave(artist, title, album.ifBlank { null }, coverUrl.ifBlank { null }, customUrl.ifBlank { null }, false) }) {
                    Text("Сохранить")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
