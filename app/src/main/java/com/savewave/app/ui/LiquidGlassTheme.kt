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
import androidx.compose.material.icons.filled.Edit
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CustomThemeBase
import com.savewave.app.model.CustomThemeConfig
import kotlin.math.pow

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
        cardBorder = listOf(Color(0xFF1E293B).copy(alpha = 0.09f), Color(0xFF2563EB).copy(alpha = 0.10f), Color(0xFF1E293B).copy(alpha = 0.05f)),
        cardHighlightBorder = listOf(Color(0xFF1D4ED8).copy(alpha = 0.30f), Color(0xFF7C3AED).copy(alpha = 0.20f), Color(0xFF1E293B).copy(alpha = 0.12f)),
        navFill = listOf(Color.White.copy(alpha = 0.92f), Color(0xFFF1F5F9).copy(alpha = 0.94f)),
        navBorder = listOf(Color(0xFF1E293B).copy(alpha = 0.11f), Color(0xFF2563EB).copy(alpha = 0.14f), Color(0xFF1E293B).copy(alpha = 0.07f)),
        pillFill = listOf(Color.White.copy(alpha = 0.80f), Color(0xFFE2E8F0).copy(alpha = 0.68f)),
        pillSelectedFill = listOf(Color(0xFF2563EB).copy(alpha = 0.20f), Color(0xFF7C3AED).copy(alpha = 0.18f)),
        accent = Color(0xFF1D4ED8),
        swatch = listOf(Color(0xFFDBEAFE), Color(0xFFF5F3FF), Color(0xFF2563EB))
    )

    fun of(id: AppThemeId, custom: CustomThemeConfig? = null): LiquidPalette = when (id) {
        AppThemeId.AURORA -> AURORA
        AppThemeId.AMOLED -> AMOLED
        AppThemeId.MIDNIGHT -> MIDNIGHT
        AppThemeId.EMERALD -> EMERALD
        AppThemeId.SUNSET -> SUNSET
        AppThemeId.DAYLIGHT -> DAYLIGHT
        AppThemeId.CUSTOM -> customPalette((custom ?: CustomThemeConfig()).sanitized())
    }

    object ColorMath {
        private fun linear(c: Float): Float = if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

        fun luminance(argb: Int): Float {
            val r = linear(((argb shr 16) and 0xFF) / 255f)
            val g = linear(((argb shr 8) and 0xFF) / 255f)
            val b = linear((argb and 0xFF) / 255f)
            return 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        fun contrast(a: Int, b: Int): Float {
            val la = luminance(a)
            val lb = luminance(b)
            return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
        }

        fun readableOn(bgArgb: Int): Int {
            val white = 0xFFFFFFFF.toInt()
            val ink = 0xFF0A0F1A.toInt()
            val black = 0xFF000000.toInt()
            val cw = contrast(bgArgb, white)
            val ci = contrast(bgArgb, ink)
            if (cw >= 4.5f || ci >= 4.5f) return if (cw >= ci) white else ink
            return if (cw >= contrast(bgArgb, black)) white else black
        }

        fun blend(a: Int, b: Int, ratioB: Float): Int {
            val t = ratioB.coerceIn(0f, 1f)
            val r = (((a shr 16) and 0xFF) * (1f - t) + ((b shr 16) and 0xFF) * t).toInt().coerceIn(0, 255)
            val g = (((a shr 8) and 0xFF) * (1f - t) + ((b shr 8) and 0xFF) * t).toInt().coerceIn(0, 255)
            val bl = ((a and 0xFF) * (1f - t) + (b and 0xFF) * t).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }

    private fun customPalette(rawCfg: CustomThemeConfig): LiquidPalette {
        val cfg = rawCfg.sanitized()
        val isLight = cfg.base == CustomThemeBase.LIGHT
        val isAmoled = cfg.base == CustomThemeBase.AMOLED
        val bgBase = when (cfg.base) {
            CustomThemeBase.AMOLED -> ColorMath.blend(0xFF000000.toInt(), cfg.backgroundArgb, 0.14f)
            CustomThemeBase.LIGHT -> ColorMath.blend(0xFFF6F8FF.toInt(), cfg.backgroundArgb, 0.25f)
            CustomThemeBase.DARK -> ColorMath.blend(0xFF080C18.toInt(), cfg.backgroundArgb, 0.72f)
        }
        val bgMid = when (cfg.base) {
            CustomThemeBase.AMOLED -> ColorMath.blend(0xFF03050C.toInt(), cfg.glowArgb, 0.08f)
            CustomThemeBase.LIGHT -> ColorMath.blend(0xFFFFFFFF.toInt(), cfg.secondaryArgb, 0.12f)
            CustomThemeBase.DARK -> ColorMath.blend(bgBase, cfg.glowArgb, 0.20f)
        }
        val bgEnd = when (cfg.base) {
            CustomThemeBase.AMOLED -> 0xFF000000.toInt()
            CustomThemeBase.LIGHT -> ColorMath.blend(0xFFEEF4FF.toInt(), cfg.primaryArgb, 0.10f)
            CustomThemeBase.DARK -> ColorMath.blend(bgBase, cfg.primaryArgb, 0.12f)
        }
        val surfaceInt = if (isLight) 0xFFFFFFFF.toInt() else ColorMath.blend(bgBase, 0xFF141B30.toInt(), 0.28f)
        val surfaceHighInt = if (isLight) ColorMath.blend(0xFFF1F5F9.toInt(), cfg.primaryArgb, 0.08f) else ColorMath.blend(surfaceInt, 0xFFFFFFFF.toInt(), 0.08f)
        val rawPrimary = cfg.primaryArgb
        val primaryInt = if (isLight && ColorMath.contrast(rawPrimary, surfaceInt) < 3.6f) {
            ColorMath.blend(rawPrimary, 0xFF0F172A.toInt(), 0.45f)
        } else if (!isLight && ColorMath.contrast(rawPrimary, surfaceInt) < 3.8f) {
            ColorMath.blend(rawPrimary, 0xFFFFFFFF.toInt(), 0.45f)
        } else rawPrimary
        val primary = Color(primaryInt)
        val secondary = Color(cfg.secondaryArgb)
        val glow1 = Color(cfg.glowArgb)
        val glow2 = primary
        val glow3 = secondary
        val onBg = Color(if (isLight) 0xFF0F172A.toInt() else ColorMath.readableOn(bgBase))
        val onSurf = Color(if (isLight) 0xFF0F172A.toInt() else ColorMath.readableOn(surfaceInt))
        val onSurfVar = if (isLight) Color(0xFF334155) else onSurf.copy(alpha = 0.78f)
        val scheme = if (isLight) {
            lightColorScheme(
                primary = primary,
                onPrimary = Color(ColorMath.readableOn(primaryInt)),
                primaryContainer = primary.copy(alpha = 0.18f),
                onPrimaryContainer = Color(0xFF0F172A),
                secondary = secondary,
                onSecondary = Color(ColorMath.readableOn(cfg.secondaryArgb)),
                secondaryContainer = secondary.copy(alpha = 0.18f),
                onSecondaryContainer = Color(0xFF0F172A),
                background = Color(bgBase),
                surface = Color(surfaceInt),
                surfaceVariant = Color(0xFFE2E8F0),
                surfaceContainer = Color.White.copy(alpha = 0.94f),
                surfaceContainerHigh = Color(surfaceHighInt),
                onBackground = onBg,
                onSurface = onSurf,
                onSurfaceVariant = onSurfVar,
                outline = Color(0x471E293B),
                error = Color(0xFFDC2626),
                onError = Color.White
            )
        } else {
            darkColorScheme(
                primary = primary,
                onPrimary = Color(ColorMath.readableOn(primaryInt)),
                primaryContainer = primary.copy(alpha = 0.24f),
                onPrimaryContainer = Color(0xFFF6F8FF),
                secondary = secondary,
                onSecondary = Color(ColorMath.readableOn(cfg.secondaryArgb)),
                secondaryContainer = secondary.copy(alpha = 0.24f),
                onSecondaryContainer = Color(0xFFF6F8FF),
                background = Color(bgBase),
                surface = Color(surfaceInt),
                surfaceVariant = Color(0x24FFFFFF),
                surfaceContainer = Color(surfaceInt).copy(alpha = 0.94f),
                surfaceContainerHigh = Color(surfaceHighInt),
                onBackground = onBg,
                onSurface = onSurf,
                onSurfaceVariant = onSurfVar,
                outline = Color(0x5CFFFFFF),
                error = Color(0xFFFF6B8B),
                onError = Color(0xFF280510)
            )
        }
        val op = cfg.cardOpacity
        val cardFill = if (isLight) {
            listOf(Color.White.copy(alpha = op.coerceAtLeast(0.65f)), Color(surfaceHighInt).copy(alpha = (op * 0.9f).coerceAtLeast(0.55f)), Color.White.copy(alpha = op.coerceAtLeast(0.65f)))
        } else {
            listOf(Color.White.copy(alpha = (op * 0.28f).coerceAtMost(0.24f)), Color(surfaceHighInt).copy(alpha = op), Color(surfaceInt).copy(alpha = (op * 0.72f).coerceIn(0.15f, 0.78f)))
        }
        val cardBorder = if (isLight) {
            listOf(Color(0xFF1E293B).copy(alpha = 0.18f), primary.copy(alpha = 0.24f), Color(0xFF1E293B).copy(alpha = 0.10f))
        } else {
            listOf(Color.White.copy(alpha = 0.18f), primary.copy(alpha = 0.12f), Color.White.copy(alpha = 0.05f))
        }
        val baseGlowScale = when (cfg.base) {
            CustomThemeBase.AMOLED -> 0.55f
            CustomThemeBase.LIGHT -> 0.30f
            CustomThemeBase.DARK -> 1.0f
        }
        return LiquidPalette(
            id = AppThemeId.CUSTOM,
            isLight = isLight,
            scheme = scheme,
            backdrop = listOf(Color(bgBase), Color(bgMid), Color(bgEnd)),
            glow1 = glow1,
            glow2 = glow2,
            glow3 = glow3,
            glowAlphaScale = cfg.glowIntensity * baseGlowScale,
            cardFill = cardFill,
            cardHighlightFill = listOf(primary.copy(alpha = if (isLight) 0.22f else 0.24f), Color(surfaceHighInt).copy(alpha = op), glow1.copy(alpha = 0.20f)),
            cardBorder = cardBorder,
            cardHighlightBorder = listOf(if (isLight) primary.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.56f), primary.copy(alpha = 0.48f), secondary.copy(alpha = 0.28f)),
            navFill = if (isLight) listOf(Color.White.copy(alpha = 0.94f), Color(surfaceHighInt).copy(alpha = 0.95f)) else listOf(Color(surfaceHighInt).copy(alpha = 0.72f), Color(surfaceInt).copy(alpha = 0.80f)),
            navBorder = cardBorder,
            pillFill = if (isLight) listOf(Color.White.copy(alpha = 0.82f), Color(0xFFE2E8F0).copy(alpha = 0.72f)) else listOf(Color.White.copy(alpha = 0.12f), Color(surfaceHighInt).copy(alpha = 0.52f)),
            pillSelectedFill = listOf(primary.copy(alpha = 0.28f), glow1.copy(alpha = 0.30f)),
            accent = primary,
            swatch = listOf(Color(bgMid), glow1, primary)
        )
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
        cardBorder = listOf(Color.White.copy(alpha = 0.18f), primary.copy(alpha = 0.10f), Color.White.copy(alpha = 0.05f)),
        cardHighlightBorder = listOf(Color.White.copy(alpha = 0.40f), primary.copy(alpha = 0.36f), secondary.copy(alpha = 0.20f)),
        navFill = listOf(surfaceHigh.copy(alpha = 0.62f), surface.copy(alpha = 0.68f)),
        navBorder = listOf(Color.White.copy(alpha = 0.22f), primary.copy(alpha = 0.14f), Color.White.copy(alpha = 0.07f)),
        pillFill = listOf(Color.White.copy(alpha = 0.11f), surfaceHigh.copy(alpha = 0.48f)),
        pillSelectedFill = listOf(primary.copy(alpha = 0.28f), glow1.copy(alpha = 0.30f)),
        accent = primary,
        swatch = listOf(bgStops[1], glow1, primary)
    )
}

