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

float orbField(float2 wp, float2 center, float2 invRadii, float sharpness) {
    float2 d = (wp - center) * invRadii;
    return exp(-dot(d, d) * sharpness);
}

half4 main(float2 fragCoord) {
    float2 safeRes = max(iResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / safeRes;
    float aspect = safeRes.x / safeRes.y;

    float sy = clamp(uv.y, 0.0, 1.0);
    float3 bg = mix(mix(float3(0.027, 0.031, 0.078), float3(0.055, 0.075, 0.157), sy), float3(0.027, 0.086, 0.133), sy);

    float t = iTime * 0.16;
    float2 p = (uv - 0.5) * float2(aspect, 1.0);
    float2 wp = p + 0.034 * float2(
        sin(p.y * 3.1 + t) + 0.5 * cos(p.x * 2.3 - t),
        cos(p.x * 2.9 - t) + 0.5 * sin(p.y * 2.1 + t)
    );

    float xSpan = max(aspect * 0.34, 0.22);
    float g1 = orbField(wp, float2(-xSpan + 0.07 * cos(t), -0.24 + 0.07 * sin(2.0 * t)), float2(1.15, 0.88), 5.4);
    float g2 = orbField(wp, float2( xSpan + 0.07 * sin(2.0 * t + 1.1), 0.22 + 0.07 * cos(3.0 * t)), float2(0.95, 1.05), 5.8);
    float g3 = orbField(wp, float2( 0.72 * xSpan + 0.06 * cos(3.0 * t + 2.2), -0.18 + 0.06 * sin(4.0 * t)), float2(1.10, 1.00), 6.6);
    float g4 = orbField(wp, float2(-0.78 * xSpan + 0.06 * sin(t + 4.1), 0.24 + 0.06 * cos(3.0 * t + 1.0)), float2(1.00, 0.92), 6.8);

    float3 c1 = float3(0.486, 0.227, 0.929); // violet
    float3 c2 = float3(0.024, 0.714, 0.831); // cyan
    float3 c3 = float3(0.925, 0.282, 0.600); // magenta
    float3 glow = c1 * (g1 * 0.42) + c2 * (g2 * 0.36) + c3 * (g3 * 0.26) + mix(c1, c2, 0.5) * (g4 * 0.22);
    glow = glow / (1.0 + 0.28 * glow);

    float3 col = 1.0 - (1.0 - bg) * (1.0 - clamp(glow, float3(0.0), float3(0.80)));
    return half4(half3(col), 1.0);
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
