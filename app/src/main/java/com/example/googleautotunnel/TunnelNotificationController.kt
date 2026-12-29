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
 * Содержимое шторки собирает чистая функция [renderNotification] по стилю из настроек
 * ([NotificationStyle]): «Невидимое» и «Минимализм» идут в канал `IMPORTANCE_MIN`
 * (без второй иконки в статус-баре), «Подробное» — в `IMPORTANCE_LOW`. Одинаковое
 * содержимое повторно не публикуется, поэтому в простое шторка не дёргается.
 *
 * Все обновления основного уведомления после первичного [startForeground] идут через
 * `NotificationManager.notify()` на главном потоке с проверкой [isRunning], поэтому
 * выключенный VPN не получает «зомби»-уведомление от запоздавшего фонового потока.
 *
 * Логика вынесена из `TunnelVpnService`, потому что сам сервис на JVM не протестируешь
 * (Android API + libbox): чистая сборка содержимого уведомления и строк списка серверов
 * покрыта unit-тестами ([TunnelNotificationControllerTest]).
 */
class TunnelNotificationController(
    private val context: Context,
    private val mainHandler: Handler,
    private val clashApi: ClashApiClient,
    private val workers: BackgroundWorkers,
    private val isRunning: () -> Boolean,
    private val isCancelled: () -> Boolean,
    /**
     * Сервис уже выполняет остановку (`TunnelVpnService.stopTunnel`): уведомление
     * снято, и ни один запоздавший тик не имеет права вернуть его в шторку.
     * Второй, более ранний барьер — [isRunning]; вместе они закрывают оба окна гонки.
     */
    private val isStopping: () -> Boolean = { false },
    private val startForegroundFn: (id: Int, notification: Notification) -> Unit,
    private val loadFavorites: () -> Set<String>,
    private val loadBlacklisted: () -> Set<String>,
    private val loadCountryCache: () -> Map<String, NodeCountryCache.Entry>,
    private val formatNodeLabel: (nodeTag: String, delay: Int) -> String,
    private val delayTimeoutMs: Int,
    private val delayParallelism: Int,
    /** Стиль шторки из настроек (`minimal` / `compact` / `detailed`, см. [NotificationStyle]). */
    private val styleProvider: () -> String,
    /** Закреплён ли сервер: в заголовке появляется 🔒. */
    private val isPinMode: () -> Boolean,
    /** Живой снимок [TunnelState]: страна, вердикт Gemini, пинг и скорости. */
    private val snapshotProvider: () -> TunnelState.Snapshot = { TunnelState.snapshot() },
    /**
     * Режим «Только Smart DNS»: строки шторки — каталог DNS-серверов, а не узлы
     * подписки. Список строится из [Prefs.getSmartDnsEntries], статусы — из кэша.
     */
    private val isSmartDnsActive: () -> Boolean = { false },
    /** Адрес активного Smart DNS: подсветка «▶» и порядок строк в шторке. */
    private val smartDnsAddress: () -> String = { "" }
) {

    /** Кнопка шторки: набор зависит от стиля уведомления. */
    enum class ActionKind { PICK_SERVER, SWITCH_SERVER, STOP }

    /** Готовое содержимое уведомления под выбранный стиль. */
    data class RenderedNotification(
        val channelId: String,
        val title: String,
        val text: String,
        val bigText: String?,
        val actions: List<ActionKind>
    )

    companion object {
        /**
         * Канал для компактных стилей: `IMPORTANCE_MIN` не рисует вторую иконку сервиса
         * в верхней полоске статус-бара. Android кэширует importance по ID канала,
         * поэтому старый `tunnel_channel` больше не используется и удаляется.
         */
        const val CHANNEL_ID_MIN = "tunnel_channel_min"

        /** Канал «Подробного» стиля: `IMPORTANCE_LOW` (иконка в статус-баре остаётся). */
        const val CHANNEL_ID_LOW = "tunnel_channel_low"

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
         * Собирает готовое содержимое уведомления под выбранный стиль без дублей.
         *
         * Пинг печатается ровно один раз (он уже пришёл в `TunnelState.nodeChanged`),
         * «Google Auto-Tunnel» в заголовке остаётся только у «Подробного» стиля, а
         * скорость в компактных стилях показывается лишь при реальном трафике.
         * Чистая функция без Android API — покрыта JVM-тестами.
         */
        fun renderNotification(
            style: String,
            snapshot: TunnelState.Snapshot,
            isPinMode: Boolean,
            isStarred: Boolean,
            transientText: String?,
            detailedBaseLine: String,
            rxBytesPerSec: Long,
            txBytesPerSec: Long,
            pingMs: Int
        ): RenderedNotification {
            val normalizedStyle = NotificationStyle.normalize(style)
            val channelId = if (normalizedStyle == NotificationStyle.DETAILED) {
                CHANNEL_ID_LOW
            } else {
                CHANNEL_ID_MIN
            }
            val actions = when (normalizedStyle) {
                NotificationStyle.MINIMAL -> listOf(ActionKind.STOP)
                NotificationStyle.COMPACT -> listOf(ActionKind.SWITCH_SERVER, ActionKind.STOP)
                else -> listOf(ActionKind.PICK_SERVER, ActionKind.SWITCH_SERVER, ActionKind.STOP)
            }

            val effectivePing = if (pingMs > 0) pingMs else snapshot.pingMs
            val starPrefix = if (isStarred) "★ " else ""
            val pinSuffix = if (isPinMode) " 🔒" else ""

            if (normalizedStyle == NotificationStyle.DETAILED) {
                if (!transientText.isNullOrBlank()) {
                    return RenderedNotification(
                        channelId = channelId,
                        title = "Google Auto-Tunnel",
                        text = transientText,
                        bigText = transientText,
                        actions = actions
                    )
                }
                val cleanBase = detailedBaseLine.removePrefix("★ ")
                val baseWithMarks = buildString {
                    append(starPrefix)
                    append(cleanBase.ifEmpty { "Туннель активен" })
                    if (isPinMode && !cleanBase.endsWith("🔒")) append(" 🔒")
                }
                val hasStats = rxBytesPerSec >= 0L || txBytesPerSec >= 0L || effectivePing > 0
                val fullText = if (hasStats) {
                    val pingPart = if (effectivePing > 0) " · $effectivePing мс" else ""
                    val rxStr = TunnelState.formatSpeed(rxBytesPerSec)
                    val txStr = TunnelState.formatSpeed(txBytesPerSec)
                    "$baseWithMarks\n↓ $rxStr · ↑ $txStr$pingPart"
                } else {
                    baseWithMarks
                }
                return RenderedNotification(
                    channelId = channelId,
                    title = "Google Auto-Tunnel",
                    text = fullText,
                    bigText = fullText,
                    actions = actions
                )
            }

            // MINIMAL и COMPACT: при активном переключении/скане/ошибке показываем статус,
            // а в обычном режиме — только полезные данные без «Google Auto-Tunnel» и дублей.
            if (!transientText.isNullOrBlank()) {
                return RenderedNotification(
                    channelId = channelId,
                    title = transientText,
                    text = "",
                    bigText = null,
                    actions = actions
                )
            }

            val location = when {
                // Smart DNS: имя сервера («Xbox DNS (DoH)»), а не разбор URL как тега узла.
                snapshot.smartDnsMode -> snapshot.currentNodeLabel
                    .ifEmpty { snapshot.currentNode }
                    .ifEmpty { "Smart DNS" }
                snapshot.countryLabel.isNotEmpty() -> snapshot.countryLabel
                snapshot.currentNode.isNotEmpty() -> {
                    val code = GeminiRegions.codeOfTag(snapshot.currentNode)
                    if (code.isNotEmpty() && code != "EU") GeminiRegions.label(code)
                    else "🌍 ${snapshot.currentNode}"
                }
                else -> "Туннель активен"
            }
            val pingPart = if (effectivePing > 0) " · $effectivePing мс" else ""

            if (normalizedStyle == NotificationStyle.MINIMAL) {
                val geminiPart = when (snapshot.geminiStatus) {
                    GeminiRegions.Status.OK -> "Gemini ✅"
                    GeminiRegions.Status.UNSUPPORTED -> "Gemini 🚫"
                    GeminiRegions.Status.UNKNOWN -> ""
                }
                // В Smart DNS имя уже в заголовке: адрес DoH/DoT-сервера вторая строка
                // не должна дублировать длинным URL.
                val nodePart = if (snapshot.smartDnsMode) "" else snapshot.currentNode
                val body = listOf(geminiPart, nodePart)
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
                return RenderedNotification(
                    channelId = channelId,
                    title = "$starPrefix$location$pingPart$pinSuffix",
                    text = body,
                    bigText = null,
                    actions = actions
                )
            }

            // COMPACT («Минимализм» — по умолчанию)
            val geminiPart = if (snapshot.geminiStatus == GeminiRegions.Status.UNKNOWN) {
                ""
            } else {
                " · ${TunnelState.geminiMark(snapshot.geminiStatus)}"
            }
            val hasTraffic = rxBytesPerSec > 0L || txBytesPerSec > 0L
            val speedLine = if (hasTraffic) {
                "↓ ${TunnelState.formatSpeed(rxBytesPerSec)} · ↑ ${TunnelState.formatSpeed(txBytesPerSec)}"
            } else {
                ""
            }
            return RenderedNotification(
                channelId = channelId,
                title = "$starPrefix$location$pingPart$geminiPart$pinSuffix",
                text = speedLine,
                bigText = null,
                actions = actions
            )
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

    /**
     * Временная строка («Переключение сервера...», «⚠️ ...»): показывается вместо
     * обычного заголовка, пока узел не установился. `null` — обычный вид.
     */
    @Volatile
    private var transientText: String? = null

    /** Установившийся статус после старта/смены узла/проверки — база «Подробного» стиля. */
    @Volatile
    private var detailedBaseLine: String = "Туннель активен"

    /** Текущий узел в избранном: в заголовке появляется «★ ». */
    @Volatile
    private var isStarred: Boolean = false

    /** Последняя измеренная скорость приёма, байт/с; -1 — измерения ещё не было. */
    @Volatile
    private var lastRxRate: Long = -1L

    /** Последняя измеренная скорость отдачи, байт/с; -1 — измерения ещё не было. */
    @Volatile
    private var lastTxRate: Long = -1L

    /** Последний измеренный пинг, мс; -1 — не измерен. */
    @Volatile
    private var lastPingMs: Int = -1

    /** Что реально нарисовано в шторке: одинаковое содержимое не публикуем повторно. */
    @Volatile
    private var lastRendered: RenderedNotification? = null

    /**
     * Каналы создаются один раз в `Service.onCreate()`.
     *
     * Компактные стили идут в `IMPORTANCE_MIN` — Android не рисует вторую иконку
     * сервиса в верхней полоске статус-бара. Старый общий `tunnel_channel` удаляем:
     * его importance уже закэширован системой, поэтому понизить его на месте нельзя.
     */
    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val minimal = NotificationChannel(
            CHANNEL_ID_MIN,
            "Google Auto-Tunnel (незаметно)",
            NotificationManager.IMPORTANCE_MIN
        )
        minimal.setSound(null, null)
        minimal.enableVibration(false)
        minimal.setShowBadge(false)
        manager.createNotificationChannel(minimal)

        val detailed = NotificationChannel(
            CHANNEL_ID_LOW,
            "Google Auto-Tunnel",
            NotificationManager.IMPORTANCE_LOW
        )
        detailed.setSound(null, null)
        detailed.enableVibration(false)
        detailed.setShowBadge(false)
        manager.createNotificationChannel(detailed)

        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID_SERVERS,
                "Список серверов",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        manager.deleteNotificationChannel("tunnel_channel")
    }

    /**
     * Уведомление снято остановкой туннеля и воскрешать его нельзя.
     *
     * `isRunning == false` закрывает окно после сброса флагов, `isStopping` — окно
     * между командой «Отключить» и сбросом флагов: `notify()`/`startForeground()`
     * из запоздавшего тика (монитор скорости, смена узла, сборка списка серверов)
     * вернули бы в шторку «зомби»-уведомление уже выключенного VPN.
     */
    private fun silenced(): Boolean = isStopping() || !isRunning()

    /** Первичный запуск foreground-уведомления (вызывать только на Main Thread при старте). */
    fun startForeground(text: String) {
        if (silenced()) return
        // Новый запуск: прежние скорость/пинг/звезда относятся к прошлому туннелю.
        lastRxRate = -1L
        lastTxRate = -1L
        lastPingMs = -1
        isStarred = false
        transientText = text
        detailedBaseLine = text
        val rendered = currentRendered()
        lastRendered = rendered
        startForegroundFn(NOTIFICATION_ID, buildMainNotification(rendered))
    }

    /**
     * Временный шаг («Переключение сервера...», «Проверяю Gemini...», «⚠️ ...»).
     * `notify()` всегда на Main Thread, иначе после остановки VPN в шторке оставалось
     * «зомби»-уведомление уже выключенного туннеля.
     */
    fun update(text: String) {
        transientText = text
        publishIfChanged(force = false)
    }

    /** Установившийся статус узла: временный шаг убираем, базу «Подробного» обновляем. */
    fun onNodeStatusUpdated(detailedLine: String) {
        transientText = null
        detailedBaseLine = detailedLine
        publishIfChanged(force = false)
    }

    /**
     * Скорость и пинг из тика монитора. В «Невидимом» и в простое «Минимализма»
     * содержимое не меняется, поэтому `notify()` вообще не вызывается.
     */
    fun updateStats(rxBytesPerSec: Long, txBytesPerSec: Long, pingMs: Int) {
        lastRxRate = rxBytesPerSec
        lastTxRate = txBytesPerSec
        lastPingMs = pingMs
        publishIfChanged(force = false)
    }

    /** Добавляет или убирает пометку избранного `★ ` в заголовке. */
    fun setStarredPrefix(starred: Boolean) {
        isStarred = starred
        publishIfChanged(force = false)
    }

    /**
     * Стиль уведомления или закрепление сервера изменились в настройках.
     *
     * Перерисовка идёт через `startForeground`: только так Android переключает канал
     * `IMPORTANCE_MIN` ↔ `IMPORTANCE_LOW` и убирает/показывает иконку в статус-баре
     * без перезапуска VPN.
     */
    fun onStyleChanged() {
        mainHandler.post {
            if (silenced()) return@post
            val rendered = currentRendered()
            lastRendered = rendered
            startForegroundFn(NOTIFICATION_ID, buildMainNotification(rendered))
        }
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
        // Остановка уже началась: список серверов не должен всплыть в шторке.
        if (silenced()) return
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
                if (isSmartDnsActive()) {
                    // «Только Smart DNS»: Clash API в этом режиме нет — список берём из
                    // каталога, а статус и задержку — из кэша честных проверок.
                    val now = System.currentTimeMillis()
                    val cache = Prefs.getSmartDnsCache(context)
                    val rows = SmartDnsListModel.rows(
                        entries = Prefs.getSmartDnsEntries(context),
                        currentAddress = smartDnsAddress(),
                        selectedAddress = Prefs.getSelectedSmartDns(context),
                        cache = cache,
                        query = "",
                        now = now
                    )
                    val list = ArrayList<PickerEntry>(rows.size)
                    for (row in rows) {
                        val rank = when (row.status) {
                            GeminiRegions.Status.OK -> 0
                            GeminiRegions.Status.UNKNOWN -> 1
                            GeminiRegions.Status.UNSUPPORTED -> 2
                        }
                        when (row.status) {
                            GeminiRegions.Status.OK -> okCount++
                            GeminiRegions.Status.UNSUPPORTED -> blockedCount++
                            GeminiRegions.Status.UNKNOWN -> unknownCount++
                        }
                        list.add(
                            PickerEntry(
                                // В шторке «имя» строки — адрес DNS: его и присылает
                                // ACTION_SELECT_SERVER как EXTRA_SERVER_NAME.
                                name = row.address,
                                label = row.name,
                                badge = row.badgeText,
                                delay = row.latencyMs,
                                current = row.isCurrent,
                                favorite = false,
                                blacklisted = false,
                                rank = rank
                            )
                        )
                    }
                    entries = list
                } else {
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

            // В Smart DNS пинг берётся из кэша честных проб: Clash API здесь нет.
            if (initialPageEntries.isEmpty() || isCancelled() || isSmartDnsActive()) return@start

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

        if (isCancelled() || silenced()) return
        manager.notify(SERVERS_NOTIFICATION_ID, builder.build())
    }

    /** Текущее содержимое уведомления под выбранный стиль (без публикации). */
    private fun currentRendered(): RenderedNotification = renderNotification(
        style = styleProvider(),
        snapshot = snapshotProvider(),
        isPinMode = isPinMode(),
        isStarred = isStarred,
        transientText = transientText,
        detailedBaseLine = detailedBaseLine,
        rxBytesPerSec = lastRxRate,
        txBytesPerSec = lastTxRate,
        pingMs = lastPingMs
    )

    /**
     * Публикация «только при изменении»: в «Невидимом» стиле и в простое «Минимализма»
     * одинаковый [RenderedNotification] не перерисовывает шторку вообще.
     */
    private fun publishIfChanged(force: Boolean) {
        mainHandler.post {
            if (silenced()) return@post
            val rendered = currentRendered()
            if (!force && rendered == lastRendered) return@post
            lastRendered = rendered
            context.getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildMainNotification(rendered))
        }
    }

    /**
     * Сборка основного уведомления из готового [RenderedNotification].
     * Каналы уже созданы в [ensureChannels]: здесь только текст и кнопки, поэтому
     * обновление статуса не создаёт NotificationChannel и не дублирует строки.
     */
    private fun buildMainNotification(rendered: RenderedNotification): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, rendered.channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        builder
            .setContentTitle(rendered.title)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setOngoing(true)
            // Анти-шум: постоянное уведомление службы не должно «звенеть» при каждом
            // обновлении скорости и не показывает отметку времени.
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())

        if (rendered.text.isNotEmpty()) builder.setContentText(rendered.text)
        // Android 12+ на некоторых прошивках (MagicOS/HarmonyOS) рисует уведомление
        // одной строкой: BigTextStyle показывает заголовок и данные целиком.
        if (!rendered.bigText.isNullOrEmpty()) {
            builder.setStyle(Notification.BigTextStyle().bigText(rendered.bigText))
        }

        // Кнопок ровно столько, сколько помещается в одну строку шторки: набор зависит
        // от стиля (одна «Остановить» / «Сменить» + «Стоп» / три полных действия).
        for (action in rendered.actions) {
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    actionLabel(action, rendered),
                    actionIntent(action)
                ).build()
            )
        }
        return builder.build()
    }

    /** Подпись кнопки шторки под текущий стиль. */
    private fun actionLabel(action: ActionKind, rendered: RenderedNotification): String =
        when (action) {
            ActionKind.PICK_SERVER -> "Выбрать сервер"
            // «Подробное» — единственный стиль с кнопкой выбора сервера в шторке.
            ActionKind.SWITCH_SERVER ->
                if (ActionKind.PICK_SERVER in rendered.actions) "Сменить сервер" else "Сменить"
            ActionKind.STOP -> if (rendered.actions.size == 2) "Стоп" else "Остановить"
        }

    /** PendingIntent действия уведомления. */
    private fun actionIntent(action: ActionKind): PendingIntent {
        val (requestCode, intent) = when (action) {
            ActionKind.STOP -> 0 to Intent(context, TunnelVpnService::class.java).apply {
                this.action = TunnelVpnService.ACTION_STOP
            }
            ActionKind.SWITCH_SERVER -> 1 to Intent(context, TunnelVpnService::class.java).apply {
                this.action = TunnelVpnService.ACTION_SWITCH_SERVER
                // Ручное переключение из шторки работает и при закреплённом сервере.
                putExtra(TunnelVpnService.EXTRA_MANUAL, true)
            }
            ActionKind.PICK_SERVER -> 4 to Intent(context, TunnelVpnService::class.java).apply {
                this.action = TunnelVpnService.ACTION_PICK_SERVER
            }
        }
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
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