package com.savewave.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CustomThemeConfig
import com.savewave.app.model.PlaylistEntry
import com.savewave.app.model.TrackItem

data class LibraryBucket(
    val name: String,
    val tracks: List<TrackItem>
) {
    val offlineCount: Int get() = tracks.count { it.isPlayableOffline }
}

fun formatTrackDuration(sec: Long): String {
    if (sec <= 0L) return ""
    val m = sec / 60L
    val s = sec % 60L
    return "%d:%02d".format(m, s)
}

@Composable
fun LibraryBucketList(
    buckets: List<LibraryBucket>,
    bucketIcon: ImageVector,
    modifier: Modifier = Modifier,
    onOpenBucket: (String) -> Unit,
    onPlayBucket: (List<TrackItem>) -> Unit,
    onAddBucketToPlaylist: (List<TrackItem>) -> Unit
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(buckets, key = { it.name }) { bucket ->
            GlassCard(
                cornerRadius = 18.dp,
                contentPadding = 12.dp,
                onClick = { onOpenBucket(bucket.name) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        bucketIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            bucket.name,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Треков: ${bucket.tracks.size} • Оффлайн: ${bucket.offlineCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onAddBucketToPlaylist(bucket.tracks) }) {
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = "В плейлист",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { onPlayBucket(bucket.tracks) },
                        enabled = bucket.offlineCount > 0
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "Играть",
                            tint = if (bucket.offlineCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый плейлист") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название плейлиста") },
                placeholder = { Text("Например: В машину") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name) },
                enabled = name.trim().isNotBlank()
            ) { Text("Создать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun AssignToPlaylistDialog(
    trackCount: Int,
    playlists: List<PlaylistEntry>,
    trackCountsByPlaylist: Map<String, Int>,
    onDismiss: () -> Unit,
    onAssign: (playlistId: String, copy: Boolean) -> Unit,
    onCreateAndAssign: (name: String, copy: Boolean) -> Unit
) {
    var copyMode by remember { mutableStateOf(true) }
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (trackCount == 1) "В плейлист" else "В плейлист ($trackCount трек.)") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { copyMode = true }) {
                        RadioButton(selected = copyMode, onClick = { copyMode = true })
                        Text("Добавить копию", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { copyMode = false }) {
                        RadioButton(selected = !copyMode, onClick = { copyMode = false })
                        Text("Перенести", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Или новый плейлист") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (newName.trim().isNotBlank()) {
                            IconButton(onClick = { onCreateAndAssign(newName, copyMode) }) {
                                Icon(Icons.Default.Add, contentDescription = "Создать и добавить")
                            }
                        }
                    }
                )
                playlists.forEach { pl ->
                    OutlinedButton(
                        onClick = { onAssign(pl.id, copyMode) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text("${trackCountsByPlaylist[pl.id] ?: 0}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (newName.trim().isNotBlank()) {
                Button(onClick = { onCreateAndAssign(newName, copyMode) }) { Text("В новый") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}

@Composable
fun CompactGlassChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    val pal = LocalLiquidPalette.current
    val shape = RoundedCornerShape(12.dp)
    val fill = Brush.horizontalGradient(
        if (selected) pal.pillSelectedFill else pal.pillFill
    )
    val baseMod = modifier
        .height(32.dp)
        .clip(shape)
        .background(fill)
    val chipMod = if (selected) {
        baseMod
            .livingIridescentSheen(strength = 0.85f)
            .border(0.75.dp, Brush.linearGradient(pal.cardHighlightBorder), shape)
    } else {
        baseMod
    }
    Row(
        modifier = chipMod
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = if (selected) pal.accent else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (trailingIcon != null) {
            Icon(
                trailingIcon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun CompactGlassIcon(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val pal = LocalLiquidPalette.current
    val shape = RoundedCornerShape(12.dp)
    val fill = Brush.horizontalGradient(
        if (active) pal.pillSelectedFill else pal.pillFill
    )
    val baseMod = Modifier
        .size(34.dp)
        .clip(shape)
        .background(fill)
    val iconMod = if (active) {
        baseMod
            .livingIridescentSheen(strength = 0.85f)
            .border(0.75.dp, Brush.linearGradient(pal.cardHighlightBorder), shape)
    } else {
        baseMod
    }
    Box(
        modifier = iconMod.clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(18.dp),
            tint = if (active) pal.accent else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ThemePickerDialog(
    selectedTheme: AppThemeId,
    customTheme: CustomThemeConfig = CustomThemeConfig(),
    fogSpeed: Float = 0.35f,
    fogIntensity: Float = 0.70f,
    subtleAnimations: Boolean = true,
    dynamicCoverFog: Boolean = true,
    hasCustomBackground: Boolean = false,
    customBgDim: Float = 0.45f,
    customBgBlurDp: Float = 0f,
    customBgFogOverlay: Boolean = true,
    onSelect: (AppThemeId) -> Unit,
    onUpdateAtmosphere: (fogSpeed: Float?, fogIntensity: Float?, subtleAnimations: Boolean?, dynamicCoverFog: Boolean?) -> Unit = { _, _, _, _ -> },
    onPickCustomBackground: () -> Unit = {},
    onClearCustomBackground: () -> Unit = {},
    onUpdateCustomBackground: (dim: Float?, blurDp: Float?, fogOverlay: Boolean?) -> Unit = { _, _, _ -> },
    onOpenCustomEditor: () -> Unit = {},
    onDismiss: () -> Unit
) {
    var localSpeed by remember(fogSpeed) { mutableFloatStateOf(fogSpeed.coerceIn(0f, 1.5f)) }
    var localIntensity by remember(fogIntensity) { mutableFloatStateOf(fogIntensity.coerceIn(0f, 1.4f)) }
    var localAnim by remember(subtleAnimations) { mutableStateOf(subtleAnimations) }
    var localDynFog by remember(dynamicCoverFog) { mutableStateOf(dynamicCoverFog) }
    var localBgDim by remember(customBgDim) { mutableFloatStateOf(customBgDim.coerceIn(0f, 0.90f)) }
    var localBgBlur by remember(customBgBlurDp) { mutableFloatStateOf(customBgBlurDp.coerceIn(0f, 28f)) }
    var localBgFog by remember(customBgFogOverlay) { mutableStateOf(customBgFogOverlay) }
    val speedLabel = when {
        !localAnim || localSpeed <= 0.02f -> "Пауза (статика)"
        localSpeed < 0.45f -> "Спокойно (${"%.2f".format(localSpeed)}×)"
        localSpeed < 0.90f -> "Плавно (${"%.2f".format(localSpeed)}×)"
        else -> "Живо (${"%.2f".format(localSpeed)}×)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Тема и фон") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Выберите готовую палитру или настройте свои цвета:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemeSwatchRow(
                    selected = selectedTheme,
                    customTheme = customTheme,
                    onSelect = onSelect,
                    onOpenCustomEditor = onOpenCustomEditor
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Живой туман и переливы", style = MaterialTheme.typography.labelLarge)
                        Text(
                            if (localAnim) "Мягкое движение фона" else "Фон статичный (экономия GPU)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = localAnim,
                        onCheckedChange = {
                            localAnim = it
                            onUpdateAtmosphere(null, null, it, null)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Туман в цветах обложки", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Оттенки текущего трека в фоне",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = localDynFog,
                        onCheckedChange = {
                            localDynFog = it
                            onUpdateAtmosphere(null, null, null, it)
                        }
                    )
                }
                if (localAnim) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Скорость движения", style = MaterialTheme.typography.labelMedium)
                            Text(
                                speedLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = localSpeed,
                            onValueChange = {
                                localSpeed = it
                                onUpdateAtmosphere(it, null, null, null)
                            },
                            valueRange = 0f..1.5f
                        )
                    }
                }
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Плотность тумана", style = MaterialTheme.typography.labelMedium)
                        Text(
                            "${(localIntensity * 100f).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = localIntensity,
                        onValueChange = {
                            localIntensity = it
                            onUpdateAtmosphere(null, it, null, null)
                        },
                        valueRange = 0f..1.4f
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                Text("Своё фото на фон", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onPickCustomBackground,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (hasCustomBackground) "Заменить фото" else "Выбрать фото")
                    }
                    if (hasCustomBackground) {
                        OutlinedButton(onClick = onClearCustomBackground) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Убрать фон", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                if (hasCustomBackground) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Затемнение фона", style = MaterialTheme.typography.labelMedium)
                            Text(
                                "${(localBgDim * 100f).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = localBgDim,
                            onValueChange = {
                                localBgDim = it
                                onUpdateCustomBackground(it, null, null)
                            },
                            valueRange = 0f..0.90f
                        )
                    }
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Размытие фото", style = MaterialTheme.typography.labelMedium)
                            Text(
                                "${localBgBlur.toInt()} dp",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = localBgBlur,
                            onValueChange = {
                                localBgBlur = it
                                onUpdateCustomBackground(null, it, null)
                            },
                            valueRange = 0f..28f
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Туман поверх фото", style = MaterialTheme.typography.labelMedium)
                        Switch(
                            checked = localBgFog,
                            onCheckedChange = {
                                localBgFog = it
                                onUpdateCustomBackground(null, null, it)
                            }
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenCustomEditor) { Text("Свои цвета") }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Готово") }
        }
    )
}
