package com.savewave.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import com.savewave.app.MainActivity
import com.savewave.app.R
import com.savewave.app.SaveWaveApp

class SaveWaveWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val state = (context.applicationContext as? SaveWaveApp)?.trackStore?.state?.value
        val curId = state?.playback?.currentTrackId
        val track = curId?.let { id -> state.tracks.firstOrNull { it.id == id } }
        val title = lastTitle ?: track?.title ?: "TuneArk"
        val artist = lastArtist ?: track?.artist ?: "Откройте приложение для выбора треков"
        for (id in appWidgetIds) {
            val opts = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context, opts, title, artist, lastIsPlaying, lastBitmap))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val state = (context.applicationContext as? SaveWaveApp)?.trackStore?.state?.value
        val curId = state?.playback?.currentTrackId
        val track = curId?.let { id -> state.tracks.firstOrNull { it.id == id } }
        val title = lastTitle ?: track?.title ?: "TuneArk"
        val artist = lastArtist ?: track?.artist ?: "Откройте приложение для выбора треков"
        appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, newOptions, title, artist, lastIsPlaying, lastBitmap))
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"

        @Volatile private var lastTitle: String? = null
        @Volatile private var lastArtist: String? = null
        @Volatile private var lastIsPlaying: Boolean = false
        @Volatile private var lastBitmap: Bitmap? = null

        fun updateWidgetsFromService(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            coverBitmap: Bitmap?
        ) {
            lastTitle = title
            lastArtist = artist
            lastIsPlaying = isPlaying
            lastBitmap = coverBitmap
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SaveWaveWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                val opts = manager.getAppWidgetOptions(id)
                manager.updateAppWidget(id, buildRemoteViews(context, opts, title, artist, isPlaying, coverBitmap))
            }
        }

        private fun buildRemoteViews(
            context: Context,
            options: Bundle?,
            title: String,
            artist: String,
            isPlaying: Boolean,
            coverBitmap: Bitmap?
        ): RemoteViews {
            val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60) ?: 60
            val layoutId = if (minHeight >= 95) R.layout.widget_savewave_artwork else R.layout.widget_savewave_compact
            val views = RemoteViews(context.packageName, layoutId)
            views.setTextViewText(R.id.widget_title, title.ifBlank { "TuneArk" })
            views.setTextViewText(R.id.widget_artist, artist.ifBlank { "TuneArk" })
            views.setImageViewResource(
                R.id.widget_play_pause,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
            if (coverBitmap != null && !coverBitmap.isRecycled && coverBitmap.allocationByteCount <= 512 * 1024) {
                views.setImageViewBitmap(R.id.widget_cover, coverBitmap)
            } else {
                views.setImageViewResource(R.id.widget_cover, R.drawable.ic_launcher)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_PLAYER, true)
            }
            val openPending = PendingIntent.getActivity(
                context,
                1001,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_cover, openPending)
            views.setOnClickPendingIntent(R.id.widget_text_area, openPending)

            views.setOnClickPendingIntent(R.id.widget_prev, mediaButtonPendingIntent(context, 2001, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            views.setOnClickPendingIntent(R.id.widget_play_pause, mediaButtonPendingIntent(context, 2002, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            views.setOnClickPendingIntent(R.id.widget_next, mediaButtonPendingIntent(context, 2003, KeyEvent.KEYCODE_MEDIA_NEXT))
            return views
        }

        @OptIn(UnstableApi::class)
        private fun mediaButtonPendingIntent(context: Context, requestCode: Int, keyCode: Int): PendingIntent {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                component = ComponentName(context, MediaButtonReceiver::class.java)
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
