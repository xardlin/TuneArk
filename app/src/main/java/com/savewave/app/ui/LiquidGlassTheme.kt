package com.savewave.app.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.savewave.app.media.CustomBackgroundStorage
import com.savewave.app.model.AppThemeId
import com.savewave.app.model.CustomThemeBase
import com.savewave.app.model.CustomThemeConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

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
                outline = Color(0x33FFFFFF),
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
            outline = Color(0x33FFFFFF),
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
val LocalLiquidPhase = staticCompositionLocalOf<State<Float>?> { null }
val LocalSubtleAnimations = staticCompositionLocalOf { true }

private const val LIVING_FOG_PERIOD_MS = 64_000L
private const val TWO_PI_F = (2.0 * PI).toFloat()

private const val LIVING_FOG_AGSL = """
uniform float2 uSize;
uniform float  uPhase;
uniform float  uAlphaScale;
uniform float  uIsLight;
uniform float  uAmoled;
uniform float  uOverlayOnly;
uniform float3 uBgTop;
uniform float3 uBgMid;
uniform float3 uBgBot;
uniform float3 uGlow1;
uniform float3 uGlow2;
uniform float3 uGlow3;

float2 hashGrad(float2 p) {
    p = fract(p * float2(127.1, 311.7));
    p += dot(p, p + float2(34.5, 12.3));
    float a = fract(p.x * p.y) * 6.2831853;
    return float2(cos(a), sin(a));
}

float smoother5(float edge0, float edge1, float x) {
    float t = clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
}

// 2D Simplex noise with isotropic radial quartic kernel.
float snoise2D(float2 v) {
    const float K1 = 0.366025404;
    const float K2 = 0.211324865;
    float2 i = floor(v + dot(v, float2(K1)));
    float2 x0 = v - i + dot(i, float2(K2));
    float2 i1 = (x0.x > x0.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float2 x1 = x0 - i1 + float2(K2);
    float2 x2 = x0 - 1.0 + float2(2.0 * K2);

    float3 m = max(float3(0.5) - float3(dot(x0, x0), dot(x1, x1), dot(x2, x2)), float3(0.0));
    m = m * m;
    m = m * m;

    float3 g = float3(
        dot(hashGrad(i), x0),
        dot(hashGrad(i + i1), x1),
        dot(hashGrad(i + float2(1.0)), x2)
    );
    return clamp(36.0 * dot(m, g) * 0.5 + 0.5, 0.0, 1.0);
}

// 3 low-frequency silky octaves with soft gain -> organic atmospheric clouding.
float fbm3(float2 p) {
    float2x2 rot = float2x2(0.80, -0.60, 0.60, 0.80);
    float sum = 0.0;
    float amp = 0.56;
    float norm = 0.0;
    float2 q = p;
    for (int i = 0; i < 3; i++) {
        sum += amp * snoise2D(q);
        norm += amp;
        q = rot * (q * 1.85) + float2(11.3, 7.7);
        amp *= 0.42;
    }
    return sum / norm;
}

half4 main(float2 fragCoord) {
    float2 safeSize = max(uSize, float2(1.0, 1.0));
    float2 uv = fragCoord / safeSize;
    float aspect = safeSize.x / safeSize.y;

    // C-infinity quadratic Bezier vertical blend (no derivative kink at uv.y == 0.5).
    float sy = clamp(uv.y, 0.0, 1.0);
    float3 bg = mix(mix(uBgTop, uBgMid, sy), mix(uBgMid, uBgBot, sy), sy);

    float t = uPhase * 6.2831853;
    float2 drift1 = float2(cos(t) + 0.35 * sin(2.0 * t + 0.7), sin(t) + 0.35 * cos(2.0 * t - 0.5)) * 0.16;
    float2 drift2 = float2(cos(t + 2.094395), sin(t + 2.094395)) * 0.13;
    float2 drift3 = float2(cos(t + 4.188790), sin(t + 4.188790)) * 0.10;

    float2 p = (uv - 0.5) * float2(aspect, 1.0) * 1.35 + float2(1.8, 2.2);
    float2 q = float2(
        fbm3(p + drift1),
        fbm3(p + float2(4.7, 1.9) - drift1)
    );
    float2 r = float2(
        fbm3(p + 0.46 * (q - 0.5) + float2(2.1, 5.4) + drift2),
        fbm3(p + 0.46 * (q - 0.5) + float2(7.3, 3.1) - drift2)
    );
    float dens = fbm3(p + 0.30 * (r - 0.5) + drift3);

    float mist = smoother5(0.14, 0.88, dens);
    float wisp = smoother5(0.24, 0.94, 0.55 * r.x + 0.45 * dens);

    float m1 = smoother5(0.16, 0.84, q.x);
    float m2 = smoother5(0.18, 0.86, r.y);
    float3 fogColor = mix(mix(uGlow1, uGlow2, m1), uGlow3, m2 * 0.62);

    float2 vuv = (uv - 0.5) * float2(aspect, 1.0);
    float vig = smoother5(1.15, 0.0, length(vuv)) * 0.32 + 0.68;

    float alpha = clamp(uAlphaScale, 0.0, 1.8);
    if (uOverlayOnly > 0.5) {
        float hazeA = clamp((0.30 * mist + 0.12 * wisp) * alpha * vig, 0.0, 0.44);
        float3 premulRgb = clamp(fogColor, float3(0.0), float3(1.0)) * hazeA;
        return half4(half3(premulRgb), hazeA);
    }

    float3 pearl = mix(fogColor, bg, 0.36);
    float lightK = clamp((0.05 + 0.20 * mist + 0.07 * wisp) * alpha * 1.18, 0.0, 0.30);
    float3 lightRgb = mix(bg, pearl, lightK * vig);

    float3 amoledHaze = fogColor * (0.08 * mist + 0.03 * wisp) * alpha;
    float3 amoledRgb = bg + amoledHaze * vig * (1.0 - bg * 0.70);

    float3 darkFog = fogColor * (0.28 * mist + 0.12 * wisp) * alpha * vig;
    float3 darkRgb = bg + darkFog * (1.0 - bg * 0.82);

    float3 nonLightRgb = mix(darkRgb, amoledRgb, clamp(uAmoled, 0.0, 1.0));
    float3 finalRgb = mix(nonLightRgb, lightRgb, clamp(uIsLight, 0.0, 1.0));

    // Interleaved Gradient Noise dithering prevents 8-bit OLED gradient banding.
    float ign = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
    finalRgb = clamp(finalRgb + (ign - 0.5) * (1.5 / 255.0), float3(0.0), float3(1.0));
    return half4(half3(finalRgb), 1.0);
}
"""

