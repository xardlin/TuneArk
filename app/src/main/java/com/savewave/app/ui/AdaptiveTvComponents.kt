package com.savewave.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * D-pad / TV focus highlight using [graphicsLayer] scale + animated border ring
 * so focus changes never alter layout bounds or trigger relayout jumps.
 */
fun Modifier.tvFocusCard(
    shape: Shape = RoundedCornerShape(18.dp),
    focusColor: Color = Color(0xFF38BDF8),
    scaleOnFocus: Float = 1.04f
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) scaleOnFocus else 1.0f, label = "tvFocusScale")
    val borderColor by animateColorAsState(
        if (focused) focusColor else Color.Transparent,
        label = "tvFocusBorder"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .border(width = if (focused) 2.dp else 0.dp, color = borderColor, shape = shape)
}

@Composable
internal fun TuneArkNavigationRail(
    navItems: List<Triple<Int, String, ImageVector>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    isTvDevice: Boolean,
    pal: LiquidPalette,
    modifier: Modifier = Modifier
) {
    val railWidth = if (isTvDevice) 112.dp else 88.dp
    val railShape = RoundedCornerShape(24.dp)
    Column(
        modifier = modifier
            .statusBarsPadding()
            .padding(start = 10.dp, top = 8.dp, bottom = 10.dp)
            .width(railWidth)
            .fillMaxHeight()
            .clip(railShape)
            .background(Brush.verticalGradient(pal.navFill))
            .livingIridescentSheen(strength = 0.55f)
            .border(0.7.dp, Brush.linearGradient(pal.navBorder), railShape)
            .padding(horizontal = 8.dp, vertical = 12.dp)
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "TuneArk",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
        )
        Spacer(Modifier.size(4.dp))
        navItems.forEach { (idx, label, icon) ->
            val selected = selectedIndex == idx
            val itemShape = RoundedCornerShape(18.dp)
            val baseMod = Modifier
                .fillMaxWidth()
                .clip(itemShape)
                .then(
                    if (selected) {
                        Modifier
                            .background(Brush.horizontalGradient(pal.pillSelectedFill))
                            .livingIridescentSheen(strength = 1.0f)
                    } else Modifier
                )
                .tvFocusCard(shape = itemShape, focusColor = MaterialTheme.colorScheme.primary)
                .clickable { onSelect(idx) }
                .padding(vertical = 10.dp, horizontal = 6.dp)

            Column(
                modifier = baseMod,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    icon,
                    contentDescription = label,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(if (isTvDevice) 24.dp else 22.dp)
                )
                Spacer(Modifier.size(3.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
