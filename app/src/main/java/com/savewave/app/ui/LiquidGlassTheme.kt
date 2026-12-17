package com.savewave.app.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AppThemeId

@Immutable
data class LiquidPalette(
    val id: AppThemeId,
    val isLight: Boolean,
    val scheme: ColorScheme,
    val backdrop: List<Color>,
    val glow1: Color,
    val glow2: Color,
    val glow3: Color,
    val glowAlphaScale: Float,
    val cardFill: List<Color>,
    val cardHighlightFill: List<Color>,
    val cardBorder: List<Color>,
    val cardHighlightBorder: List<Color>,
    val navFill: List<Color>,
    val navBorder: List<Color>,
    val pillFill: List<Color>,
    val pillSelectedFill: List<Color>,
    val accent: Color,
    val swatch: List<Color>
)

object LiquidGlassPalettes {
    private val AURORA = darkPalette(
        id = AppThemeId.AURORA,
        primary = Color(0xFF67E8F9),
        onPrimary = Color(0xFF002028),
        secondary = Color(0xFFA78BFA),
        onSecondary = Color(0xFF1D113B),
        bgStops = listOf(Color(0xFF070814), Color(0xFF0E1328), Color(0xFF071622)),
        surface = Color(0xFF0B0E1D),
        surfaceContainer = Color(0xF012182B),
        surfaceHigh = Color(0xFF182038),
        glow1 = Color(0xFF7C3AED),
        glow2 = Color(0xFF06B6D4),
        glow3 = Color(0xFFEC4899),
        alphaScale = 1.15f
    )

    private val AMOLED = darkPalette(
        id = AppThemeId.AMOLED,
        primary = Color(0xFF67E8F9),
        onPrimary = Color(0xFF002028),
        secondary = Color(0xFFA78BFA),
        onSecondary = Color(0xFF1D113B),
        bgStops = listOf(Color.Black, Color(0xFF03040A), Color.Black),
        surface = Color(0xFF050508),
        surfaceContainer = Color(0xF20B0D16),
        surfaceHigh = Color(0xFF121624),
        glow1 = Color(0xFF7C3AED),
        glow2 = Color(0xFF06B6D4),
        glow3 = Color(0xFFEC4899),
        alphaScale = 0.55f
    )

    private val MIDNIGHT = darkPalette(
        id = AppThemeId.MIDNIGHT,
        primary = Color(0xFF60A5FA),
        onPrimary = Color(0xFF041936),
        secondary = Color(0xFF818CF8),
        onSecondary = Color(0xFF11153F),
        bgStops = listOf(Color(0xFF060E24), Color(0xFF0F204D), Color(0xFF071430)),
        surface = Color(0xFF0C1838),
        surfaceContainer = Color(0xF013224A),
        surfaceHigh = Color(0xFF1A2D5C),
        glow1 = Color(0xFF2563EB),
        glow2 = Color(0xFF38BDF8),
        glow3 = Color(0xFF6366F1),
        alphaScale = 1.05f
    )

    private val EMERALD = darkPalette(
        id = AppThemeId.EMERALD,
        primary = Color(0xFF4ADE80),
        onPrimary = Color(0xFF032312),
        secondary = Color(0xFF2DD4BF),
        onSecondary = Color(0xFF032421),
        bgStops = listOf(Color(0xFF04120D), Color(0xFF0A271E), Color(0xFF041612)),
        surface = Color(0xFF091E17),
        surfaceContainer = Color(0xF00F2C22),
        surfaceHigh = Color(0xFF153B2E),
        glow1 = Color(0xFF10B981),
        glow2 = Color(0xFF14B8A6),
        glow3 = Color(0xFF84CC16),
        alphaScale = 0.95f
    )

    private val SUNSET = darkPalette(
        id = AppThemeId.SUNSET,
        primary = Color(0xFFFDBA74),
        onPrimary = Color(0xFF2D1202),
        secondary = Color(0xFFF472B6),
        onSecondary = Color(0xFF340B22),
        bgStops = listOf(Color(0xFF160912), Color(0xFF2D1226), Color(0xFF1A0B14)),
        surface = Color(0xFF1C0F1C),
        surfaceContainer = Color(0xF02B162B),
        surfaceHigh = Color(0xFF3A1E38),
        glow1 = Color(0xFFF97316),
        glow2 = Color(0xFFEC4899),
        glow3 = Color(0xFFA855F7),
        alphaScale = 1.0f
    )