@Composable
private fun rememberLiquidPhaseState(speed: Float): State<Float>? {
    val inInspection = LocalInspectionMode.current
    val owner = LocalLifecycleOwner.current
    val phaseState = remember { mutableFloatStateOf(0.18f) }
    var isStarted by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    val latestSpeed by rememberUpdatedState(if (speed.isFinite()) speed.coerceIn(0f, 1.5f) else 0.35f)

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isStarted = true
                Lifecycle.Event.ON_STOP -> isStarted = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(owner, isStarted, inInspection) {
        if (!isStarted || inInspection) return@LaunchedEffect
        var lastTickNanos = 0L
        var smoothSpeed = latestSpeed
        while (true) {
            val targetSpeed = latestSpeed
            if (targetSpeed <= 0.01f && smoothSpeed <= 0.005f || !ValueAnimator.areAnimatorsEnabled()) {
                smoothSpeed = 0f
                lastTickNanos = 0L
                delay(220L)
                continue
            }
            withFrameNanos { frameNanos ->
                if (lastTickNanos == 0L) {
                    lastTickNanos = frameNanos
                    return@withFrameNanos
                }
                val dt = (frameNanos - lastTickNanos).coerceIn(0L, 100_000_000L)
                lastTickNanos = frameNanos
                val dtSec = dt / 1_000_000_000f
                smoothSpeed += (targetSpeed - smoothSpeed) * (1f - exp(-dtSec * 4.5f))
                if (smoothSpeed > 0.003f) {
                    val periodSec = LIVING_FOG_PERIOD_MS / 1000f
                    val next = phaseState.floatValue + (dtSec * smoothSpeed) / periodSec
                    phaseState.floatValue = next - kotlin.math.floor(next)
                }
            }
        }
    }
    return if (inInspection) null else phaseState
}

fun liquidGlassColorScheme(amoled: Boolean): ColorScheme =
    LiquidGlassPalettes.of(if (amoled) AppThemeId.AMOLED else AppThemeId.AURORA).scheme

