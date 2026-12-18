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
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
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
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val s = size.toFloat()
            val arc = s * 0.28f
            val bg = RoundRectangle2D.Float(s * 0.04f, s * 0.04f, s * 0.92f, s * 0.92f, arc, arc)
            g.paint = GradientPaint(0f, 0f, AwtColor(0x7C, 0x3A, 0xED), s, s, AwtColor(0x06, 0xB6, 0xD4))
            g.fill(bg)
            g.color = AwtColor(255, 255, 255, 55)
            g.stroke = BasicStroke(s * 0.03f)
            g.draw(bg)

            g.color = AwtColor(255, 255, 255, 245)
            g.stroke = BasicStroke(s * 0.075f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val stemX = s * 0.48f
            val headX = s * 0.36f
            val headY = s * 0.64f
            g.fillOval((headX - s * 0.11f).toInt(), (headY - s * 0.08f).toInt(), (s * 0.23f).toInt(), (s * 0.18f).toInt())
            g.drawLine(stemX.toInt(), headY.toInt(), stemX.toInt(), (s * 0.26f).toInt())
            g.drawLine(stemX.toInt(), (s * 0.26f).toInt(), (s * 0.67f).toInt(), (s * 0.33f).toInt())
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
