package com.savewave.app.widget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.savewave.app.MainActivity
import com.savewave.app.SaveWaveApp
import com.savewave.app.player.SaveWaveMediaService

/**
 * Android Quick Settings Tile (шторка быстрых настроек) for 1-tap Play/Pause
 * showing the active TuneArk track right in the notification shade.
 */
class TuneArkQuickTileService : TileService() {

    @Volatile
    private var listening = false

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        refreshTileVisual()
    }

    override fun onStopListening() {
        listening = false
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? SaveWaveApp
        val pb = app?.trackStore?.state?.value?.playback
        val hasSavedTrack = !pb?.currentTrackId.isNullOrBlank()
        if (!hasSavedTrack) {
            openApp()
            return
        }
        val token = SessionToken(this, ComponentName(this, SaveWaveMediaService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                runCatching {
                    val mc = future.get()
                    try {
                        if (mc.isPlaying) {
                            mc.pause()
                        } else if (mc.mediaItemCount > 0) {
                            mc.play()
                        } else {
                            openApp()
                        }
                    } finally {
                        MediaController.releaseFuture(future)
                    }
                }.onFailure { openApp() }
                refreshTileVisual()
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                4021,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { startActivityAndCollapse(pi) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { startActivityAndCollapse(intent) }
        }
    }

    private fun refreshTileVisual() {
        if (!listening) return
        val tile = qsTile ?: return
        val app = applicationContext as? SaveWaveApp
        val state = app?.trackStore?.state?.value
        val curId = state?.playback?.currentTrackId
        val curTrack = curId?.let { id -> state.tracks.firstOrNull { it.id == id } }
        tile.label = curTrack?.title?.takeIf { it.isNotBlank() } ?: "TuneArk"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = curTrack?.artist?.takeIf { it.isNotBlank() } ?: "Оффлайн музыка"
        }
        tile.state = if (curTrack != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