@Composable
fun LiquidGlassTheme(
    themeId: AppThemeId,
    customTheme: CustomThemeConfig = CustomThemeConfig(),
    fogSpeed: Float = 0.35f,
    fogIntensity: Float = 0.70f,
    subtleAnimations: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = remember(themeId, customTheme, fogIntensity) {
        val base = LiquidGlassPalettes.of(themeId, customTheme)
        val cleanIntensity = if (fogIntensity.isFinite()) fogIntensity.coerceIn(0f, 1.4f) else 0.70f
        base.copy(glowAlphaScale = base.glowAlphaScale * cleanIntensity)
    }
    val effectiveSpeed = if (subtleAnimations) fogSpeed else 0f
    val liquidPhase = rememberLiquidPhaseState(speed = effectiveSpeed)
    CompositionLocalProvider(
        LocalLiquidPalette provides palette,
        LocalLiquidPhase provides liquidPhase,
        LocalSubtleAnimations provides (subtleAnimations && effectiveSpeed > 0.01f)
    ) {
        MaterialTheme(
            colorScheme = palette.scheme,
            content = content
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun Modifier.livingFogShader(
    pal: LiquidPalette,
    effectiveScale: Float,
    phaseState: State<Float>?,
    overlayOnly: Boolean = false,
    dynamicGlowTint: Pair<Color, Color>? = null
): Modifier {
    val shader = remember { RuntimeShader(LIVING_FOG_AGSL) }
    val brush = remember(shader) { ShaderBrush(shader) }
    val top = pal.backdrop.first()
    val mid = pal.backdrop.getOrNull(pal.backdrop.size / 2) ?: top
    val bot = pal.backdrop.last()
    val blendFactor = when {
        dynamicGlowTint == null || pal.id == AppThemeId.AMOLED -> 0f
        pal.isLight -> 0.16f
        else -> 0.40f
    }
    val targetGlow1 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow1, dynamicGlowTint.first, blendFactor) else pal.glow1
    val targetGlow2 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow2, dynamicGlowTint.second, blendFactor) else pal.glow2
    val targetGlow3 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow3, dynamicGlowTint.first, blendFactor * 0.55f) else pal.glow3
    val animTopState = animateColorAsState(top, tween(650), label = "fogBgTop")
    val animMidState = animateColorAsState(mid, tween(650), label = "fogBgMid")
    val animBotState = animateColorAsState(bot, tween(650), label = "fogBgBot")
    val animGlow1State = animateColorAsState(targetGlow1, tween(650), label = "fogGlow1")
    val animGlow2State = animateColorAsState(targetGlow2, tween(650), label = "fogGlow2")
    val animGlow3State = animateColorAsState(targetGlow3, tween(650), label = "fogGlow3")
    val animAlphaScaleState = animateFloatAsState(effectiveScale, tween(550), label = "fogAlpha")
    val animIsLightState = animateFloatAsState(if (pal.isLight) 1f else 0f, tween(550), label = "fogLight")
    val animAmoledState = animateFloatAsState(if (pal.id == AppThemeId.AMOLED) 1f else 0f, tween(550), label = "fogAmoled")
    val overlayFlag = if (overlayOnly) 1f else 0f
    return this.drawWithCache {
        shader.setFloatUniform("uSize", size.width, size.height)
        shader.setFloatUniform("uOverlayOnly", overlayFlag)
        onDrawBehind {
            val animTop = animTopState.value
            val animMid = animMidState.value
            val animBot = animBotState.value
            val animGlow1 = animGlow1State.value
            val animGlow2 = animGlow2State.value
            val animGlow3 = animGlow3State.value
            shader.setFloatUniform("uAlphaScale", animAlphaScaleState.value)
            shader.setFloatUniform("uIsLight", animIsLightState.value)
            shader.setFloatUniform("uAmoled", animAmoledState.value)
            shader.setFloatUniform("uBgTop", animTop.red, animTop.green, animTop.blue)
            shader.setFloatUniform("uBgMid", animMid.red, animMid.green, animMid.blue)
            shader.setFloatUniform("uBgBot", animBot.red, animBot.green, animBot.blue)
            shader.setFloatUniform("uGlow1", animGlow1.red, animGlow1.green, animGlow1.blue)
            shader.setFloatUniform("uGlow2", animGlow2.red, animGlow2.green, animGlow2.blue)
            shader.setFloatUniform("uGlow3", animGlow3.red, animGlow3.green, animGlow3.blue)
            shader.setFloatUniform("uPhase", phaseState?.value ?: 0f)
            drawRect(brush = brush, size = size)
        }
    }
}

