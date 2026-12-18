package com.savewave.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.savewave.app.model.AppThemeId
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import kotlinx.coroutines.delay
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.RenderingHints
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.util.Locale
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

@Suppress("FunctionName")
private interface WinDwmapi : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd: Pointer?, dwAttribute: Int, pvAttribute: Pointer?, cbAttribute: Int): Int
}

internal object DesktopWindowChrome {
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE_LEGACY = 19
    private const val DWMWA_BORDER_COLOR = 34
    private const val DWMWA_CAPTION_COLOR = 35
    private const val DWMWA_TEXT_COLOR = 36

    private val dwmapi: WinDwmapi? by lazy {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        if (!os.contains("win")) null
        else runCatching { Native.load("dwmapi", WinDwmapi::class.java) }.getOrNull()
    }

    internal fun colorToColorRef(color: Color): Int {
        val r = (color.red * 255f).roundToInt().coerceIn(0, 255)
        val g = (color.green * 255f).roundToInt().coerceIn(0, 255)
        val b = (color.blue * 255f).roundToInt().coerceIn(0, 255)
        return (b shl 16) or (g shl 8) or r
    }

    fun applyWindowsDwm(window: Window, pal: DesktopPalette): Boolean {
        val api = dwmapi ?: return false
        if (!window.isDisplayable) return false
        val hwnd = runCatching { Native.getComponentPointer(window) }.getOrNull() ?: return false
        if (Pointer.nativeValue(hwnd) == 0L) return false

        val darkRef = IntByReference(if (pal.isLight) 0 else 1)
        val hr = runCatching {
            api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkRef.pointer, 4)
        }.getOrDefault(-1)
        if (hr != 0) {
            runCatching {
                api.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_LEGACY, darkRef.pointer, 4)
            }
        }
        val captionRef = IntByReference(colorToColorRef(pal.bgTop))
        val textRef = IntByReference(colorToColorRef(pal.colorScheme.onBackground))
        val borderRef = IntByReference(colorToColorRef(pal.bgMid))
        runCatching { api.DwmSetWindowAttribute(hwnd, DWMWA_CAPTION_COLOR, captionRef.pointer, 4) }
        runCatching { api.DwmSetWindowAttribute(hwnd, DWMWA_TEXT_COLOR, textRef.pointer, 4) }
        runCatching { api.DwmSetWindowAttribute(hwnd, DWMWA_BORDER_COLOR, borderRef.pointer, 4) }
        return true
    }

    fun createBrandIconBufferedImage(size: Int = 64): BufferedImage {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val s = size.toFloat()
            val pad = s * 0.04f
            val box = s - 2f * pad
            val arc = box * 0.24f
            val bg = RoundRectangle2D.Float(pad, pad, box, box, arc, arc)
            // Exact Android ic_launcher.xml palette (#0F172A navy + #38BDF8 wave)
            g.color = AwtColor(0x0F, 0x17, 0x2A)
            g.fill(bg)
            g.color = AwtColor(0x38, 0xBD, 0xF8, 46)
            g.stroke = BasicStroke(maxOf(1f, box * 0.02f))
            g.draw(bg)

            val sc = box / 108f
            val wave = Path2D.Float().apply {
                moveTo(pad + 24f * sc, pad + 62f * sc)
                curveTo(pad + 32f * sc, pad + 46f * sc, pad + 38f * sc, pad + 38f * sc, pad + 42f * sc, pad + 38f * sc)
                curveTo(pad + 47f * sc, pad + 38f * sc, pad + 50f * sc, pad + 66f * sc, pad + 55f * sc, pad + 66f * sc)
                curveTo(pad + 60f * sc, pad + 66f * sc, pad + 64f * sc, pad + 30f * sc, pad + 69f * sc, pad + 30f * sc)
                curveTo(pad + 74f * sc, pad + 30f * sc, pad + 78f * sc, pad + 50f * sc, pad + 84f * sc, pad + 62f * sc)
            }
            g.color = AwtColor(0x38, 0xBD, 0xF8)
            g.fill(wave)
            g.stroke = BasicStroke(6f * sc, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(wave)
        } finally {
            g.dispose()
        }
        return img
    }
}

@Composable
fun rememberBrandWindowPainter(): BitmapPainter = remember {
    val img = DesktopWindowChrome.createBrandIconBufferedImage(64)
    try {
        BitmapPainter(img.toComposeImageBitmap())
    } finally {
        img.flush()
    }
}

@Composable
fun SyncNativeWindowChrome(window: Window, themeId: AppThemeId) {
    val pal = remember(themeId) { desktopPaletteFor(themeId) }

    LaunchedEffect(window, pal) {
        SwingUtilities.invokeLater { DesktopWindowChrome.applyWindowsDwm(window, pal) }
        delay(80L)
        SwingUtilities.invokeLater { DesktopWindowChrome.applyWindowsDwm(window, pal) }
    }

    DisposableEffect(window, pal) {
        val winAdapter = object : WindowAdapter() {
            override fun windowOpened(e: WindowEvent?) {
                DesktopWindowChrome.applyWindowsDwm(window, pal)
            }
            override fun windowActivated(e: WindowEvent?) {
                DesktopWindowChrome.applyWindowsDwm(window, pal)
            }
        }
        val compAdapter = object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent?) {
                DesktopWindowChrome.applyWindowsDwm(window, pal)
            }
        }
        window.addWindowListener(winAdapter)
        window.addComponentListener(compAdapter)
        onDispose {
            window.removeWindowListener(winAdapter)
            window.removeComponentListener(compAdapter)
        }
    }
}
