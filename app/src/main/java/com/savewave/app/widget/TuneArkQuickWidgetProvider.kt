package com.savewave.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.savewave.app.MainActivity
import com.savewave.app.R

class TuneArkQuickWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildQuickViews(context, id))
        }
    }

    companion object {
        const val ACTION_RESUME = "resume"
        const val ACTION_DAILY_MIX = "daily_mix"
        const val ACTION_SHAZAM = "shazam"
        const val ACTION_LIKED = "liked"

        private fun buildQuickViews(context: Context, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_start)
            val baseReq = 0x20000 + (appWidgetId and 0x0FFF) * 16
            views.setOnClickPendingIntent(R.id.quick_btn_resume, actionIntent(context, baseReq + 1, ACTION_RESUME))
            views.setOnClickPendingIntent(R.id.quick_btn_daily, actionIntent(context, baseReq + 2, ACTION_DAILY_MIX))
            views.setOnClickPendingIntent(R.id.quick_btn_shazam, actionIntent(context, baseReq + 3, ACTION_SHAZAM))
            views.setOnClickPendingIntent(R.id.quick_btn_liked, actionIntent(context, baseReq + 4, ACTION_LIKED))
            return views
        }

        private fun actionIntent(context: Context, requestCode: Int, actionKey: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(SaveWaveWidgetProvider.EXTRA_WIDGET_ACTION, actionKey)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
