package com.savewave.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import com.savewave.app.MainActivity
import com.savewave.app.R
import com.savewave.app.SaveWaveApp
import com.savewave.app.mix.DailyMixEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SaveWaveWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_WIDGET_TOGGLE_LIKE) {
            if (intent.getStringExtra(EXTRA_WIDGET_NONCE) != getOrCreateWidgetNonce(context)) return
            val app = context.applicationContext as? SaveWaveApp ?: return
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val st = app.trackStore.state.value
                    val curId = st.playback.currentTrackId
                    val track = curId?.let { id -> st.tracks.firstOrNull { it.id == id } }
                    if (track != null) {
                        val key = DailyMixEngine.trackKey(track.artist, track.title)
                        if (key.isNotBlank()) {
                            val nowLiked = key !in st.likedTrackKeys
                            if (nowLiked) {
                                val cached = track.localPath?.takeIf { !it.startsWith("content://") }
                                    ?.let { java.io.File(it) }?.takeIf { it.isFile }
                                app.trackStore.likeTrackToLibrary(
                                    artist = track.artist,
                                    title = track.title,
                                    albumName = track.albumName,
                                    durationSec = track.durationSec,
                                    coverUrl = track.coverUrl,
                                    sourcePlatform = track.sourcePlatform,
                                    ymTrackId = track.ymTrackId,
                                    sourceUrl = track.healedUrl ?: track.directStreamUrl,
                                    cachedAudioFile = cached
                                )
                            } else {
                                app.trackStore.unlikeTrack(track.artist, track.title)
                            }
                            val liveLiked = key in app.trackStore.state.value.likedTrackKeys
                            val curSnap = cachedSnapshot
                            if (curSnap != null && app.trackStore.state.value.playback.currentTrackId == track.id) {
                                cachedSnapshot = curSnap.copy(isLiked = liveLiked)
                            }
                            refreshAll(context)
                        }
                    }
                } finally {
                    pending.finish()
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val snap = resolveCurrentSnapshot(context)
        for (id in appWidgetIds) {
            val opts = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context, id, opts, snap))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val snap = resolveCurrentSnapshot(context)
        appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, appWidgetId, newOptions, snap))
    }

    private data class ServiceWidgetState(
        val title: String,
        val artist: String,
        val badge: String?,
        val isPlaying: Boolean,
        val isLiked: Boolean?,
        val roundedCover: Bitmap?,
        val dynamicBg: Bitmap?
    )

    private data class WidgetSnapshot(
        val title: String,
        val artist: String,
        val badge: String,
        val isPlaying: Boolean,
        val isLiked: Boolean,
        val roundedCover: Bitmap?,
        val dynamicBg: Bitmap?
    )

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
        const val EXTRA_WIDGET_ACTION = "tuneark_widget_action"
        const val ACTION_WIDGET_TOGGLE_LIKE = "com.savewave.app.ACTION_WIDGET_TOGGLE_LIKE"
        private const val EXTRA_WIDGET_NONCE = "tuneark_widget_nonce"
        private val nonceLock = Any()
        private val artworkLock = Any()
        @Volatile private var cachedWidgetNonce: String? = null
        @Volatile private var cachedSnapshot: ServiceWidgetState? = null
        private var lastCoverRef: Bitmap? = null
        private var lastCoverGenId: Int = -1
        private var lastRoundedCover: Bitmap? = null
        private var lastDynamicBg: Bitmap? = null

        private fun getOrCreateWidgetNonce(context: Context): String {
            cachedWidgetNonce?.let { return it }
            synchronized(nonceLock) {
                cachedWidgetNonce?.let { return it }
                val prefs = context.applicationContext.getSharedPreferences("tuneark_widget_auth", Context.MODE_PRIVATE)
                val existing = prefs.getString(EXTRA_WIDGET_NONCE, null)
                if (!existing.isNullOrBlank()) {
                    cachedWidgetNonce = existing
                    return existing
                }
                val created = java.util.UUID.randomUUID().toString()
                prefs.edit().putString(EXTRA_WIDGET_NONCE, created).commit()
                cachedWidgetNonce = created
                return created
            }
        }

        private fun resolveCurrentSnapshot(context: Context): WidgetSnapshot {
            val svc = cachedSnapshot
            val state = (context.applicationContext as? SaveWaveApp)?.trackStore?.state?.value
            val curId = state?.playback?.currentTrackId
            val track = curId?.let { id -> state.tracks.firstOrNull { it.id == id } }
            val title = svc?.title ?: track?.title ?: "TuneArk"
            val artist = svc?.artist ?: track?.artist ?: "Откройте приложение для выбора треков"
            val badge = svc?.badge ?: track?.healedSource ?: track?.localExt?.uppercase() ?: "Оффлайн плеер"
            val liked = if (state != null && track != null) {
                val k = DailyMixEngine.trackKey(track.artist, track.title)
                k.isNotBlank() && k in state.likedTrackKeys
            } else {
                svc?.isLiked ?: false
            }
            return WidgetSnapshot(
                title = title,
                artist = artist,
                badge = badge,
                isPlaying = svc?.isPlaying ?: false,
                isLiked = liked,
                roundedCover = svc?.roundedCover,
                dynamicBg = svc?.dynamicBg
            )
        }

        fun updateWidgetsFromService(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            coverBitmap: Bitmap?,
            sourceBadge: String? = null,
            isLiked: Boolean? = null
        ) {
            val (rounded, bg) = synchronized(artworkLock) {
                if (coverBitmap != null && !coverBitmap.isRecycled) {
                    val genId = coverBitmap.generationId
                    if (coverBitmap !== lastCoverRef || genId != lastCoverGenId) {
                        lastCoverRef = coverBitmap
                        lastCoverGenId = genId
                        lastRoundedCover = createRoundedCover(coverBitmap, targetPx = 160, cornerFraction = 0.18f)
                        lastDynamicBg = createDynamicBackdrop(extractDominantColor(coverBitmap))
                    }
                } else {
                    lastCoverRef = null
                    lastCoverGenId = -1
                    lastRoundedCover = null
                    lastDynamicBg = null
                }
                lastRoundedCover to lastDynamicBg
            }
            val prev = cachedSnapshot
            val trackChanged = prev == null || prev.title != title || prev.artist != artist
            cachedSnapshot = ServiceWidgetState(
                title = title,
                artist = artist,
                badge = sourceBadge ?: if (trackChanged) null else prev?.badge,
                isPlaying = isPlaying,
                isLiked = isLiked ?: if (trackChanged) null else prev?.isLiked,
                roundedCover = rounded,
                dynamicBg = bg
            )
            refreshAll(context)
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SaveWaveWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val snap = resolveCurrentSnapshot(context)
            for (id in ids) {
                val opts = manager.getAppWidgetOptions(id)
                manager.updateAppWidget(id, buildRemoteViews(context, id, opts, snap))
            }
        }

        private fun buildRemoteViews(
            context: Context,
            appWidgetId: Int,
            options: Bundle?,
            snap: WidgetSnapshot
        ): RemoteViews {
            val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
            val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60) ?: 60
            val layoutId = when {
                minHeight >= 95 && minWidth < 210 -> R.layout.widget_savewave_square
                minHeight >= 95 -> R.layout.widget_savewave_artwork
                else -> R.layout.widget_savewave_compact
            }
            val views = RemoteViews(context.packageName, layoutId)
            views.setTextViewText(R.id.widget_title, snap.title.ifBlank { "TuneArk" })
            views.setTextViewText(R.id.widget_artist, snap.artist.ifBlank { "TuneArk" })
            if (layoutId != R.layout.widget_savewave_compact) {
                views.setTextViewText(R.id.widget_badge, snap.badge.ifBlank { "TuneArk" })
            }
            views.setImageViewResource(
                R.id.widget_play_pause,
                if (snap.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
            )
            views.setImageViewResource(
                R.id.widget_like,
                if (snap.isLiked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
            )

            val cover = snap.roundedCover
            if (cover != null && !cover.isRecycled && cover.allocationByteCount <= 256 * 1024) {
                views.setImageViewBitmap(R.id.widget_cover, cover)
            } else {
                views.setImageViewResource(R.id.widget_cover, R.drawable.ic_launcher)
            }

            val dynBg = snap.dynamicBg
            if (dynBg != null && !dynBg.isRecycled && dynBg.allocationByteCount <= 64 * 1024) {
                views.setImageViewBitmap(R.id.widget_dynamic_bg, dynBg)
            } else {
                views.setImageViewResource(R.id.widget_dynamic_bg, android.R.color.transparent)
            }

            val baseReq = 0x10000 + (appWidgetId and 0x0FFF) * 16
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_PLAYER, true)
            }
            val openPending = PendingIntent.getActivity(
                context,
                baseReq + 1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_cover, openPending)
            views.setOnClickPendingIntent(R.id.widget_text_area, openPending)

            val likeIntent = Intent(context, SaveWaveWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE_LIKE
                putExtra(EXTRA_WIDGET_NONCE, getOrCreateWidgetNonce(context))
            }
            val likePending = PendingIntent.getBroadcast(
                context,
                baseReq + 2,
                likeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_like, likePending)

            views.setOnClickPendingIntent(R.id.widget_prev, mediaButtonPendingIntent(context, baseReq + 3, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
            views.setOnClickPendingIntent(R.id.widget_play_pause, mediaButtonPendingIntent(context, baseReq + 4, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            views.setOnClickPendingIntent(R.id.widget_next, mediaButtonPendingIntent(context, baseReq + 5, KeyEvent.KEYCODE_MEDIA_NEXT))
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

        private fun createRoundedCover(src: Bitmap, targetPx: Int, cornerFraction: Float): Bitmap? = runCatching {
            val out = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = maxOf(targetPx.toFloat() / src.width.coerceAtLeast(1), targetPx.toFloat() / src.height.coerceAtLeast(1))
            val dx = (targetPx - src.width * scale) * 0.5f
            val dy = (targetPx - src.height * scale) * 0.5f
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            shader.setLocalMatrix(matrix)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader }
            val r = targetPx * cornerFraction
            canvas.drawRoundRect(RectF(0f, 0f, targetPx.toFloat(), targetPx.toFloat()), r, r, paint)
            out
        }.getOrNull()

        private fun extractDominantColor(src: Bitmap): Int = runCatching {
            val small = Bitmap.createScaledBitmap(src, 16, 16, true)
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var wSum = 0L
            val hsv = FloatArray(3)
            for (y in 0 until small.height) {
                for (x in 0 until small.width) {
                    val px = small.getPixel(x, y)
                    Color.colorToHSV(px, hsv)
                    val satWeight = (1 + (hsv[1] * 4f).toInt()).toLong()
                    rSum += Color.red(px) * satWeight
                    gSum += Color.green(px) * satWeight
                    bSum += Color.blue(px) * satWeight
                    wSum += satWeight
                }
            }
            if (small !== src) small.recycle()
            if (wSum <= 0L) return@runCatching Color.rgb(42, 52, 84)
            Color.rgb((rSum / wSum).toInt(), (gSum / wSum).toInt(), (bSum / wSum).toInt())
        }.getOrDefault(Color.rgb(42, 52, 84))

        private fun createDynamicBackdrop(accent: Int): Bitmap? = runCatching {
            val w = 64
            val h = 48
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val r = Color.red(accent)
            val g = Color.green(accent)
            val b = Color.blue(accent)
            val start = Color.argb(235, (r * 0.42f + 16f).toInt().coerceIn(0, 255), (g * 0.42f + 18f).toInt().coerceIn(0, 255), (b * 0.42f + 26f).toInt().coerceIn(0, 255))
            val end = Color.argb(242, (r * 0.16f + 10f).toInt().coerceIn(0, 255), (g * 0.16f + 12f).toInt().coerceIn(0, 255), (b * 0.16f + 18f).toInt().coerceIn(0, 255))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), start, end, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            out
        }.getOrNull()
    }
}