val LocalLiquidPalette = compositionLocalOf { LiquidGlassPalettes.of(AppThemeId.AURORA) }

fun liquidGlassColorScheme(amoled: Boolean): ColorScheme =
    LiquidGlassPalettes.of(if (amoled) AppThemeId.AMOLED else AppThemeId.AURORA).scheme

@Composable
fun LiquidGlassTheme(
    themeId: AppThemeId,
    customTheme: CustomThemeConfig = CustomThemeConfig(),
    content: @Composable () -> Unit
) {
    val palette = remember(themeId, customTheme) { LiquidGlassPalettes.of(themeId, customTheme) }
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
        .border(width = if (highlight) 0.85.dp else 0.6.dp, brush = border, shape = shape)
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
    modifier: Modifier = Modifier,
    customTheme: CustomThemeConfig = CustomThemeConfig(),
    onOpenCustomEditor: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AppThemeId.entries.forEach { id ->
            val pal = remember(id, customTheme) { LiquidGlassPalettes.of(id, customTheme) }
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
                    .clickable {
                        if (id == AppThemeId.CUSTOM && onOpenCustomEditor != null) {
                            onOpenCustomEditor()
                        } else {
                            onSelect(id)
                        }
                    }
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
                    if (id == AppThemeId.CUSTOM) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Настроить цвета",
                            tint = if (pal.isLight) Color(0xFF0F172A) else Color.White,
                            modifier = Modifier.align(Alignment.Center).size(15.dp)
                        )
                    } else if (isSel) {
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
