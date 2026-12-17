package com.savewave.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.savewave.app.model.LibrarySort
import com.savewave.app.model.TrackItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Maps a track field into a compact EN/RU fast-index bucket (`#`, `A`..`Z`, `А`..`Я`). */
internal fun trackAlphabetBucket(track: TrackItem, sort: LibrarySort): String {
    val raw = when (sort) {
        LibrarySort.ARTIST -> track.artist
        LibrarySort.ALBUM -> track.albumName?.takeIf { it.isNotBlank() } ?: track.title
        else -> track.title
    }.trim()
    val ch = raw.firstOrNull { !it.isWhitespace() && it !in charArrayOf('«', '»', '"', '\'', '„', '“', '”', '‘', '’') }
        ?.uppercaseChar() ?: return "#"
    return when {
        ch == 'Ё' -> "Е"
        ch in 'А'..'Я' -> ch.toString()
        ch in 'A'..'Z' -> ch.toString()
        else -> "#"
    }
}

private val ALPHABETICAL_SORTS = setOf(LibrarySort.TITLE, LibrarySort.ARTIST, LibrarySort.ALBUM)

private class ScrollJobHolder {
    var job: Job? = null
    var lastTarget: Int = -1
}

private data class AlphabetSection(val label: String, val firstIndex: Int)

