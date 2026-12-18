package com.savewave.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.model.PlaylistEntry

enum class DesktopNavSection(val label: String, val icon: ImageVector) {
    LIBRARY("Медиатека", Icons.Default.LibraryMusic),
    SEARCH("Поиск онлайн", Icons.Default.Search),
    FAVORITES("Любимые", Icons.Default.Favorite),
    INSIGHTS("Инсайты", Icons.Default.BarChart),
    SYNC("Сеть и Cast", Icons.Default.CloudSync),
    SETTINGS("Настройки", Icons.Default.Settings)
}

@Composable
fun DesktopSidebar(
    brandIcon: Painter,
    activeSection: DesktopNavSection,
    selectedPlaylistId: String?,
    playlists: List<PlaylistEntry>,
    hasUpdateBadge: Boolean,
    isImporting: Boolean,
    onSelectSection: (DesktopNavSection) -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onOpenNewPlaylist: () -> Unit,
    onOpenImport: () -> Unit,
    onPickFolder: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pal = LocalDesktopPalette.current
    DesktopGlassCard(modifier = modifier.width(236.dp).fillMaxHeight(), contentPadding = 12.dp) {
        Column(modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Image(painter = brandIcon, contentDescription = null, modifier = Modifier.size(30.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("TuneArk", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("Офлайн медиатека", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                if (hasUpdateBadge) {
                    DesktopTooltip("Доступно обновление TuneArk") {
                        IconButton(onClick = { onSelectSection(DesktopNavSection.SETTINGS) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Обновление", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                DesktopNavSection.entries.forEach { sec ->
                    val selected = selectedPlaylistId == null && activeSection == sec
                    SidebarRow(
                        label = sec.label,
                        icon = sec.icon,
                        selected = selected,
                        onClick = { onSelectSection(sec) }
                    )
                }
            }

            HorizontalDivider(color = pal.cardBorder)

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "ПЛЕЙЛИСТЫ",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                DesktopTooltip("Создать новый плейлист") {
                    IconButton(onClick = onOpenNewPlaylist, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Add, contentDescription = "Создать плейлист", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }

            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(playlists, key = { it.id }) { pl ->
                    SidebarRow(
                        label = pl.name,
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        selected = activeSection == DesktopNavSection.LIBRARY && selectedPlaylistId == pl.id,
                        onClick = { onSelectPlaylist(pl.id) }
                    )
                }
            }

            HorizontalDivider(color = pal.cardBorder)
            DesktopTooltip("Сканировать локальную папку с аудио (или перетащите файлы в окно)") {
                OutlinedButton(enabled = !isImporting, onClick = onPickFolder, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(36.dp)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Открыть папку", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                }
            }
            DesktopTooltip("Перенести плейлисты из ЯМ (включая лайки), ВК, Spotify, YouTube, SoundCloud, M3U/CUE") {
                OutlinedButton(enabled = !isImporting, onClick = onOpenImport, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(36.dp)) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isImporting) "Импорт…" else "Импорт ЯМ / ВК", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SidebarRow(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(
            label,
            color = fg,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
