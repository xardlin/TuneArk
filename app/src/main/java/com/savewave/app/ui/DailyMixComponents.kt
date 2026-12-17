package com.savewave.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.savewave.app.mix.DailyMixEngine
import com.savewave.app.model.DailyMixItem
import com.savewave.app.model.DailyMixState

@Composable
fun TrackArtworkThumbnail(
    localPath: String?,
    coverUrl: String?,
    size: Dp = 42.dp,
    viewModel: SaveWaveViewModel
) {
    val pal = LocalLiquidPalette.current
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = localPath, key2 = coverUrl) {
        value = if (!localPath.isNullOrBlank() || !coverUrl.isNullOrBlank()) {
            viewModel.loadArtworkBitmapForUi(localPath, coverUrl, maxPx = 160)
        } else null
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(Brush.linearGradient(pal.pillFill))
            .border(1.dp, Brush.linearGradient(pal.cardBorder), shape),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bmp
        if (loaded != null && !loaded.isRecycled) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                Icons.Default.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = pal.accent.copy(alpha = 0.72f)
            )
        }
    }
}

@Composable
fun DailyMixPane(
    mix: DailyMixState,
    likedTrackKeys: Set<String>,
    isGenerating: Boolean,
    viewModel: SaveWaveViewModel,
    modifier: Modifier = Modifier
) {
    val pal = LocalLiquidPalette.current
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassCard(cornerRadius = 18.dp, highlight = true, contentPadding = 12.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (mix.dateKey.isNotBlank()) "Плейлист дня • ${mix.dateKey}" else "Плейлист дня",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (mix.seedArtists.isNotEmpty()) {
                            "На основе: ${mix.seedArtists.take(4).joinToString(", ")}"
                        } else {
                            "Подбирает новое и любимое на основе ваших скачанных треков"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                CompactGlassIcon(
                    icon = Icons.Default.Refresh,
                    contentDescription = "Обновить микс",
                    active = isGenerating,
                    onClick = { viewModel.ensureDailyMix(force = true) }
                )
                CompactGlassChip(
                    label = "Играть",
                    selected = mix.items.isNotEmpty(),
                    leadingIcon = Icons.Default.PlayArrow,
                    onClick = { viewModel.playAllDailyMix() }
                )
            }
            if (isGenerating) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = pal.accent)
                    Text("Подбираем свежие треки под ваш вкус…", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        if (mix.items.isEmpty() && !isGenerating) {
            GlassCard(cornerRadius = 18.dp, contentPadding = 16.dp, modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Пока недостаточно данных для подборки. Скачайте или прослушайте несколько треков и нажмите «Обновить».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CompactGlassChip(
                        label = "Собрать плейлист дня",
                        selected = true,
                        leadingIcon = Icons.Default.Refresh,
                        onClick = { viewModel.ensureDailyMix(force = true) }
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(mix.items, key = { it.id }) { item ->
                    val k = DailyMixEngine.trackKey(item.artist, item.title)
                    val isLiked = k.isNotBlank() && k in likedTrackKeys
                    DailyMixRowCard(
                        item = item,
                        isLiked = isLiked,
                        viewModel = viewModel,
                        onPlay = { viewModel.playDailyMixItem(item) },
                        onToggleLike = { viewModel.toggleLikeDailyMixItem(item) },
                        onDislike = { viewModel.dislikeDailyMixItem(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DailyMixRowCard(
    item: DailyMixItem,
    isLiked: Boolean,
    viewModel: SaveWaveViewModel,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    onDislike: () -> Unit
) {
    val pal = LocalLiquidPalette.current
    GlassCard(
        cornerRadius = 18.dp,
        contentPadding = 10.dp,
        onClick = onPlay,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TrackArtworkThumbnail(localPath = null, coverUrl = item.coverUrl, size = 44.dp, viewModel = viewModel)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${item.artist} — ${item.title}",
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val dur = formatTrackDuration(item.durationSec)
                    val sub = listOfNotNull(item.reason.takeIf { it.isNotBlank() }, dur.takeIf { it.isNotBlank() }).joinToString(" • ")
                    if (sub.isNotBlank()) {
                        Text(
                            sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.fromLibrary) Color(0xFF34D399) else pal.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(onClick = onPlay, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Слушать", tint = pal.accent)
                }
                if (!item.fromLibrary) {
                    IconButton(onClick = onDislike, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Не предлагать",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                CompactGlassChip(
                    label = if (isLiked) "В аудиотеке («Мне нравится»)" else "Лайк • В аудиотеку",
                    selected = isLiked,
                    leadingIcon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    onClick = onToggleLike
                )
            }
        }
    }
}
