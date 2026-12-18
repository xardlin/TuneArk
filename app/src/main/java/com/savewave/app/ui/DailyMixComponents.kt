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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import kotlin.math.abs

private val FALLBACK_ART_GRADIENTS = listOf(
    Color(0xFF1E3A8A) to Color(0xFF0E7490),
    Color(0xFF4C1D95) to Color(0xFF9D174D),
    Color(0xFF065F46) to Color(0xFF0F766E),
    Color(0xFF7C2D12) to Color(0xFFB45309),
    Color(0xFF312E81) to Color(0xFF4338CA),
    Color(0xFF831843) to Color(0xFF6D28D9),
    Color(0xFF155E75) to Color(0xFF1D4ED8),
    Color(0xFF3F6212) to Color(0xFF047857)
)

internal fun deterministicArtworkPair(seed: String): Pair<Color, Color> {
    if (seed.isBlank()) return FALLBACK_ART_GRADIENTS[0]
    val idx = abs(seed.hashCode()) % FALLBACK_ART_GRADIENTS.size
    return FALLBACK_ART_GRADIENTS[idx]
}

internal fun extractBitmapGlowPair(bitmap: Bitmap): Pair<Color, Color>? {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
    val primary = extractBitmapTintColor(bitmap) ?: return null
    return runCatching {
        val w = bitmap.width
        val h = bitmap.height
        val px = bitmap.getPixel((w * 0.72f).toInt().coerceIn(0, w - 1), (h * 0.68f).toInt().coerceIn(0, h - 1))
        val sec = Color(
            red = ((px shr 16) and 0xFF),
            green = ((px shr 8) and 0xFF),
            blue = (px and 0xFF)
        )
        primary to sec
    }.getOrElse { primary to primary }
}

private val TRACK_TINT_CACHE = android.util.LruCache<String, Int>(256)

internal fun cachedTrackTintArgb(cacheKey: String): Int? =
    TRACK_TINT_CACHE.get(cacheKey)?.takeIf { it != Int.MIN_VALUE }

internal fun cacheTrackTintArgb(cacheKey: String, argb: Int) {
    if (argb != Int.MIN_VALUE) TRACK_TINT_CACHE.put(cacheKey, argb)
}

internal fun clearTrackTintCache() {
    TRACK_TINT_CACHE.evictAll()
}

internal fun extractBitmapTintColor(bitmap: Bitmap): Color? {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
    return runCatching {
        val w = bitmap.width
        val h = bitmap.height
        val stepX = (w / 6).coerceAtLeast(1)
        val stepY = (h / 6).coerceAtLeast(1)
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var totalWeight = 0L
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val sat = maxC - minC
                val luma = (r * 299 + g * 587 + b * 114) / 1000
                // Prefer colorful mid-tone pixels over pure black/white backgrounds
                val weight = (1L + sat / 16L) * if (luma in 25..230) 2L else 1L
                sumR += r * weight
                sumG += g * weight
                sumB += b * weight
                totalWeight += weight
                x += stepX
            }
            y += stepY
        }
        if (totalWeight <= 0L) return null
        val r = (sumR / totalWeight).toInt().coerceIn(0, 255)
        val g = (sumG / totalWeight).toInt().coerceIn(0, 255)
        val b = (sumB / totalWeight).toInt().coerceIn(0, 255)
        Color(red = r, green = g, blue = b)
    }.getOrNull()
}

@Composable
fun TrackArtworkThumbnail(
    localPath: String?,
    coverUrl: String?,
    size: Dp = 42.dp,
    viewModel: SaveWaveViewModel,
    tintSeed: String = "",
    cornerRadius: Dp = 11.dp
) {
    var bmp by remember(localPath, coverUrl) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(localPath, coverUrl) {
        bmp = if (!localPath.isNullOrBlank() || !coverUrl.isNullOrBlank()) {
            viewModel.loadArtworkBitmapForUi(localPath, coverUrl, maxPx = 160)
        } else null
    }
    TrackArtworkBox(
        bitmap = bmp,
        size = size,
        tintSeed = tintSeed,
        cornerRadius = cornerRadius
    )
}

@Composable
fun TrackArtworkBox(
    bitmap: Bitmap?,
    size: Dp = 42.dp,
    tintSeed: String = "",
    cornerRadius: Dp = 11.dp
) {
    val pal = LocalLiquidPalette.current
    val shape = RoundedCornerShape(cornerRadius)
    val loaded = bitmap?.takeIf { !it.isRecycled }
    val fallbackPair = deterministicArtworkPair(tintSeed)
    val boxBg = if (loaded != null) {
        Brush.linearGradient(pal.pillFill)
    } else if (tintSeed.isNotBlank()) {
        Brush.linearGradient(
            listOf(
                fallbackPair.first.copy(alpha = if (pal.isLight) 0.24f else 0.48f),
                fallbackPair.second.copy(alpha = if (pal.isLight) 0.16f else 0.34f)
            )
        )
    } else {
        Brush.linearGradient(pal.pillFill)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(boxBg),
        contentAlignment = Alignment.Center
    ) {
        if (loaded != null) {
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
                modifier = Modifier.size((size.value * 0.42f).dp),
                tint = if (tintSeed.isNotBlank()) Color.White.copy(alpha = if (pal.isLight) 0.85f else 0.78f) else pal.accent.copy(alpha = 0.72f)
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
                TrackArtworkThumbnail(
                    localPath = null,
                    coverUrl = item.coverUrl,
                    size = 46.dp,
                    viewModel = viewModel,
                    tintSeed = "${item.artist}|${item.title}",
                    cornerRadius = 11.dp
                )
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