    private val DAYLIGHT = LiquidPalette(
        id = AppThemeId.DAYLIGHT,
        isLight = true,
        scheme = lightColorScheme(
            primary = Color(0xFF1D4ED8),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFDBEAFE),
            onPrimaryContainer = Color(0xFF0F265C),
            secondary = Color(0xFF7C3AED),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFEDE9FE),
            onSecondaryContainer = Color(0xFF2E1065),
            background = Color(0xFFF2F6FF),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFE2E8F0),
            surfaceContainer = Color(0xF5FFFFFF),
            surfaceContainerHigh = Color(0xFFF1F5F9),
            onBackground = Color(0xFF0F172A),
            onSurface = Color(0xFF0F172A),
            onSurfaceVariant = Color(0xFF334155),
            outline = Color(0x471E293B),
            error = Color(0xFFDC2626),
            onError = Color.White
        ),
        backdrop = listOf(Color(0xFFEBF2FF), Color(0xFFF5F3FF), Color(0xFFE6F4FA)),
        glow1 = Color(0xFF93C5FD),
        glow2 = Color(0xFFC4B5FD),
        glow3 = Color(0xFFFBCFE8),
        glowAlphaScale = 0.28f,
        cardFill = listOf(Color.White.copy(alpha = 0.86f), Color(0xFFF8FAFC).copy(alpha = 0.78f), Color.White.copy(alpha = 0.84f)),
        cardHighlightFill = listOf(Color(0xFFDBEAFE).copy(alpha = 0.90f), Color.White.copy(alpha = 0.88f), Color(0xFFEDE9FE).copy(alpha = 0.85f)),
        cardBorder = listOf(Color(0xFF1E293B).copy(alpha = 0.16f), Color(0xFF2563EB).copy(alpha = 0.18f), Color(0xFF1E293B).copy(alpha = 0.10f)),
        cardHighlightBorder = listOf(Color(0xFF1D4ED8).copy(alpha = 0.36f), Color(0xFF7C3AED).copy(alpha = 0.24f), Color(0xFF1E293B).copy(alpha = 0.16f)),
        navFill = listOf(Color.White.copy(alpha = 0.92f), Color(0xFFF1F5F9).copy(alpha = 0.94f)),
        navBorder = listOf(Color(0xFF1E293B).copy(alpha = 0.18f), Color(0xFF2563EB).copy(alpha = 0.24f), Color(0xFF1E293B).copy(alpha = 0.12f)),
        pillFill = listOf(Color.White.copy(alpha = 0.80f), Color(0xFFE2E8F0).copy(alpha = 0.68f)),
        pillSelectedFill = listOf(Color(0xFF2563EB).copy(alpha = 0.20f), Color(0xFF7C3AED).copy(alpha = 0.18f)),
        accent = Color(0xFF1D4ED8),
        swatch = listOf(Color(0xFFDBEAFE), Color(0xFFF5F3FF), Color(0xFF2563EB))
    )

    fun of(id: AppThemeId): LiquidPalette = when (id) {
        AppThemeId.AURORA -> AURORA
        AppThemeId.AMOLED -> AMOLED
        AppThemeId.MIDNIGHT -> MIDNIGHT
        AppThemeId.EMERALD -> EMERALD
        AppThemeId.SUNSET -> SUNSET
        AppThemeId.DAYLIGHT -> DAYLIGHT
    }

    private fun darkPalette(
        id: AppThemeId,
        primary: Color,
        onPrimary: Color,
        secondary: Color,
        onSecondary: Color,
        bgStops: List<Color>,
        surface: Color,
        surfaceContainer: Color,
        surfaceHigh: Color,
        glow1: Color,
        glow2: Color,
        glow3: Color,
        alphaScale: Float
    ): LiquidPalette = LiquidPalette(
        id = id,
        isLight = false,
        scheme = darkColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primary.copy(alpha = 0.24f),
            onPrimaryContainer = Color(0xFFEAF7FF),
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = secondary.copy(alpha = 0.24f),
            onSecondaryContainer = Color(0xFFF1EDFF),
            background = bgStops.first(),
            surface = surface,
            surfaceVariant = Color(0x24FFFFFF),
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceHigh,
            onBackground = Color(0xFFF6F8FF),
            onSurface = Color(0xFFF6F8FF),
            onSurfaceVariant = Color(0xFFC8D3E8),
            outline = Color(0x5CFFFFFF),
            error = Color(0xFFFF6B8B),
            onError = Color(0xFF280510)
        ),
        backdrop = bgStops,
        glow1 = glow1,
        glow2 = glow2,
        glow3 = glow3,
        glowAlphaScale = alphaScale,
        cardFill = listOf(Color.White.copy(alpha = 0.15f), surfaceHigh.copy(alpha = 0.52f), surface.copy(alpha = 0.36f)),
        cardHighlightFill = listOf(primary.copy(alpha = 0.22f), surfaceHigh.copy(alpha = 0.54f), glow1.copy(alpha = 0.18f)),
        cardBorder = listOf(Color.White.copy(alpha = 0.42f), primary.copy(alpha = 0.22f), Color.White.copy(alpha = 0.12f)),
        cardHighlightBorder = listOf(Color.White.copy(alpha = 0.56f), primary.copy(alpha = 0.46f), secondary.copy(alpha = 0.26f)),
        navFill = listOf(surfaceHigh.copy(alpha = 0.62f), surface.copy(alpha = 0.68f)),
        navBorder = listOf(Color.White.copy(alpha = 0.42f), primary.copy(alpha = 0.28f), Color.White.copy(alpha = 0.14f)),
        pillFill = listOf(Color.White.copy(alpha = 0.11f), surfaceHigh.copy(alpha = 0.48f)),
        pillSelectedFill = listOf(primary.copy(alpha = 0.28f), glow1.copy(alpha = 0.30f)),
        accent = primary,
        swatch = listOf(bgStops[1], glow1, primary)
    )
}