@Composable
internal fun BoxScope.TrackListFastScroller(
    listState: LazyListState,
    tracks: List<TrackItem>,
    sort: LibrarySort,
    modifier: Modifier = Modifier
) {
    if (tracks.size < 15) return
    val isAlphabetical = sort in ALPHABETICAL_SORTS
    val allSections = remember(tracks, sort, isAlphabetical) {
        if (!isAlphabetical) emptyList()
        else {
            val seen = LinkedHashMap<String, Int>()
            tracks.forEachIndexed { idx, t ->
                val b = trackAlphabetBucket(t, sort)
                if (!seen.containsKey(b)) seen[b] = idx
            }
            seen.entries.map { AlphabetSection(it.key, it.value) }
        }
    }
    val visibleAnchors = remember(allSections) {
        if (allSections.size <= 14) allSections
        else {
            val out = ArrayList<AlphabetSection>(14)
            val step = allSections.lastIndex.toFloat() / 13f
            for (k in 0..13) {
                val item = allSections[(k * step).roundToInt().coerceIn(0, allSections.lastIndex)]
                if (out.lastOrNull()?.label != item.label) out.add(item)
            }
            out
        }
    }

    var isDragging by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var railHeightPx by remember { mutableIntStateOf(1) }
    var dragRatio by remember { mutableFloatStateOf(0f) }
    var dragTargetIdx by remember { mutableIntStateOf(0) }
    val scrollJobHolder = remember { ScrollJobHolder() }
    val scope = rememberCoroutineScope()
    val latestTracks by rememberUpdatedState(tracks)
    val latestSections by rememberUpdatedState(allSections)
    val latestAnchors by rememberUpdatedState(visibleAnchors)
    val latestIsAlpha by rememberUpdatedState(isAlphabetical)

    DisposableEffect(tracks, sort) {
        scrollJobHolder.lastTarget = -1
        onDispose { scrollJobHolder.job?.cancel() }
    }

    val isScrolling by remember(listState) { derivedStateOf { listState.isScrollInProgress } }
    LaunchedEffect(isScrolling, isDragging) {
        if (isScrolling || isDragging) {
            visible = true
        } else if (visible) {
            delay(1200L)
            visible = false
        }
    }

    val scrollRatio by remember(tracks, listState) {
        derivedStateOf {
            val total = tracks.size.coerceAtLeast(1)
            val visCount = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val maxFirst = (total - visCount).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
        }
    }
    val activeRatio = if (isDragging) dragRatio else scrollRatio
    val firstVisibleIdx by remember(tracks, listState) {
        derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, tracks.lastIndex) }
    }
    val bubbleIdx = if (isDragging) {
        dragTargetIdx.coerceIn(0, tracks.lastIndex)
    } else {
        firstVisibleIdx
    }
    val bubbleTrack = tracks.getOrNull(bubbleIdx)
    val bubbleBucket = remember(bubbleTrack, sort) {
        bubbleTrack?.let { trackAlphabetBucket(it, sort) } ?: "#"
    }
    val bubbleTitle = bubbleTrack?.let {
        when (sort) {
            LibrarySort.ARTIST -> "${it.artist} — ${it.title}"
            else -> "${it.title} — ${it.artist}"
        }
    }.orEmpty()

    val pal = LocalLiquidPalette.current
    val density = LocalDensity.current
    val thumbH = 36.dp
    val thumbHPx = with(density) { thumbH.roundToPx() }
    val maxThumbOffsetPx = (railHeightPx - thumbHPx).coerceAtLeast(1)
    val thumbY = (activeRatio * maxThumbOffsetPx).roundToInt().coerceIn(0, maxThumbOffsetPx)

    fun jumpByFraction(yPx: Float, snapToVisibleAnchor: Boolean = false) {
        val curTracks = latestTracks
        val curSections = latestSections
        val curAnchors = latestAnchors
        if (curTracks.isEmpty()) return
        val frac = (yPx / railHeightPx.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val target = if (latestIsAlpha && snapToVisibleAnchor && curAnchors.isNotEmpty()) {
            val anchorIdx = (frac * curAnchors.lastIndex).roundToInt().coerceIn(0, curAnchors.lastIndex)
            dragRatio = if (curAnchors.size > 1) anchorIdx.toFloat() / curAnchors.lastIndex.toFloat() else frac
            curAnchors[anchorIdx].firstIndex.coerceIn(0, curTracks.lastIndex)
        } else if (latestIsAlpha && curSections.isNotEmpty()) {
            dragRatio = frac
            val secIdx = (frac * curSections.lastIndex).roundToInt().coerceIn(0, curSections.lastIndex)
            curSections[secIdx].firstIndex.coerceIn(0, curTracks.lastIndex)
        } else {
            dragRatio = frac
            (frac * curTracks.lastIndex).roundToInt().coerceIn(0, curTracks.lastIndex)
        }
        dragTargetIdx = target
        if (target == scrollJobHolder.lastTarget) return
        scrollJobHolder.lastTarget = target
        scrollJobHolder.job?.cancel()
        scrollJobHolder.job = scope.launch { listState.scrollToItem(target) }
    }

    if (isDragging && bubbleTitle.isNotBlank()) {
        val bubbleY = if (isAlphabetical) {
            ((activeRatio - 0.5f) * (railHeightPx - thumbHPx).coerceAtLeast(1)).roundToInt()
        } else {
            thumbY
        }
        Row(
            modifier = Modifier
                .align(if (isAlphabetical) Alignment.CenterEnd else Alignment.TopEnd)
                .padding(end = 36.dp, top = if (isAlphabetical) 0.dp else 18.dp)
                .offset { IntOffset(0, bubbleY) }
                .widthIn(min = 52.dp, max = 216.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.horizontalGradient(pal.cardHighlightFill))
                .livingIridescentSheen(strength = 0.85f)
                .border(0.75.dp, Brush.linearGradient(pal.cardHighlightBorder), RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (isAlphabetical) bubbleBucket else "#${bubbleIdx + 1}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = pal.accent
            )
            Column {
                Text(
                    text = bubbleTitle,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${bubbleIdx + 1} / ${tracks.size} • $bubbleBucket",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }

    val gestureMod = Modifier.pointerInput(listState) {
        awaitEachGesture {
            try {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                scrollJobHolder.lastTarget = -1
                visible = true
                isDragging = true
                var draggedPastSlop = false
                val touchSlop = viewConfiguration.touchSlop
                jumpByFraction(down.position.y, snapToVisibleAnchor = true)
                do {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull() ?: break
                    if (change.pressed) {
                        change.consume()
                        if (draggedPastSlop || abs(change.position.y - down.position.y) > touchSlop) {
                            draggedPastSlop = true
                            jumpByFraction(change.position.y, snapToVisibleAnchor = false)
                        }
                    }
                } while (event.changes.any { it.pressed })
            } finally {
                isDragging = false
            }
        }
    }

    if (isAlphabetical && visibleAnchors.isNotEmpty()) {
        Column(
            modifier = modifier
                .align(Alignment.CenterEnd)
                .heightIn(min = 140.dp, max = 300.dp)
                .width(24.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.verticalGradient(
                        if (visible || isDragging) pal.navFill
                        else listOf(pal.pillFill.first().copy(alpha = 0.50f), pal.pillFill.last().copy(alpha = 0.40f))
                    )
                )
                .padding(vertical = 6.dp)
                .onSizeChanged { railHeightPx = it.height.coerceAtLeast(1) }
                .then(gestureMod),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            visibleAnchors.forEach { sec ->
                val active = sec.label == bubbleBucket && (isDragging || visible)
                Text(
                    text = sec.label,
                    fontSize = 10.sp,
                    lineHeight = 11.sp,
                    fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (active) pal.accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (visible) 0.94f else 0.72f),
                    maxLines = 1
                )
            }
        }
    } else {
        Box(
            modifier = modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(22.dp)
                .padding(vertical = 22.dp)
                .onSizeChanged { railHeightPx = it.height.coerceAtLeast(1) }
                .then(gestureMod)
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 2.dp)
                        .offset { IntOffset(0, thumbY) }
                        .width(if (isDragging) 11.dp else 8.dp)
                        .height(thumbH)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                if (isDragging) listOf(pal.accent, pal.scheme.secondary)
                                else listOf(pal.accent.copy(alpha = 0.85f), pal.scheme.secondary.copy(alpha = 0.75f))
                            )
                        )
                        .border(0.6.dp, Brush.linearGradient(pal.cardHighlightBorder), CircleShape)
                )
            }
        }
    }
}
