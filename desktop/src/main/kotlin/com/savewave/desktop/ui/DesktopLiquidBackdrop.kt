package com.savewave.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

private const val DESKTOP_FOG_SKSL = """
uniform float2 iResolution;
uniform float iTime;

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(iResolution, float2(1.0, 1.0));
    float t = iTime * 0.25;
    float w1 = sin(uv.x * 3.2 + t) * cos(uv.y * 2.6 - t * 0.8);
    float w2 = cos((uv.x + uv.y) * 2.4 + t * 0.6);
    float blend = clamp(0.5 + 0.35 * w1 + 0.15 * w2, 0.0, 1.0);
    half3 base = half3(0.035, 0.055, 0.105);
    half3 cyanGlow = half3(0.06, 0.26, 0.42);
    half3 indigoGlow = half3(0.14, 0.10, 0.32);
    half3 col = mix(base, mix(cyanGlow, indigoGlow, blend), half(0.55));
    return half4(col, 1.0);
}
"""

val TuneArkDesktopColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    secondary = Color(0xFF818CF8),
    background = Color(0xFF090E1A),
    surface = Color(0xFF101828),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8)
)

@Composable
fun DesktopLiquidBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val effect = remember {
        runCatching { RuntimeEffect.makeForShader(DESKTOP_FOG_SKSL) }.getOrNull()
    }
    var timeSec by remember { mutableFloatStateOf(0f) }
    if (effect != null) {
        LaunchedEffect(effect) {
            val t0 = System.nanoTime()
            while (true) {
                withFrameNanos { now ->
                    timeSec = ((now - t0) / 1_000_000_000f)
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val renderedShader = if (effect != null) {
                runCatching {
                    val builder = RuntimeShaderBuilder(effect)
                    builder.uniform("iResolution", size.width, size.height)
                    builder.uniform("iTime", timeSec)
                    drawRect(brush = ShaderBrush(builder.makeShader()))
                    true
                }.getOrDefault(false)
            } else false

            if (!renderedShader) {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF162847), Color(0xFF0D1528), Color(0xFF070B14)),
                        center = Offset(size.width * 0.28f, size.height * 0.24f),
                        radius = size.maxDimension * 0.9f
                    )
                )
            }
        }
        content()
    }
}

@Composable
fun DesktopGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color(0x88121B2E))
            .border(0.8.dp, Color(0x3894A3B8), shape)
            .padding(14.dp),
        content = content
    )
}
