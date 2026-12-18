package com.savewave.desktop.media

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.savewave.app.player.PlaybackEngine
import java.util.Locale

/**
 * Desktop media shortcut & OS integration bridge.
 * Reports OS media capabilities honestly and handles focused-window transport shortcuts.
 */
object SystemMediaBridge {

    fun osIntegrationSummary(): String {
        val os = System.getProperty("os.name").lowercase(Locale.US)
        return when {
            os.contains("win") -> "Windows: горячие клавиши окна (Space, Ctrl+←/→/↑/↓)"
            os.contains("mac") -> "macOS: горячие клавиши окна (Space, Ctrl+←/→/↑/↓)"
            else -> "Linux: горячие клавиши окна (Space, Ctrl+←/→/↑/↓)"
        }
    }

    fun handleKeyEvent(
        event: KeyEvent,
        engine: PlaybackEngine,
        currentVolume01: Float,
        onVolumeChange: (Float) -> Unit
    ): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when {
            event.key == Key.Spacebar && !event.isCtrlPressed -> {
                engine.togglePlayPause()
                true
            }
            event.key == Key.DirectionRight && event.isCtrlPressed -> {
                engine.next()
                true
            }
            event.key == Key.DirectionLeft && event.isCtrlPressed -> {
                engine.previous()
                true
            }
            event.key == Key.DirectionUp && event.isCtrlPressed -> {
                onVolumeChange((currentVolume01 + 0.05f).coerceIn(0f, 1f))
                true
            }
            event.key == Key.DirectionDown && event.isCtrlPressed -> {
                onVolumeChange((currentVolume01 - 0.05f).coerceIn(0f, 1f))
                true
            }
            else -> false
        }
    }
}