private fun gaussianStops(color: Color, peak: Float): List<Color> = listOf(
    color.copy(alpha = peak),
    color.copy(alpha = peak * 0.78f),
    color.copy(alpha = peak * 0.50f),
    color.copy(alpha = peak * 0.26f),
    color.copy(alpha = peak * 0.09f),
    Color.Transparent
)

private fun Modifier.livingFogFallback(
    pal: LiquidPalette,
    effectiveScale: Float,
    phaseState: State<Float>?,
    dynamicGlowTint: Pair<Color, Color>? = null
): Modifier = drawWithCache {
    val blendFactor = when {
        dynamicGlowTint == null || pal.id == AppThemeId.AMOLED -> 0f
        pal.isLight -> 0.16f
        else -> 0.40f
    }
    val g1 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow1, dynamicGlowTint.first, blendFactor) else pal.glow1
    val g2 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow2, dynamicGlowTint.second, blendFactor) else pal.glow2
    val g3 = if (dynamicGlowTint != null && blendFactor > 0f) lerp(pal.glow3, dynamicGlowTint.first, blendFactor * 0.55f) else pal.glow3
    val a1 = (0.16f * effectiveScale).coerceAtMost(0.26f)
    val a2 = (0.13f * effectiveScale).coerceAtMost(0.22f)
    val a3 = (0.10f * effectiveScale).coerceAtMost(0.16f)
    val c1 = gaussianStops(g1, a1)
    val c2 = gaussianStops(g2, a2)
    val c3 = gaussianStops(g3, a3)
    onDrawBehind {
        val t = (phaseState?.value ?: 0f) * TWO_PI_F
        val p1 = Offset(size.width * (0.20f + 0.04f * cos(t)), size.height * (0.22f + 0.04f * sin(t)))
        val p2 = Offset(size.width * (0.80f + 0.04f * cos(t + TWO_PI_F / 3f)), size.height * (0.74f + 0.04f * sin(t + TWO_PI_F / 3f)))
        val p3 = Offset(size.width * (0.68f + 0.04f * cos(t + TWO_PI_F * 2f / 3f)), size.height * (0.30f + 0.04f * sin(t + TWO_PI_F * 2f / 3f)))
        val r1 = size.maxDimension * 0.95f
        val r2 = size.maxDimension * 0.90f
        val r3 = size.maxDimension * 0.78f
        drawCircle(brush = Brush.radialGradient(c1, center = p1, radius = r1), radius = r1, center = p1)
        drawCircle(brush = Brush.radialGradient(c2, center = p2, radius = r2), radius = r2, center = p2)
        drawCircle(brush = Brush.radialGradient(c3, center = p3, radius = r3), radius = r3, center = p3)
    }
}

/**
 * Adds a soft radial iridescent breathing glow inside the draw pass (no diagonal lines).
 * Use ONLY on backdrop-level, highlighted, or navigation surfaces (never on all list rows).
 */
@Composable
fun Modifier.livingIridescentSheen(
    strength: Float = 1f
): Modifier {
    if (!LocalSubtleAnimations.current || strength <= 0f) return this
    val pal = LocalLiquidPalette.current
    val phaseState = LocalLiquidPhase.current ?: return this
    val baseAlpha = when {
        pal.isLight -> 0.045f * strength
        pal.id == AppThemeId.AMOLED -> 0.022f * strength
        else -> 0.045f * strength * pal.glowAlphaScale.coerceIn(0.4f, 1.25f)
    }
    return this.drawWithCache {
        val colors = listOf(
            pal.glow1.copy(alpha = baseAlpha),
            pal.glow1.copy(alpha = baseAlpha * 0.85f),
            pal.glow2.copy(alpha = baseAlpha * 0.65f),
            pal.glow2.copy(alpha = baseAlpha * 0.38f),
            pal.glow3.copy(alpha = baseAlpha * 0.16f),
            Color.Transparent
        )
        onDrawBehind {
            val t = phaseState.value * TWO_PI_F
            val cx = size.width * (0.5f + 0.14f * cos(t))
            val cy = size.height * (0.5f + 0.12f * sin(t))
            val radius = size.maxDimension * 0.82f
            drawRect(
                brush = Brush.radialGradient(
                    colors = colors,
                    center = Offset(cx, cy),
                    radius = radius
                ),
                size = size
            )
        }
    }
}

