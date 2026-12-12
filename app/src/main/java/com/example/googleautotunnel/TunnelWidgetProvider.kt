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
import android.view.View
import android.widget.RemoteViews

class TunnelWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.example.googleautotunnel.WIDGET_TOGGLE"

        /** Request-code основного тапа (Вкл/Выкл). */
        private const val REQUEST_TOGGLE = 10

        /** Request-code кнопки «↻»: переключение сервера. */
        private const val REQUEST_SWITCH = 11

        /**
         * @param override фаза, которую нужно показать сразу после действия пользователя
         *   (тап по виджету): без неё SystemUI держит старую картинку до ответа сервиса.
         */
        fun requestUpdate(context: Context, override: TunnelState.Phase? = null) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, TunnelWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                for (id in ids) {
                    updateAppWidget(context, mgr, id, override)
                }
            }
        }

        private fun updateAppWidget(
            context: Context,
            mgr: AppWidgetManager,
            widgetId: Int,
            override: TunnelState.Phase? = null
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_tunnel)
            // Один снимок вместо двух флагов: видно не только ON/OFF, но и страну с пингом.
            val snapshot = TunnelState.snapshot()
            val phase = override ?: TunnelState.effectivePhase(
                snapshot,
                TunnelVpnService.isRunning,
                TunnelVpnService.isReady
            )

            views.setTextViewText(R.id.widgetStatus, TunnelState.widgetStatus(snapshot, phase))
            views.setTextColor(
                R.id.widgetStatus,
                when (phase) {
                    TunnelState.Phase.RUNNING -> Color.parseColor("#4CAF50")
                    TunnelState.Phase.STARTING -> Color.parseColor("#FFC107")
                    TunnelState.Phase.STOPPED -> Color.parseColor("#AAAAAA")
                }
            )
            views.setTextViewText(R.id.widgetLabel, TunnelState.widgetDetail(snapshot, phase))
            views.setInt(
                R.id.widgetRoot,
                "setBackgroundColor",
                when (phase) {
                    TunnelState.Phase.RUNNING -> Color.parseColor("#1B3B22")
                    TunnelState.Phase.STARTING -> Color.parseColor("#2B2A1B")
                    TunnelState.Phase.STOPPED -> Color.parseColor("#222222")
                }
            )

            val toggleIntent = Intent(context, TunnelWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE
            }
            val pi = PendingIntent.getBroadcast(
                context,
                REQUEST_TOGGLE,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pi)

            // «↻» бессмысленна, пока туннель не работает: клик по ней только будил сервис.
            views.setViewVisibility(
                R.id.widgetRefresh,
                if (phase == TunnelState.Phase.RUNNING) View.VISIBLE else View.INVISIBLE
            )
            // Компактная «↻» рядом со статусом: ручное переключение сервера без открытия
            // приложения. EXTRA_MANUAL=true — переключение работает и при закреплённом узле.
            val switchIntent = Intent(context, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_SWITCH_SERVER
                putExtra(TunnelVpnService.EXTRA_MANUAL, true)
            }
            val switchPi = PendingIntent.getService(
                context,
                REQUEST_SWITCH,
                switchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRefresh, switchPi)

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
                // Мгновенный отклик: «Выключен» появляется до того, как сервис закроет TUN.
                requestUpdate(context, TunnelState.Phase.STOPPED)
            } else {
                val prep = VpnService.prepare(context)
                if (prep != null) {
                    context.startActivity(Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    // Разрешение выдаётся в приложении: пока показываем текущее состояние.
                    requestUpdate(context)
                } else {
                    val startIntent = Intent(context, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_START
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(startIntent)
                    } else {
                        context.startService(startIntent)
                    }
                    // «Подключение» вместо «Выкл» — видно, что тап сработал.
                    requestUpdate(context, TunnelState.Phase.STARTING)
                }
            }
        }
    }
}
