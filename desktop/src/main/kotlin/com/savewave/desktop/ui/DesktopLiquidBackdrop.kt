package com.savewave.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.savewave.app.model.AppThemeId
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

private const val DESKTOP_FOG_SKSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float3 uBgTop;
uniform float3 uBgMid;
uniform float3 uBgBot;
uniform float3 uGlow1;
uniform float3 uGlow2;
uniform float3 uGlow3;
uniform float uAlphaScale;
uniform float uAmoled;
uniform float uIsLight;

half4 main(float2 fragCoord) {
    float2 safeRes = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / safeRes;
    float aspect = safeRes.x / safeRes.y;
    float sy = clamp(uv.y, 0.0, 1.0);
    float3 bg = mix(mix(uBgTop, uBgMid, sy), mix(uBgMid, uBgBot, sy), sy);

    float t = iTime * 0.24;
    float2 p = (uv - 0.5) * float2(min(aspect, 1.75), 1.0);

    // Silky two-layer domain warp for an organic dual-color flowing curtain
    float2 w = p + 0.17 * float2(
        sin(p.y * 2.3 + t * 0.85) + 0.50 * cos(p.x * 1.8 - t * 0.65),
        cos(p.x * 2.1 - t * 0.75) + 0.50 * sin(p.y * 2.0 + t * 0.60)
    );
    w += 0.055 * float2(
        sin(w.y * 4.6 - t * 1.10),
        cos(w.x * 4.3 + t * 1.00)
    );

    // Distinct diagonal two-color split with curved organic boundary
    float axis = w.x * 0.72 + w.y * 0.58 + 0.14 * sin(w.x * 2.4 - w.y * 1.9 + t * 0.55);
    float band = smoothstep(-0.54, 0.54, axis);
    float plume = 0.58 + 0.42 * sin(w.x * 2.1 - w.y * 2.4 + t * 0.70);
    float seam = exp(-axis * axis * 3.6);
    float vig = 1.0 - 0.16 * clamp(length(uv - 0.5) * 1.4, 0.0, 1.0);

    float alpha = clamp(uAlphaScale, 0.0, 1.5);
    float3 dualCol = mix(uGlow1, uGlow2, band);
    float3 veil = (dualCol * (0.48 + 0.24 * plume) + mix(dualCol, uGlow3, 0.45) * (seam * 0.20)) * alpha * vig;
    veil = veil / (1.0 + 0.42 * veil);

    float3 darkCol = 1.0 - (1.0 - bg) * (1.0 - clamp(veil * 0.88, float3(0.0), float3(0.76)));
    float3 amoledCol = 1.0 - (1.0 - bg) * (1.0 - clamp(veil * 0.42, float3(0.0), float3(0.40)));
    float3 lightCol = mix(bg, mix(bg, dualCol, 0.28 + 0.10 * seam), clamp(alpha * 0.85, 0.0, 0.90));

    float3 col = mix(mix(darkCol, amoledCol, clamp(uAmoled, 0.0, 1.0)), lightCol, clamp(uIsLight, 0.0, 1.0));
    float ign = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
    col = clamp(col + (ign - 0.5) * (1.2 / 255.0), float3(0.0), float3(1.0));
    return half4(half3(col), 1.0);
}
"""

data class DesktopPalette(
    val bgTop: Color,
    val bgMid: Color,
    val bgBot: Color,
    val glow1: Color,
    val glow2: Color,
    val glow3: Color,
    val cardFill: Color,
    val cardBorder: Color,
    val isAmoled: Boolean = false,
    val isLight: Boolean = false,
    val colorScheme: ColorScheme
)

val LocalDesktopPalette = compositionLocalOf { desktopPaletteFor(AppThemeId.AURORA) }

fun desktopPaletteFor(theme: AppThemeId): DesktopPalette = when (theme) {
    AppThemeId.AMOLED -> DesktopPalette(
        Color(0xFF000000), Color(0xFF020408), Color(0xFF000000),
        Color(0xFF7C3AED), Color(0xFF06B6D4), Color(0xFFEC4899),
        Color(0xC2090D16), Color(0x3D94A3B8), isAmoled = true,
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8), onPrimary = Color(0xFF04131F),
            secondary = Color(0xFFA78BFA), onSecondary = Color(0xFF140926),
            background = Color(0xFF000000), onBackground = Color(0xFFF1F5F9),
            surface = Color(0xFF090D16), onSurface = Color(0xFFF1F5F9),
            surfaceVariant = Color(0xFF131B2E), onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF334155), error = Color(0xFFF87171), onError = Color(0xFF2B0707)
        )
    )
    AppThemeId.MIDNIGHT -> DesktopPalette(
        Color(0xFF060C1A), Color(0xFF0B1632), Color(0xFF050A15),
        Color(0xFF2563EB), Color(0xFF9333EA), Color(0xFF38BDF8),
        Color(0x990D1932), Color(0x4260A5FA),
        colorScheme = darkColorScheme(
            primary = Color(0xFF60A5FA), onPrimary = Color(0xFF07152B),
            secondary = Color(0xFF38BDF8), onSecondary = Color(0xFF061B26),
            background = Color(0xFF060C1A), onBackground = Color(0xFFF1F5F9),
            surface = Color(0xFF0D1830), onSurface = Color(0xFFF1F5F9),
            surfaceVariant = Color(0xFF172748), onSurfaceVariant = Color(0xFFA5B4FC),
            outline = Color(0xFF3B5284), error = Color(0xFFF87171), onError = Color(0xFF2B0707)
        )
    )
    AppThemeId.EMERALD -> DesktopPalette(
        Color(0xFF041410), Color(0xFF08241C), Color(0xFF04120E),
        Color(0xFF059669), Color(0xFF06B6D4), Color(0xFF84CC16),
        Color(0x990B221B), Color(0x4234D399),
        colorScheme = darkColorScheme(
            primary = Color(0xFF34D399), onPrimary = Color(0xFF032117),
            secondary = Color(0xFF2DD4BF), onSecondary = Color(0xFF031F1C),
            background = Color(0xFF041410), onBackground = Color(0xFFECFDF5),
            surface = Color(0xFF0B221B), onSurface = Color(0xFFECFDF5),
            surfaceVariant = Color(0xFF133329), onSurfaceVariant = Color(0xFF86EFAC),
            outline = Color(0xFF275B4B), error = Color(0xFFF87171), onError = Color(0xFF2B0707)
        )
    )
    AppThemeId.SUNSET -> DesktopPalette(
        Color(0xFF180812), Color(0xFF291020), Color(0xFF130816),
        Color(0xFFF43F5E), Color(0xFFF59E0B), Color(0xFFA855F7),
        Color(0x9926111F), Color(0x42FB7185),
        colorScheme = darkColorScheme(
            primary = Color(0xFFFB7185), onPrimary = Color(0xFF2D0711),
            secondary = Color(0xFFFBBF24), onSecondary = Color(0xFF291A02),
            background = Color(0xFF180812), onBackground = Color(0xFFFFF1F2),
            surface = Color(0xFF26111F), onSurface = Color(0xFFFFF1F2),
            surfaceVariant = Color(0xFF39192E), onSurfaceVariant = Color(0xFFFDA4AF),
            outline = Color(0xFF642C4A), error = Color(0xFFF87171), onError = Color(0xFF2B0707)
        )
    )
    AppThemeId.DAYLIGHT -> DesktopPalette(
        Color(0xFFF1F5F9), Color(0xFFE2E8F0), Color(0xFFEEF2FF),
        Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFFF472B6),
        Color(0xC8FFFFFF), Color(0x2E0F172A), isLight = true,
        colorScheme = lightColorScheme(
            primary = Color(0xFF0284C7), onPrimary = Color(0xFFFFFFFF),
            secondary = Color(0xFF6366F1), onSecondary = Color(0xFFFFFFFF),
            background = Color(0xFFF1F5F9), onBackground = Color(0xFF0F172A),
            surface = Color(0xFFFFFFFF), onSurface = Color(0xFF0F172A),
            surfaceVariant = Color(0xFFE2E8F0), onSurfaceVariant = Color(0xFF475569),
            outline = Color(0xFFCBD5E1), error = Color(0xFFDC2626), onError = Color(0xFFFFFFFF)
        )
    )
    AppThemeId.AURORA, AppThemeId.CUSTOM -> DesktopPalette(
        Color(0xFF080A16), Color(0xFF0E1428), Color(0xFF071624),
        Color(0xFF7C3AED), Color(0xFF06B6D4), Color(0xFFEC4899),
        Color(0x9C11192D), Color(0x3D94A3B8),
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8), onPrimary = Color(0xFF041522),
            secondary = Color(0xFFA78BFA), onSecondary = Color(0xFF150A28),
            background = Color(0xFF080A16), onBackground = Color(0xFFF1F5F9),
            surface = Color(0xFF101828), onSurface = Color(0xFFF1F5F9),
            surfaceVariant = Color(0xFF1A253C), onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF334155), error = Color(0xFFF87171), onError = Color(0xFF2B0707)
        )
    )
}

@Composable
fun DesktopLiquidBackdrop(
    themeId: AppThemeId = AppThemeId.AURORA,
    fogSpeed: Float = 0.35f,
    fogIntensity: Float = 0.70f,
    dynamicGlowTint: Pair<Color, Color>? = null,
    animateFog: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val pal = remember(themeId) { desktopPaletteFor(themeId) }
    val blendFactor = if (pal.isAmoled) 0.42f else if (pal.isLight) 0.35f else 0.58f
    val targetGlow1 = if (dynamicGlowTint != null) lerp(pal.glow1, dynamicGlowTint.first, blendFactor) else pal.glow1
    val targetGlow2 = if (dynamicGlowTint != null) lerp(pal.glow2, dynamicGlowTint.second, blendFactor) else pal.glow2
    val g1 by animateColorAsState(targetGlow1, tween(700))
    val g2 by animateColorAsState(targetGlow2, tween(700))
    val g3 by animateColorAsState(pal.glow3, tween(700))
    val bgT by animateColorAsState(pal.bgTop, tween(500))
    val bgM by animateColorAsState(pal.bgMid, tween(500))
    val bgB by animateColorAsState(pal.bgBot, tween(500))

    val effect = remember { runCatching { RuntimeEffect.makeForShader(DESKTOP_FOG_SKSL) }.getOrNull() }
    val shaderBuilder = remember(effect) { effect?.let { RuntimeShaderBuilder(it) } }
    DisposableEffect(effect) { onDispose { runCatching { effect?.close() } } }

    var phaseSec by remember { mutableFloatStateOf(0f) }
    val safeSpeed = fogSpeed.coerceIn(0f, 1.5f)
    if (effect != null && animateFog && safeSpeed > 0.01f) {
        LaunchedEffect(effect, animateFog, safeSpeed) {
            var last = System.nanoTime()
            while (true) {
                withFrameNanos { now ->
                    val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    last = now
                    phaseSec = (phaseSec + dt * (0.25f + safeSpeed * 1.15f)) % 3600f
                }
            }
        }
    }

    CompositionLocalProvider(
        LocalDesktopPalette provides pal,
        LocalContentColor provides pal.colorScheme.onBackground
    ) {
        MaterialTheme(colorScheme = pal.colorScheme) {
            Surface(
                modifier = modifier.fillMaxSize(),
                color = Color.Transparent,
                contentColor = pal.colorScheme.onBackground
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val b = shaderBuilder
                        val drawn = if (b != null) {
                            runCatching {
                                b.uniform("iResolution", size.width, size.height)
                                b.uniform("iTime", phaseSec)
                                b.uniform("uBgTop", bgT.red, bgT.green, bgT.blue)
                                b.uniform("uBgMid", bgM.red, bgM.green, bgM.blue)
                                b.uniform("uBgBot", bgB.red, bgB.green, bgB.blue)
                                b.uniform("uGlow1", g1.red, g1.green, g1.blue)
                                b.uniform("uGlow2", g2.red, g2.green, g2.blue)
                                b.uniform("uGlow3", g3.red, g3.green, g3.blue)
                                b.uniform("uAlphaScale", fogIntensity.coerceIn(0f, 1.4f))
                                b.uniform("uAmoled", if (pal.isAmoled) 1f else 0f)
                                b.uniform("uIsLight", if (pal.isLight) 1f else 0f)
                                b.makeShader().use { shader ->
                                    drawRect(brush = ShaderBrush(shader))
                                }
                                true
                            }.getOrDefault(false)
                        } else false
                        if (!drawn) {
                            drawRect(brush = Brush.verticalGradient(listOf(bgT, bgM, bgB)))
                        }
                    }
                    content()
                }
            }
        }
    }
}

@Composable
fun DesktopGlassCard(
    modifier: Modifier = Modifier,
    contentPadding: androidx.compose.ui.unit.Dp = 14.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val pal = LocalDesktopPalette.current
    val shape = RoundedCornerShape(18.dp)
    CompositionLocalProvider(LocalContentColor provides pal.colorScheme.onSurface) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(pal.cardFill)
                .border(0.8.dp, pal.cardBorder, shape)
                .padding(contentPadding),
            content = content
        )
    }
}
