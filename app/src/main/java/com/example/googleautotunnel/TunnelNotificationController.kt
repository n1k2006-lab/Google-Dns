package com.example.googleautotunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.view.View
import android.widget.RemoteViews

/**
 * Уведомления VPN-сервиса: постоянная шторка со статусом/скоростью и список серверов.
 *
 * Все обновления основного уведомления после первичного [startForeground] идут через
 * `NotificationManager.notify()` на главном потоке с проверкой [isRunning], поэтому
 * выключенный VPN не получает «зомби»-уведомление от запоздавшего фонового потока.
 *
 * Логика вынесена из `TunnelVpnService`, потому что сам сервис на JVM не протестируешь
 * (Android API + libbox): чистая сборка строк статуса и строк списка серверов покрыта
 * unit-тестами ([TunnelNotificationControllerTest]).
 */
class TunnelNotificationController(
    private val context: Context,
    private val mainHandler: Handler,
    private val clashApi: ClashApiClient,
    private val workers: BackgroundWorkers,
    private val isRunning: () -> Boolean,
    private val isCancelled: () -> Boolean,
    private val startForegroundFn: (id: Int, notification: Notification) -> Unit,
    private val loadFavorites: () -> Set<String>,
    private val loadBlacklisted: () -> Set<String>,
    private val loadCountryCache: () -> Map<String, NodeCountryCache.Entry>,
    private val formatNodeLabel: (nodeTag: String, delay: Int) -> String,
    private val delayTimeoutMs: Int,
    private val delayParallelism: Int
) {

    companion object {
        const val CHANNEL_ID = "tunnel_channel"
        const val CHANNEL_ID_SERVERS = "tunnel_servers"
        const val NOTIFICATION_ID = 1001
        const val SERVERS_NOTIFICATION_ID = 1002

        private const val WORKER_PICKER = "pickerNotifThread"
        private const val OPEN_APP_REQUEST_CODE = 5
        private const val SERVER_ROW_REQUEST_BASE = 100
        private const val SERVER_PAGE_REQUEST_BASE = 120
        private const val PICKER_CHECK_REQUEST = 500
        /** Сколько ждём пинги серверов, прежде чем показать строку в шторке. */
        private const val MAX_PICKER_PING_WAIT_MS = 8_000L

        // RemoteViews в уведомлении не умеет AdapterView: строки списка фиксированные.
        private val PICKER_ROWS = intArrayOf(
            R.id.serverRow0,
            R.id.serverRow1,
            R.id.serverRow2,
            R.id.serverRow3,
            R.id.serverRow4
        )

        /**
         * Собирает двухстрочный текст уведомления «базовый статус + скорость/пинг».
         * Возвращает пару `(новая базовая строка, итоговый текст)`.
         * Чистая функция — покрыта JVM-тестами.
         */
        fun composeStatsNotification(
            previousBaseLine: String,
            currentNotifText: String,
            rxBytesPerSec: Long,
            txBytesPerSec: Long,
            pingMs: Int
        ): Pair<String, String> {
            val pingStr = if (pingMs > 0) " | $pingMs мс" else ""
            val rxStr = TunnelState.formatSpeed(rxBytesPerSec)
            val txStr = TunnelState.formatSpeed(txBytesPerSec)
            val statsLine = "↓ $rxStr ↑ $txStr$pingStr"
            val firstLine = currentNotifText.substringBefore('\n')
            val baseLine = if (firstLine.isNotEmpty() && !firstLine.startsWith("↓ ")) {
                firstLine
            } else {
                previousBaseLine
            }
            return baseLine to "$baseLine\n$statsLine"
        }

        /** Форматирует строку сервера для RemoteViews шторки. */
        fun formatPickerRowText(entry: PickerEntry): String {
            val marker = when {
                entry.blacklisted -> "🙈 "
                entry.current && entry.favorite -> "▶ ⭐ "
                entry.current -> "▶ "
                entry.favorite -> "⭐ "
                else -> ""
            }
            // Мёртвому узлу метка Gemini не нужна: он всё равно не подключится.
            // Но скрытый узел помечаем всегда: видно, почему он внизу списка.
            val badge = when {
                entry.blacklisted -> ServerPickerModel.HIDDEN_BADGE
                entry.dead -> TunnelUi.DEAD_BADGE
                else -> entry.badge
            }
            val delayStr = if (!entry.dead && entry.delay > 0) " · ${entry.delay} мс" else ""
            return "$marker${entry.label} · $badge · ${entry.name}$delayStr"
        }
    }

    /** Один сервер в списке шторки. */
    data class PickerEntry(
        val name: String,
        val label: String,
        /** Метка проверки Gemini: ✅ Gemini / 🚫 Gemini нет / ❔ не проверен. */
        val badge: String,
        val delay: Int,
        val current: Boolean,
        val favorite: Boolean,
        /** Узел в чёрном списке: показывается внизу с меткой «🙈 скрыт». */
        val blacklisted: Boolean,
        val rank: Int,
        /** Пинг не прошёл: узел не отвечает. */
        val dead: Boolean = false
    )

    /** Текущая страница списка серверов в шторке (по 5 строк). */
    @Volatile
    private var pickerPage: Int = 0

    /** Последняя строка уведомления: пишут поток монитора и рабочие потоки. */
    @Volatile
    private var lastNotifText: String = "Подключение..."

    /** Строка статуса без скорости: пишет поток монитора, читают рабочие потоки. */
    @Volatile
    private var baseNotifLine: String = "Туннель активен"

    /** Создаёт оба канала уведомлений один раз в `Service.onCreate()`. */
    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Google Auto-Tunnel", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID_SERVERS,
                "Список серверов",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    /** Первичный запуск foreground-уведомления (вызывать только на Main Thread при старте). */
    fun startForeground(text: String) {
        lastNotifText = text
        val firstLine = text.substringBefore('\n')
        if (firstLine.isNotEmpty() && !firstLine.startsWith("↓ ")) {
            baseNotifLine = firstLine
        }
        startForegroundFn(NOTIFICATION_ID, buildMainNotification(text))
    }

    /**
     * Обновление статуса: `notify()` всегда на Main Thread, иначе после остановки VPN
     * в шторке оставалось «зомби»-уведомление уже выключенного туннеля.
     */
    fun update(text: String) {
        mainHandler.post {
            if (!isRunning()) return@post
            lastNotifText = text
            context.getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildMainNotification(text))
        }
    }

    /** Обновляет вторую строку (скорость + пинг), если текст реально изменился. */
    fun updateStats(rxBytesPerSec: Long, txBytesPerSec: Long, pingMs: Int) {
        val (newBase, newText) = composeStatsNotification(
            previousBaseLine = baseNotifLine,
            currentNotifText = lastNotifText,
            rxBytesPerSec = rxBytesPerSec,
            txBytesPerSec = txBytesPerSec,
            pingMs = pingMs
        )
        baseNotifLine = newBase
        if (newText != lastNotifText) {
            update(newText)
        }
    }

    /** Добавляет или убирает пометку избранного `★ ` у текущей строки статуса. */
    fun setStarredPrefix(starred: Boolean) {
        val current = lastNotifText
        val updated = if (starred) {
            if (current.startsWith("★ ")) current else "★ $current"
        } else {
            current.removePrefix("★ ")
        }
        update(updated)
    }

    /** Список в шторке больше не нужен: сервер выбран. */
    fun cancelServerPicker() {
        context.getSystemService(NotificationManager::class.java)?.cancel(SERVERS_NOTIFICATION_ID)
    }

    /** Перерисовывает список серверов в шторке, если уведомление сейчас открыто. */
    fun refreshPickerIfVisible() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val visible = try {
            manager.activeNotifications?.any { it.id == SERVERS_NOTIFICATION_ID } == true
        } catch (_: Exception) {
            false
        }
        if (visible) showServerPicker(pickerPage)
    }

    /**
     * Показывает список серверов в шторке (по 5 строк на странице):
     * 1) мгновенно публикует список с кэшированными пингами из `urltest`;
     * 2) в фоне замеряет пинг 5 видимых узлов и обновляет уведомление с точными
     *    задержками / ⛔ у мёртвых.
     */
    fun showServerPicker(requestedPage: Int) {
        pickerPage = requestedPage
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        // Слот pickerNotifThread: stopTunnel() прерывает сборку списка, а повторное
        // открытие шторки отменяет предыдущую, чтобы не рисовать устаревшие строки.
        workers.start(WORKER_PICKER) {
            var entries = emptyList<PickerEntry>()
            var okCount = 0
            var blockedCount = 0
            var unknownCount = 0
            try {
                val proxies = clashApi.fetchProxies()
                val group = proxies?.optJSONObject("proxy")
                val all = group?.optJSONArray("all")
                if (proxies != null && group != null && all != null) {
                    val current = ClashApiClient.currentProxyNode(proxies)
                    val favorites = loadFavorites()
                    val blacklisted = loadBlacklisted()
                    val now = System.currentTimeMillis()
                    val cache = loadCountryCache()
                    val list = ArrayList<PickerEntry>(all.length())
                    for (i in 0 until all.length()) {
                        val name = all.optString(i, "")
                        if (name.isEmpty() || name == "auto") continue
                        val state = NodeStatusView.of(name, cache[name], now)
                        when (state.status) {
                            GeminiRegions.Status.OK -> okCount++
                            GeminiRegions.Status.UNSUPPORTED -> blockedCount++
                            GeminiRegions.Status.UNKNOWN -> unknownCount++
                        }
                        list.add(
                            PickerEntry(
                                name = name,
                                label = formatNodeLabel(name, 0),
                                badge = NodeStatusView.badge(state),
                                delay = ClashApiClient.lastDelay(proxies.optJSONObject(name)),
                                current = name == current,
                                favorite = name in favorites,
                                blacklisted = name in blacklisted,
                                rank = NodeStatusView.rank(state)
                            )
                        )
                    }
                    entries = list.sortedWith(
                        compareBy<PickerEntry>(
                            // Скрытые узлы — в самом низу: они не должны мешать выбору.
                            { it.blacklisted },
                            { !it.current },
                            { !it.favorite },
                            { it.rank },
                            { it.delay <= 0 },
                            { it.delay.coerceAtLeast(0) }
                        )
                    )
                }
            } catch (e: Exception) {
                AppLog.w(TunnelVpnService.TAG, "Не удалось получить список серверов для шторки", e)
            }

            if (isCancelled()) return@start

            val pageSize = PICKER_ROWS.size
            val pageCount = if (entries.isEmpty()) 1 else (entries.size + pageSize - 1) / pageSize
            val page = pickerPage.coerceIn(0, pageCount - 1)
            pickerPage = page

            val initialPageEntries = entries.drop(page * pageSize).take(pageSize)
            // 1. Сразу показываем список с пингами из urltest: шторка открывается
            //    мгновенно, не ожидая ни одного сетевого запроса.
            publishServerPicker(
                manager = manager,
                pageEntries = initialPageEntries,
                totalEmpty = entries.isEmpty(),
                okCount = okCount,
                blockedCount = blockedCount,
                unknownCount = unknownCount,
                page = page,
                pageCount = pageCount
            )

            if (initialPageEntries.isEmpty() || isCancelled()) return@start

            // 2. Уточняем пинги видимых строк: пять запросов — быстро, зато рядом
            //    с сервером видно задержку, а мёртвый узел получает метку ⛔.
            val measured = clashApi.measureDelays(
                nodes = initialPageEntries.map { it.name },
                timeoutMs = delayTimeoutMs,
                maxWaitMs = MAX_PICKER_PING_WAIT_MS,
                parallelism = delayParallelism,
                isCancelled = isCancelled
            )
            if (isCancelled() || measured.isEmpty()) return@start

            val updatedPageEntries = initialPageEntries.map { entry ->
                val ping = measured[entry.name]
                when {
                    ping != null && ping > 0 -> entry.copy(delay = ping, dead = false)
                    ping != null -> entry.copy(dead = true)
                    else -> entry
                }
            }
            publishServerPicker(
                manager = manager,
                pageEntries = updatedPageEntries,
                totalEmpty = false,
                okCount = okCount,
                blockedCount = blockedCount,
                unknownCount = unknownCount,
                page = page,
                pageCount = pageCount
            )
        }
    }

    /**
     * Публикует список серверов в шторке. Вызывается дважды: сразу с кэшированными
     * пингами из urltest (список не ждёт сети) и после измерения задержек — тогда
     * появляются актуальные значения и метки ⛔ у мёртвых узлов.
     */
    private fun publishServerPicker(
        manager: NotificationManager,
        pageEntries: List<PickerEntry>,
        totalEmpty: Boolean,
        okCount: Int,
        blockedCount: Int,
        unknownCount: Int,
        page: Int,
        pageCount: Int
    ) {
        // Пока собирали список, VPN могли выключить — не показываем строки мёртвого туннеля.
        if (isCancelled()) return

        val rootView = RemoteViews(context.packageName, R.layout.notification_server_picker)
        val subtitle = if (totalEmpty) {
            context.getString(R.string.server_picker_empty)
        } else {
            context.getString(
                R.string.server_picker_summary,
                okCount,
                blockedCount,
                unknownCount,
                page + 1,
                pageCount
            )
        }
        rootView.setTextViewText(
            R.id.serverPickerTitle,
            context.getString(R.string.server_picker_title)
        )
        rootView.setTextViewText(R.id.serverPickerSubtitle, subtitle)
        rootView.setViewVisibility(
            R.id.serverPickerEmpty,
            if (totalEmpty) View.VISIBLE else View.GONE
        )

        for (i in PICKER_ROWS.indices) {
            val rowId = PICKER_ROWS[i]
            val entry = pageEntries.getOrNull(i)
            if (entry == null) {
                rootView.setViewVisibility(rowId, View.GONE)
                continue
            }
            rootView.setTextViewText(rowId, formatPickerRowText(entry))
            rootView.setViewVisibility(rowId, View.VISIBLE)
            rootView.setOnClickPendingIntent(
                rowId,
                PendingIntent.getService(
                    context,
                    SERVER_ROW_REQUEST_BASE + i,
                    Intent(context, TunnelVpnService::class.java).apply {
                        action = TunnelVpnService.ACTION_SELECT_SERVER
                        putExtra(TunnelVpnService.EXTRA_SERVER_NAME, entry.name)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }

        // «Прокрутка» страницами: ListView/ScrollView в уведомлении недоступны.
        val hasPrev = page > 0
        val hasNext = page < pageCount - 1
        rootView.setViewVisibility(R.id.serverPagePrev, if (hasPrev) View.VISIBLE else View.GONE)
        rootView.setViewVisibility(R.id.serverPageNext, if (hasNext) View.VISIBLE else View.GONE)
        if (hasPrev) rootView.setOnClickPendingIntent(R.id.serverPagePrev, pickerPageIntent(page - 1))
        if (hasNext) rootView.setOnClickPendingIntent(R.id.serverPageNext, pickerPageIntent(page + 1))
        // Проверка Gemini прямо из списка: тот же полный проход, что и кнопкой в приложении.
        rootView.setOnClickPendingIntent(R.id.serverPickerCheck, pickerCheckIntent())

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID_SERVERS)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        builder
            .setContentTitle(context.getString(R.string.server_picker_title))
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(rootView)
            // Развёрнутая шторка на Android 12+ строит вид из bigContentView:
            // без него список серверов показывался бы только в компактном виде.
            .setCustomBigContentView(rootView)
            .setContentIntent(openAppPendingIntent())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)

        if (isCancelled()) return
        manager.notify(SERVERS_NOTIFICATION_ID, builder.build())
    }

    /**
     * Сборка основного уведомления. Канал уже создан в [ensureChannels]: здесь только
     * действия и текст, поэтому обновление статуса не создаёт NotificationChannel.
     */
    private fun buildMainNotification(text: String): Notification {
        val stopPendingIntent = PendingIntent.getService(
            context,
            0,
            Intent(context, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val switchPendingIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_SWITCH_SERVER
                // Ручное переключение из шторки работает и при закреплённом сервере.
                putExtra(TunnelVpnService.EXTRA_MANUAL, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pickPendingIntent = PendingIntent.getService(
            context,
            4,
            Intent(context, TunnelVpnService::class.java).apply {
                action = TunnelVpnService.ACTION_PICK_SERVER
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // В шторке оставляем ровно три кнопки: Android показывает столько actions, сколько
        // помещается в одну строку, и при пяти кнопках часть из них просто не отображалась.
        // Проверка Gemini переехала в список серверов ([showServerPicker]),
        // а избранное теперь переключается звёздочкой в списке серверов приложения.
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        return builder
            .setContentTitle("Google Auto-Tunnel")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setOngoing(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                Notification.Action.Builder(null, "Выбрать сервер", pickPendingIntent).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Сменить сервер", switchPendingIntent).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Остановить", stopPendingIntent).build()
            )
            // Android 12+ на некоторых прошивках (MagicOS/HarmonyOS) рисует
            // уведомление одной строкой: BigTextStyle показывает страну и пинг целиком.
            .setStyle(Notification.BigTextStyle().bigText(text))
            .build()
    }

    /** «Проверить Gemini» из шторки: полный проход по серверам, как кнопкой в приложении. */
    private fun pickerCheckIntent(): PendingIntent {
        val intent = Intent(context, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_VERIFY_GEMINI
            putExtra(TunnelVpnService.EXTRA_SWEEP_ALL, true)
        }
        return PendingIntent.getService(
            context,
            PICKER_CHECK_REQUEST,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun pickerPageIntent(page: Int): PendingIntent {
        val intent = Intent(context, TunnelVpnService::class.java).apply {
            action = TunnelVpnService.ACTION_PICKER_PAGE
            putExtra(TunnelVpnService.EXTRA_PAGE, page)
        }
        return PendingIntent.getService(
            context,
            SERVER_PAGE_REQUEST_BASE + page,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            OPEN_APP_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}