package com.example.googleautotunnel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Адаптивный стеклянный виджет рабочего стола: ячейки 1×1, 2×1 и 2×2 из одного провайдера.
 *
 * Сам провайдер «тонкий»: раскладку, форматирование строк и прозрачность считают чистые
 * [TunnelWidgetModel] и [TunnelWidgetRenderer] (их проверяет JVM-тест), а здесь живут
 * только действия пользователя и сборка снимка из [TunnelState] и [Prefs].
 *
 * Прозрачность привязана к ползунку «Матовость обоев» ([Prefs.getWallpaperFrost]):
 * 0 % — почти прозрачное стекло, 100 % — матовая плитка. Поэтому виджет обязан
 * перерисовываться при движении ползунка, а не только при смене фазы туннеля.
 */
class TunnelWidgetProvider : AppWidgetProvider() {

    companion object {
        /** Тап по кнопке питания: включить/выключить туннель. */
        const val ACTION_WIDGET_TOGGLE = "com.example.googleautotunnel.action.WIDGET_TOGGLE"

        /** Тап по «Сменить узел»: следующий сервер без открытия приложения. */
        const val ACTION_WIDGET_SWITCH = "com.example.googleautotunnel.action.WIDGET_SWITCH"

        /** Request-code открытия приложения. */
        private const val REQUEST_OPEN_APP = 20

        /** Request-code кнопки питания. */
        private const val REQUEST_TOGGLE = 21

        /** Request-code кнопки «Сменить узел». */
        private const val REQUEST_SWITCH = 22

        /**
         * Пауза между необязательными перерисовками. Тик скорости идёт раз в 3 секунды,
         * а `RemoteViews` для лаунчера — дорогая операция: без троттлинга виджет будил бы
         * SystemUI чаще, чем меняется картинка.
         */
        private const val UPDATE_THROTTLE_MS = 3_000L

        private const val TAG = "TunnelWidget"

        /** Когда виджеты перерисовывались в последний раз ([SystemClock.elapsedRealtime]). */
        private var lastUpdateAt = 0L

        /**
         * Перерисовка всех экземпляров виджета на рабочем столе.
         *
         * Экономия батареи: у [AppWidgetManager.getAppWidgetIds] список спрашиваем первым
         * делом — если виджетов нет (обычный случай), метод выходит мгновенно и ничего
         * не делает. При `force == false` действует троттлинг: скорость и пинг меняются
         * каждые 3 секунды и не должны спамить лаунчер. Смену фазы, узла и матовости
         * вызывающие передают с `force = true`, чтобы кадр обновился сразу.
         */
        fun requestUpdate(context: Context, force: Boolean = false) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, TunnelWidgetProvider::class.java)
            )
            if (ids.isEmpty()) return

            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastUpdateAt < UPDATE_THROTTLE_MS) return
            lastUpdateAt = now
            updateWidgets(context, manager, ids)
        }

        /** Перерисовка перечисленных экземпляров (onUpdate и смена размера ячейки). */
        private fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            ids: IntArray
        ) {
            for (id in ids) {
                runCatching { updateAppWidget(context, manager, id) }
                    .onFailure { AppLog.w(TAG, "Не удалось обновить виджет $id", it) }
            }
        }

        private fun updateAppWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int
        ) {
            val snapshot = TunnelState.snapshot()
            val input = buildInput(context, snapshot)
            val state = TunnelWidgetModel.buildState(input)
            // Матовость идёт из того же ползунка, что и у поверхностей приложения:
            // виджет не должен «стеклянеть» отдельно от интерфейса.
            val frost = Prefs.getWallpaperFrost(context)
            val views = TunnelWidgetRenderer.buildAdaptive(
                context = context,
                options = manager.getAppWidgetOptions(widgetId),
                state = state,
                frostPercent = frost,
                actions = buildActions(context)
            )
            manager.updateAppWidget(widgetId, views)
        }

        /**
         * Снимок туннеля → входные данные чистой модели.
         *
         * Поля берутся из реального [TunnelState.snapshot]: сервис публикует их атомарно,
         * а провайдер только формулирует («Германия · DE-1a2b3c4d», пинг, скорость).
         */
        private fun buildInput(
            context: Context,
            snapshot: TunnelState.Snapshot
        ): TunnelWidgetModel.WidgetInput {
            val phase = TunnelState.effectivePhase(
                snapshot,
                TunnelVpnService.isRunning,
                TunnelVpnService.isReady
            )
            val mode = Prefs.getMode(context)
            val isSmartDns = mode == Prefs.MODE_SMART_DNS
            val isV2rayNg = mode == Prefs.MODE_V2RAYNG
            return TunnelWidgetModel.WidgetInput(
                phase = when (phase) {
                    TunnelState.Phase.RUNNING -> TunnelWidgetModel.WidgetPhase.RUNNING
                    TunnelState.Phase.STARTING -> TunnelWidgetModel.WidgetPhase.STARTING
                    TunnelState.Phase.STOPPED -> TunnelWidgetModel.WidgetPhase.STOPPED
                },
                isSmartDns = isSmartDns,
                isV2rayNg = isV2rayNg,
                countryCode = snapshot.countryCode?.takeIf { it.isNotEmpty() && it != "EU" },
                serverLabel = when {
                    // В режиме Smart DNS «сервер» — адрес DNS, а не тег узла.
                    isSmartDns || snapshot.smartDnsMode ->
                        snapshot.currentNodeLabel.ifEmpty { snapshot.currentNode }
                    else -> nodeLabelOf(snapshot)
                },
                // Пинг <= 0 — «измерения ещё не было»: для виджета это прочерк.
                pingMs = snapshot.pingMs.takeIf { it > 0 }?.toLong(),
                geminiVerified = snapshot.geminiStatus == GeminiRegions.Status.OK,
                downloadSpeedText = snapshot.rxBytesPerSec
                    .takeIf { it > 0 }
                    ?.let { TunnelState.formatSpeed(it) }
            )
        }

        /**
         * Подпись узла как на главной: реальная страна из пробы важнее тега `EU-…`,
         * иначе «Европа» вводила бы в заблуждение при выходе через США.
         */
        private fun nodeLabelOf(snapshot: TunnelState.Snapshot): String {
            if (snapshot.currentNode.isEmpty()) return ""
            val probed = snapshot.countryCode?.takeIf { it.isNotEmpty() && it != "EU" }
            val country = if (probed != null) {
                GeminiRegions.label(probed).substringAfter(' ').trim()
            } else {
                TunnelUi.countryNameOfTag(snapshot.currentNode)
            }
            return if (country.isEmpty()) snapshot.currentNode else "$country · ${snapshot.currentNode}"
        }

        /** Три действия виджета: открыть приложение, вкл/выкл VPN, сменить узел. */
        private fun buildActions(context: Context): TunnelWidgetRenderer.Actions {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val openApp = PendingIntent.getActivity(
                context,
                REQUEST_OPEN_APP,
                Intent(context, MainActivity::class.java),
                flags
            )
            val toggleVpn = PendingIntent.getBroadcast(
                context,
                REQUEST_TOGGLE,
                Intent(context, TunnelWidgetProvider::class.java).apply {
                    action = ACTION_WIDGET_TOGGLE
                },
                flags
            )
            val switchNode = PendingIntent.getBroadcast(
                context,
                REQUEST_SWITCH,
                Intent(context, TunnelWidgetProvider::class.java).apply {
                    action = ACTION_WIDGET_SWITCH
                },
                flags
            )
            return TunnelWidgetRenderer.Actions(
                openApp = openApp,
                toggleVpn = toggleVpn,
                switchNode = switchNode
            )
        }

        /** Открыть приложение: из виджета Activity всегда стартует в новой задаче. */
        private fun openApp(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }.onFailure { AppLog.w(TAG, "Не удалось открыть приложение из виджета", it) }
        }

        /**
         * Кнопка питания. В режиме v2rayNG туннелем управляет чужое приложение — открываем
         * экран. Иначе: работает — останавливаем; не работает — стартуем (или просим
         * VPN-разрешение через приложение, если его ещё нет).
         */
        private fun toggleTunnel(context: Context) {
            if (Prefs.getMode(context) == Prefs.MODE_V2RAYNG) {
                openApp(context)
                requestUpdate(context, force = true)
                return
            }
            if (TunnelVpnService.isRunning) {
                runCatching {
                    context.startService(
                        Intent(context, TunnelVpnService::class.java).apply {
                            action = TunnelVpnService.ACTION_STOP
                        }
                    )
                }.onFailure { AppLog.w(TAG, "Не удалось остановить туннель из виджета", it) }
            } else if (VpnService.prepare(context) != null) {
                // Разрешение выдаётся только в Activity: без него ACTION_START молча умрёт.
                openApp(context)
            } else {
                runCatching {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, TunnelVpnService::class.java).apply {
                            action = TunnelVpnService.ACTION_START
                        }
                    )
                }.onFailure { AppLog.w(TAG, "Не удалось запустить туннель из виджета", it) }
            }
            // Отклик на тап до ответа сервиса: иначе лаунчер держит старую картинку.
            requestUpdate(context, force = true)
        }

        /**
         * «Сменить узел»: та же команда, что у кнопки «Сменить» в приложении
         * ([TunnelVpnService.ACTION_SWITCH_SERVER] + [TunnelVpnService.EXTRA_MANUAL]).
         * У v2rayNG и Smart DNS узлов нет — кнопка там не показывается.
         */
        private fun switchNode(context: Context) {
            val mode = Prefs.getMode(context)
            if (!TunnelVpnService.isRunning) return
            if (mode == Prefs.MODE_V2RAYNG || mode == Prefs.MODE_SMART_DNS) return
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_SWITCH_SERVER
                        putExtra(TunnelVpnService.EXTRA_MANUAL, true)
                    }
                )
            }.onFailure { AppLog.w(TAG, "Не удалось сменить узел из виджета", it) }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        // Лаунчер сообщил новый размер ячейки: на Android 11 и ниже именно эти границы
        // выбирают раскладку 1×1 / 2×1 / 2×2, поэтому перерисовываем сразу.
        updateWidgets(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_TOGGLE -> toggleTunnel(context)
            ACTION_WIDGET_SWITCH -> switchNode(context)
        }
    }

}