@Composable
fun LiquidGlassBackdrop(
    amoled: Boolean = false,
    customBgPath: String? = null,
    customBgDim: Float = 0.45f,
    customBgBlurDp: Float = 0f,
    customBgFogOverlay: Boolean = true,
    dynamicGlowTint: Pair<Color, Color>? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val rawPal = LocalLiquidPalette.current
    val pal = remember(rawPal, amoled) {
        if (amoled && rawPal.id == AppThemeId.AURORA) LiquidGlassPalettes.of(AppThemeId.AMOLED) else rawPal
    }
    val phaseState = LocalLiquidPhase.current
    val effectiveScale = if (pal.id == AppThemeId.AMOLED) pal.glowAlphaScale * 0.30f else pal.glowAlphaScale
    val bgBrush = remember(pal) { Brush.verticalGradient(pal.backdrop) }
    var customBitmap by remember(customBgPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(customBgPath) {
        customBitmap = if (!customBgPath.isNullOrBlank()) {
            withContext(Dispatchers.IO) { CustomBackgroundStorage.loadBitmap(customBgPath, maxEdgePx = 1440) }
        } else null
    }
    val hasCustomPhoto = customBitmap != null && !customBitmap!!.isRecycled
    val photoAlpha by animateFloatAsState(if (hasCustomPhoto) 1f else 0f, tween(450), label = "customBgFade")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
    ) {
        if (hasCustomPhoto) {
            val cleanBlur = customBgBlurDp.coerceIn(0f, 28f)
            val cleanDim = customBgDim.coerceIn(0f, 0.90f)
            val photoMod = when {
                cleanBlur > 0.5f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    Modifier.fillMaxSize().blur(cleanBlur.dp).alpha(photoAlpha)
                cleanBlur > 0.5f ->
                    Modifier.fillMaxSize().alpha(0.84f * photoAlpha)
                else -> Modifier.fillMaxSize().alpha(photoAlpha)
            }
            Image(
                bitmap = customBitmap!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = photoMod
            )
            if (customBgFogOverlay) {
                val overlayFogMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Modifier.fillMaxSize().livingFogShader(pal, (effectiveScale * 0.65f).coerceAtMost(0.85f), phaseState, overlayOnly = true, dynamicGlowTint = dynamicGlowTint)
                } else {
                    Modifier.fillMaxSize().livingFogFallback(pal, effectiveScale * 0.55f, phaseState, dynamicGlowTint = dynamicGlowTint)
                }
                Box(modifier = overlayFogMod)
            }
            if (cleanDim > 0.01f) {
                val scrimTop = (if (pal.isLight) Color.White else pal.backdrop.first()).copy(alpha = (cleanDim * 0.78f).coerceIn(0f, 0.90f))
                val scrimBot = (if (pal.isLight) pal.backdrop.last() else Color.Black).copy(alpha = (cleanDim * 0.95f).coerceIn(0f, 0.92f))
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(scrimTop, scrimBot)))
                )
            }
        } else {
            val fogModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Modifier.fillMaxSize().livingFogShader(pal, effectiveScale, phaseState, overlayOnly = false, dynamicGlowTint = dynamicGlowTint)
            } else {
                Modifier.fillMaxSize().livingFogFallback(pal, effectiveScale, phaseState, dynamicGlowTint = dynamicGlowTint)
            }
            Box(modifier = fogModifier)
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
    val fill = remember(pal, highlight) {
        Brush.verticalGradient(if (highlight) pal.cardHighlightFill else pal.cardFill)
    }
    val base = modifier
        .clip(shape)
        .background(fill)
    val polished = if (highlight) {
        val border = remember(pal) { Brush.linearGradient(pal.cardHighlightBorder) }
        base
            .border(width = 0.75.dp, brush = border, shape = shape)
            .livingIridescentSheen(strength = 1f)
    } else {
        base
    }
    val clickableMod = if (onClick != null) polished.clickable(onClick = onClick) else polished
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