val LocalLiquidPalette = staticCompositionLocalOf { LiquidGlassPalettes.of(AppThemeId.AURORA) }

fun liquidGlassColorScheme(amoled: Boolean): ColorScheme =
    LiquidGlassPalettes.of(if (amoled) AppThemeId.AMOLED else AppThemeId.AURORA).scheme

@Composable
fun LiquidGlassTheme(
    themeId: AppThemeId,
    content: @Composable () -> Unit
) {
    val palette = remember(themeId) { LiquidGlassPalettes.of(themeId) }
    CompositionLocalProvider(LocalLiquidPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.scheme,
            content = content
        )
    }
}

@Composable
fun LiquidGlassBackdrop(
    amoled: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val pal = LocalLiquidPalette.current
    val bgBrush = if (amoled && pal.id == AppThemeId.AURORA) {
        Brush.verticalGradient(LiquidGlassPalettes.of(AppThemeId.AMOLED).backdrop)
    } else {
        Brush.verticalGradient(pal.backdrop)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
    ) {
        val glowMod = if (!pal.isLight && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Modifier.fillMaxSize().blur(40.dp)
        } else {
            Modifier.fillMaxSize()
        }
        val alphaScale = pal.glowAlphaScale
        Canvas(modifier = glowMod) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(pal.glow1.copy(alpha = (0.34f * alphaScale).coerceAtMost(0.55f)), Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.12f),
                    radius = size.minDimension * 0.72f
                ),
                radius = size.minDimension * 0.72f,
                center = Offset(size.width * 0.14f, size.height * 0.12f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(pal.glow2.copy(alpha = (0.28f * alphaScale).coerceAtMost(0.50f)), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.70f),
                    radius = size.minDimension * 0.66f
                ),
                radius = size.minDimension * 0.66f,
                center = Offset(size.width * 0.88f, size.height * 0.70f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(pal.glow3.copy(alpha = (0.16f * alphaScale).coerceAtMost(0.32f)), Color.Transparent),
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
    val pal = LocalLiquidPalette.current
    val shape = RoundedCornerShape(cornerRadius)
    val fill = Brush.verticalGradient(if (highlight) pal.cardHighlightFill else pal.cardFill)
    val border = Brush.linearGradient(if (highlight) pal.cardHighlightBorder else pal.cardBorder)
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

@Composable
fun ThemeSwatchRow(
    selected: AppThemeId,
    onSelect: (AppThemeId) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AppThemeId.entries.forEach { id ->
            val pal = remember(id) { LiquidGlassPalettes.of(id) }
            val isSel = selected == id
            val shape = RoundedCornerShape(14.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(78.dp)
                    .clip(shape)
                    .border(
                        width = if (isSel) 2.dp else 1.dp,
                        color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                        shape = shape
                    )
                    .clickable { onSelect(id) }
                    .padding(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.verticalGradient(pal.backdrop))
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(pal.glow1)
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(5.dp)
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(pal.accent)
                    )
                    if (isSel) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = if (pal.isLight) Color(0xFF0F172A) else Color.White,
                            modifier = Modifier.align(Alignment.Center).size(16.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = id.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
