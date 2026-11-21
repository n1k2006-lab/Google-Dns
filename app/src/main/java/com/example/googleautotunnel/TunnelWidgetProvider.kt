package com.example.googleautotunnel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.widget.RemoteViews

class TunnelWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.example.googleautotunnel.WIDGET_TOGGLE"

        fun requestUpdate(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, TunnelWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                for (id in ids) {
                    updateAppWidget(context, mgr, id)
                }
            }
        }

        private fun updateAppWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_tunnel)
            val active = TunnelVpnService.isRunning

            views.setTextViewText(R.id.widgetStatus, if (active) "ON" else "OFF")
            views.setTextColor(
                R.id.widgetStatus,
                if (active) Color.parseColor("#4CAF50") else Color.parseColor("#AAAAAA")
            )
            views.setInt(
                R.id.widgetRoot,
                "setBackgroundColor",
                if (active) Color.parseColor("#1B3B22") else Color.parseColor("#222222")
            )

            val toggleIntent = Intent(context, TunnelWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE
            }
            val pi = PendingIntent.getBroadcast(
                context,
                10,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pi)
            mgr.updateAppWidget(widgetId, views)
        }
    }

    override fun onUpdate(context: Context, mgr: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateAppWidget(context, mgr, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_TOGGLE) {
            if (TunnelVpnService.isRunning) {
                context.startService(Intent(context, TunnelVpnService::class.java).apply {
                    action = TunnelVpnService.ACTION_STOP
                })
            } else {
                val prep = VpnService.prepare(context)
                if (prep != null) {
                    context.startActivity(Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } else {
                    val startIntent = Intent(context, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_START
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(startIntent)
                    } else {
                        context.startService(startIntent)
                    }
                }
            }
            requestUpdate(context)
        }
    }
}
