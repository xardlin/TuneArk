package com.savewave.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.healer.CrossSearchResult
import com.savewave.app.importer.PlaylistParsers
import com.savewave.app.model.AppDatabaseState
import com.savewave.app.model.TrackStatus
import com.savewave.desktop.healer.DesktopHealQueueState

@Composable
fun DesktopSearchTab(
    db: AppDatabaseState,
    query: String,
    results: List<CrossSearchResult>,
    isSearching: Boolean,
    healQueueState: DesktopHealQueueState,
    authBusy: Boolean,
    authStatus: String?,
    searchFocusSignal: Int,
    onQueryChange: (String) -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onRunSearch: (String) -> Unit,
    onDownloadOrPlayResult: (CrossSearchResult) -> Unit,
    onAutoLoginYandex: () -> Unit,
    onAutoLoginVk: () -> Unit,
    onOpenImportDialog: () -> Unit
) {
    val pal = LocalDesktopPalette.current
    val focusRequester = remember { FocusRequester() }
    val trackById = remember(db.tracks) { db.tracks.associateBy { it.id } }

    LaunchedEffect(searchFocusSignal) {
        if (searchFocusSignal > 0) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    DesktopGlassCard(modifier = Modifier.fillMaxSize(), contentPadding = 16.dp) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text("Поиск музыки в интернете", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Ищет сразу в Яндекс Музыке, SoundCloud, Deezer и YouTube — кликните по треку, чтобы скачать офлайн и сразу включить.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Артист и название трека (например: Queen Show Must Go On)…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            DesktopTooltip("Очистить поиск") {
                                IconButton(onClick = { onQueryChange("") }) {
                                    Icon(Icons.Default.Close, contentDescription = "Очистить")
                                }
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .onFocusChanged { onSearchFocusChanged(it.isFocused) }
                        .onPreviewKeyEvent { evt ->
                            if (evt.type == KeyEventType.KeyDown && (evt.key == Key.Enter || evt.key == Key.NumPadEnter)) {
                                if (query.isNotBlank() && !isSearching) onRunSearch(query)
                                true
                            } else false
                        }
                )
                Button(
                    enabled = query.isNotBlank() && !isSearching,
                    onClick = { onRunSearch(query) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSearching) "Поиск…" else "Найти")
                }
            }

            if (isSearching) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
            }

            if (results.isEmpty() && !isSearching) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f))
                            .border(0.8.dp, pal.cardBorder, RoundedCornerShape(18.dp))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "Перенести свою музыку из ЯМ и ВК в 1 клик",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Нажмите «Войти в ЯМ» или «Войти в ВК» — откроется чистое окно входа, после авторизации TuneArk сам подтянет токен, «Мне нравится» и все ваши аудиозаписи без ручного копирования.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!authStatus.isNullOrBlank()) {
                            Text(authStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                enabled = !authBusy,
                                onClick = onAutoLoginYandex,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Войти в Яндекс Музыку", maxLines = 1) }
                            Button(
                                enabled = !authBusy,
                                onClick = onAutoLoginVk,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Войти во ВКонтакте", maxLines = 1) }
                            OutlinedButton(
                                onClick = onOpenImportDialog,
                                shape = RoundedCornerShape(12.dp)
                            ) { Text("Ссылка / M3U", maxLines = 1) }
                        }
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(
                        results,
                        key = { "${it.source}_${it.url}_${it.directStreamUrl.orEmpty()}_${it.title}_${it.artist}" }
                    ) { item ->
                        val trackId = remember(item) {
                            PlaylistParsers.stableTrackId("search_tuneark", item.artist, item.title, item.url.hashCode())
                        }
                        val existing = trackById[trackId]
                        val isOffline = existing?.isPlayableOffline == true
                        val isHealing = existing?.status == TrackStatus.HEALING || trackId in healQueueState.activeTrackIds
                        val badgeColor = when (item.source) {
                            "ВК" -> Color(0xFF3B82F6)
                            "Яндекс" -> Color(0xFFF59E0B)
                            "SoundCloud" -> Color(0xFFFF6B35)
                            "Deezer" -> Color(0xFFA855F7)
                            else -> Color(0xFFEF4444)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f))
                                .border(0.6.dp, pal.cardBorder, RoundedCornerShape(12.dp))
                                .clickable(enabled = !isHealing) { onDownloadOrPlayResult(item) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append(item.artist)
                                        item.albumName?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                item.source,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeColor.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                            item.qualityBadge?.takeIf { it.isNotBlank() }?.let { q ->
                                Text(
                                    q,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                            if (item.durationSec > 0L) {
                                Text(
                                    fmtMs(item.durationSec * 1000L),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isHealing) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else if (isOffline) {
                                DesktopTooltip("Трек уже скачан — воспроизвести") {
                                    Button(
                                        onClick = { onDownloadOrPlayResult(item) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Играть", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            } else {
                                DesktopTooltip("Скачать трек офлайн и сразу включить") {
                                    OutlinedButton(
                                        onClick = { onDownloadOrPlayResult(item) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Слушать", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
