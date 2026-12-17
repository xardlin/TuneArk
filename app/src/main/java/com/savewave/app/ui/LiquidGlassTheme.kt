package com.savewave.app.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

fun liquidGlassColorScheme(amoled: Boolean): ColorScheme = darkColorScheme(
    primary = Color(0xFF67E8F9),
    onPrimary = Color(0xFF002028),
    primaryContainer = Color(0x3D67E8F9),
    onPrimaryContainer = Color(0xFFE0FAFF),
    secondary = Color(0xFFA78BFA),
    onSecondary = Color(0xFF1D113B),
    secondaryContainer = Color(0x3BA78BFA),
    onSecondaryContainer = Color(0xFFEDE9FE),
    background = if (amoled) Color.Black else Color(0xFF060813),
    surface = if (amoled) Color(0xFF050508) else Color(0xFF0B0E1D),
    surfaceVariant = Color(0x24FFFFFF),
    surfaceContainer = if (amoled) Color(0xF00B0D16) else Color(0xF012182B),
    surfaceContainerHigh = if (amoled) Color(0xFF121624) else Color(0xFF182038),
    onBackground = Color(0xFFF6F8FF),
    onSurface = Color(0xFFF6F8FF),
    onSurfaceVariant = Color(0xFFC8D3E8),
    outline = Color(0x5CFFFFFF),
    error = Color(0xFFFF6B8B),
    onError = Color(0xFF280510)
)

@Composable
fun LiquidGlassBackdrop(
    amoled: Boolean,
    content: @Composable BoxScope.() -> Unit
) {
    val bgBrush = if (amoled) {
        Brush.verticalGradient(listOf(Color.Black, Color(0xFF03040A), Color.Black))
    } else {
        Brush.verticalGradient(
            listOf(Color(0xFF070814), Color(0xFF0E1328), Color(0xFF071622))
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
    ) {
        val glowMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Modifier.fillMaxSize().blur(48.dp)
        } else {
            Modifier.fillMaxSize()
        }
        val alphaScale = if (amoled) 0.55f else 1.15f
        Canvas(modifier = glowMod) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF7C3AED).copy(alpha = (0.34f * alphaScale).coerceAtMost(0.55f)), Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.12f),
                    radius = size.minDimension * 0.72f
                ),
                radius = size.minDimension * 0.72f,
                center = Offset(size.width * 0.14f, size.height * 0.12f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF06B6D4).copy(alpha = (0.28f * alphaScale).coerceAtMost(0.50f)), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.70f),
                    radius = size.minDimension * 0.66f
                ),
                radius = size.minDimension * 0.66f,
                center = Offset(size.width * 0.88f, size.height * 0.70f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFEC4899).copy(alpha = (0.16f * alphaScale).coerceAtMost(0.32f)), Color.Transparent),
                    center = Offset(size.width * 0.80f, size.height * 0.20f),
                    radius = size.minDimension * 0.46f
                ),
                radius = size.minDimension * 0.46f,
                center = Offset(size.width * 0.80f, size.height * 0.20f)
            )
        }
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            content()
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    highlight: Boolean = false,
    contentPadding: Dp = 14.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fill = Brush.verticalGradient(
        if (highlight) {
            listOf(
                Color(0xFF67E8F9).copy(alpha = 0.22f),
                Color(0xFF1A2546).copy(alpha = 0.44f),
                Color(0xFF7C3AED).copy(alpha = 0.18f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.16f),
                Color(0xFF131B36).copy(alpha = 0.42f),
                Color(0xFF0B1024).copy(alpha = 0.28f)
            )
        }
    )
    val border = Brush.linearGradient(
        if (highlight) {
            listOf(
                Color.White.copy(alpha = 0.56f),
                Color(0xFF67E8F9).copy(alpha = 0.46f),
                Color(0xFFA78BFA).copy(alpha = 0.26f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.44f),
                Color(0xFF67E8F9).copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.14f)
            )
        }
    )
    val base = modifier
        .clip(shape)
        .background(fill)
        .border(width = 1.dp, brush = border, shape = shape)
    val clickableMod = if (onClick != null) base.clickable(onClick = onClick) else base
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = clickableMod.padding(contentPadding),
            content = content
        )
    }
}
