package com.example.googleautotunnel

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import java.io.File

class TunnelVpnService : VpnService() {

    companion object {
        const val TAG = "TunnelVpnService"
        const val ACTION_START = "com.example.googleautotunnel.START"
        const val ACTION_STOP = "com.example.googleautotunnel.STOP"
        /**
         * «Применить»: мягкий перезапуск. Аккуратно закрывает TUN/libbox и сразу
         * поднимает их заново под новые настройки (AdGuard DNS, список приложений,
         * режим Split Tunneling, подписки). Переходы идут через [TunnelLifecycle],
         * поэтому быстрые старт/стоп/рестарт не оставляют второй libbox без владельца.
         */
        const val ACTION_RESTART = "com.example.googleautotunnel.RESTART"
        /**
         * «Обновить базу» при работающем VPN: подписка скачивается через активный
         * туннель (при необходимости — через локальный прокси), кэш меняется только
         * после успеха, и лишь затем туннель перезапускается. Если загрузка упала,
         * старая база остаётся рабочей.
         */
        const val ACTION_REFRESH_SUBSCRIPTION = "com.example.googleautotunnel.REFRESH_SUBSCRIPTION"
        const val ACTION_SWITCH_SERVER = "com.example.googleautotunnel.SWITCH_SERVER"
        const val ACTION_UPDATE_MODE = "com.example.googleautotunnel.UPDATE_MODE"
        /**
         * Стиль уведомления или закрепление сервера изменились в настройках: шторку
         * нужно перерисовать (и сменить канал `IMPORTANCE_MIN` ↔ `IMPORTANCE_LOW`)
         * без перезапуска туннеля.
         */
        const val ACTION_UPDATE_NOTIFICATION_STYLE =
            "com.example.googleautotunnel.UPDATE_NOTIFICATION_STYLE"
        const val ACTION_PIN_NODE = "com.example.googleautotunnel.PIN_NODE"
        const val EXTRA_MANUAL = "manual"
        /** ACTION_START от AppMonitorService: туннель поднят автоматически. */
        const val EXTRA_STARTED_BY_MONITOR = "started_by_monitor"
        const val KEY_PIN_NODE = "pin_node"
        const val ACTION_TOGGLE_FAVORITE = "com.example.googleautotunnel.TOGGLE_FAVORITE"
        const val ACTION_SELECT_SERVER = "com.example.googleautotunnel.SELECT_SERVER"
        const val EXTRA_SERVER_NAME = "server_name"
        /** Старый одиночный избранный узел: читается для миграции в [KEY_FAVORITE_NODES]. */
        const val KEY_FAVORITE_NODE = "favorite_node"
        /** Набор избранных узлов (JSON-массив в `tunnel_prefs`, см. [NodeSelection]). */
        const val KEY_FAVORITE_NODES = "favorite_nodes"
        /** Постоянный чёрный список узлов: не участвуют в автопереключении. */
        const val KEY_BLACKLISTED_NODES = "blacklisted_nodes"
        /** Переключить узел ([EXTRA_SERVER_NAME]) в чёрном списке. */
        const val ACTION_TOGGLE_BLACKLIST = "com.example.googleautotunnel.TOGGLE_BLACKLIST"
        const val ACTION_SCREEN_OFF_TIMEOUT = "com.example.googleautotunnel.SCREEN_OFF_TIMEOUT"
        const val ACTION_VERIFY_GEMINI = "com.example.googleautotunnel.VERIFY_GEMINI"
        /** Полный проход «ПРОВЕРИТЬ GEMINI»: проверить каждый сервер и оставить метки в списке. */
        const val EXTRA_SWEEP_ALL = "sweep_all"
        const val ACTION_TRUST_NODE = "com.example.googleautotunnel.TRUST_NODE"
        /** «Стоп скан»: прервать идущую проверку Gemini, не выключая туннель. */
        const val ACTION_CANCEL_SCAN = "com.example.googleautotunnel.CANCEL_SCAN"

        const val PREFS_NAME = "tunnel_prefs"
        const val KEY_STOP_MODE = "stop_mode"
        /** Кэш «узел → реальная страна выхода» (JSON, см. NodeCountryCache). */
        const val KEY_NODE_COUNTRY_CACHE = "node_country_cache"
        /** Включён ли AdGuard DNS (94.140.14.14) вместо обычного 1.1.1.1. */
        const val KEY_ADBLOCK_DNS = "adblock_dns"

        /**
         * Понятная причина, когда пользователь выключил все источники подписок
         * (тумблерами в настройках или правкой бэкапа): молча подставлять
         * [Prefs.DEFAULT_SUB_URL] нельзя — качалось бы то, что он отключил.
         */
        const val ERROR_ALL_SUBSCRIPTIONS_DISABLED =
            "Все подписки выключены — включите хотя бы одну в настройках"
        const val MODE_SCREEN_OFF = "screen_off"
        const val MODE_IDLE = "idle"
        const val MODE_MANUAL = "manual"

        /** Слоты фоновых потоков (см. [BackgroundWorkers]). */
        private const val WORKER_SWITCH = "switchThread"
        private const val WORKER_COUNTRY_SYNC = "countrySyncThread"
        /** Закрепление текущего узла (галочка «закрепить» в приложении). */
        private const val WORKER_PIN = "pinThread"
        /** Звезда «в избранном» для текущего узла. */
        private const val WORKER_FAVORITE = "favoriteThread"
        /** Переключение узла в чёрном списке. */
        private const val WORKER_BLACKLIST = "blacklistThread"
        /** Фоновая докачка базы конфига. */
        private const val WORKER_CACHE_REFRESH = "cacheRefreshThread"
        /** Подъём libbox/TUN: новый запуск не должен идти поверх старого. */
        private const val WORKER_START = "startThread"
        /** Сброс зависших соединений после смены физической сети. */
        private const val WORKER_NET_RESET = "netResetThread"
        /** Проверка активного Smart DNS (запуск и плановый health-check). */
        private const val WORKER_SMART_DNS_PROBE = "smartDnsProbeThread"
        /**
         * Скан Smart DNS: тот же слот, что у проверки Gemini (`GeminiScanner`),
         * поэтому «Стоп скан» гасит любую из них и два скана не идут одновременно.
         */
        private const val WORKER_SCAN = "scanThread"

        /** Список серверов в шторке живёт в [TunnelNotificationController]. */
        const val ACTION_PICK_SERVER = "com.example.googleautotunnel.PICK_SERVER"
        const val ACTION_PICKER_PAGE = "com.example.googleautotunnel.PICKER_PAGE"
        const val EXTRA_PAGE = "page"
        /**
         * Кэш собранного конфига. Имя версионируется: при смене схемы (4 слота проб,
         * отдельные порты 2080..2083, формат sing-box v1.11) старый кэш обязан быть
         * пересобран, иначе ядро получило бы устаревшие поля (`inet4_address`,
         * `sniff`, `dns-out`).
         */
        const val CACHE_FILE_NAME = "singbox_config_v15.json"

        /**
         * Кэши предыдущих версий схемы. Удаляются при старте и при записи нового кэша:
         * кроме устаревшего формата они ещё и занимали место в `filesDir`.
         */
        private val LEGACY_CACHE_FILE_NAMES = listOf(
            "singbox_config_v13.json",
            "singbox_config_v14.json"
        )
        private const val REFRESH_INTERVAL_MS = 30 * 60 * 1000L
        private const val SCREEN_OFF_TIMEOUT_MS = 60_000L
        private const val IDLE_TIMEOUT_MS = 180_000L
        private const val STATS_INTERVAL_MS = 3_000L
        private const val STATS_INTERVAL_SCREEN_OFF_MS = 15_000L
        /**
         * Тик монитора — раз в 3 секунды, но плитке и виджету столько обновлений не нужно:
         * скорость уходит в SystemUI не чаще раза в 5 секунд (смена узла/пинга — сразу).
         */
        private const val UI_SPEED_REFRESH_MS = 5_000L
        /** Пауза после переключения узла, чтобы sing-box успел поднять соединение. */
        private const val WARMUP_DELAY_MS = 700L
        /**
         * Таймаут и параллельность замеров задержки берутся из [ClashApiClient]:
         * единая точка правды, чтобы скан Gemini и список серверов не расходились.
         */
        private const val DELAY_TIMEOUT_MS = ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS
        private const val DELAY_CHECK_PARALLELISM = ClashApiClient.DEFAULT_DELAY_PARALLELISM
        /**
         * Лёгкая проверка связности текущего узла (watchdog): одна проба раз в 25 секунд
         * с включённым экраном. Чаще не нужно — радиомодуль и так будится трафиком,
         * а три подряд сбоя ([ConnectivityWatchdog.FAILURE_THRESHOLD]) уже дают
         * уверенное решение о смене сервера.
         */
        private const val WATCHDOG_INTERVAL_MS = 25_000L
        /** С погашенным экраном пробуем вчетверо реже: батарея важнее скорости реакции. */
        private const val WATCHDOG_INTERVAL_SCREEN_OFF_MS = 100_000L

        /**
         * Проверка активного Smart DNS раз в 5 минут (при включённом экране): у режима
         * нет группы `proxy`, поэтому watchdog меряет не узел, а сам DNS-сервер.
         */
        private const val SMART_DNS_HEALTH_INTERVAL_MS = 5 * 60 * 1000L

        /**
         * Пауза перед повторной пробой Smart DNS, если первая вернула `UNKNOWN` при
         * живом физическом интернете. Без повтора одиночный таймаут заставлял watchdog
         * ждать ещё два тика по 5 минут до переключения сервера.
         */
        private const val SMART_DNS_RETRY_DELAY_MS = 10_000L

        /** Шаг ожидания перед повтором: между шагами проверяем отмену работы. */
        private const val SMART_DNS_RETRY_STEP_MS = 1_000L

        /**
         * Страховка остановки: если закрытие libbox затянулось, сервис гасим по таймеру,
         * иначе в шторке оставалась бы иконка «VPN» уже выключенного туннеля.
         */
        private const val STOP_SELF_WATCHDOG_MS = 1_500L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isReady: Boolean = false
            private set

        /**
         * Туннель поднял AppMonitorService, а не пользователь. Пока флаг true, монитор
         * вправе выключить туннель при уходе из целевого приложения. Ручной старт или
         * ручное переключение сервера сбрасывают флаг: такой туннель не гасим.
         */
        @Volatile
        var startedByMonitor: Boolean = false
            private set
    }

    @Volatile
    private var boxService: BoxService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Идёт остановка туннеля: уведомление уже снято, и ни один запоздавший тик
     * (монитор скорости, смена узла, сборка списка серверов) не имеет права вернуть
     * его в шторку. Сбрасывается в [startTunnel].
     */
    @Volatile
    private var stopping = false

    /**
     * Страховка остановки: закрытие libbox идёт в [closeExecutor], но даже если движок
     * залип, сервис обязан умереть — вместе с ним Android снимает VPN-интерфейс и
     * остатки шторки. В нормальном сценарии `stopSelf()` приходит раньше таймера.
     */
    private val stopSelfWatchdog = Runnable {
        // `stopping` здесь не проверяем: во время остановки он всегда true, а именно
        // этот случай и страхуем. Достаточно того, что туннель выключен, ресурсы
        // забраны и перезапуск не заказан.
        if (!isRunning && boxService == null && !restartPending) {
            AppLog.w(TAG, "Закрытие libbox затянулось — гасим сервис по таймауту")
            stopSelf()
        }
    }

    /**
     * Туннель поднят в режиме «Только Smart DNS»: подписок, группы `proxy` и сканера
     * узлов нет, а «сервер» — сам DNS-адрес. Флаг выставляется при старте сессии и
     * сбрасывается в [stopTunnel].
     */
    @Volatile
    private var activeSmartDnsSession = false

    /** Нормализованный адрес активного Smart DNS (ключ кэша проверок). */
    @Volatile
    private var activeSmartDnsAddress = ""

    /** Последняя измеренная задержка активного Smart DNS, мс; -1 — не измерена. */
    @Volatile
    private var activeSmartDnsPingMs = -1

    /** Идёт скан Smart DNS: health-check в мониторе его не дублирует. */
    @Volatile
    private var smartDnsScanActive = false

    /** Когда последний раз проверяли активный Smart DNS (health-check раз в 5 минут). */
    @Volatile
    private var lastSmartDnsProbeAt = 0L

    /** Чтение-запись кэша проверок целиком: проба, скан и health-check не теряют записи. */
    private val smartDnsCacheLock = Any()

    /**
     * Клиент локального Clash API: HTTP и разбор JSON живут в [ClashApiClient],
     * чтобы сервис и экраны приложения не дублировали одни и те же запросы.
     */
    private val clashApi: ClashApiClient by lazy { ClashApiClient.forContext(this) }

    /**
     * Проверки Gemini, кэш стран узлов и health-watch активного сервера.
     * Сервис остаётся оркестратором жизненного цикла туннеля, а вся логика проб
     * (probe-селектор, локальный прокси, отчёты) живёт в [GeminiScanner].
     */
    private val geminiScanner: GeminiScanner by lazy {
        GeminiScanner(
            context = this,
            clashApi = clashApi,
            workers = workers,
            isRunning = { isRunning },
            isCancelled = ::isCancelled,
            isPinMode = ::isPinMode,
            nodeStatusText = ::nodeStatusText,
            formatNodeLabel = ::formatNodeLabel,
            loadBlacklisted = ::getBlacklistedNodes,
            selectNode = ::selectNodeInternal,
            clearIgnoredNodes = { ignoredNodes.clear() },
            saveLastNode = { node ->
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(NodeSelection.KEY_LAST_NODE, node)
                    .apply()
            },
            updateNotification = { text -> notifications.update(text) },
            onNodeStatusUpdated = { text -> notifications.onNodeStatusUpdated(text) },
            refreshPickerIfVisible = { notifications.refreshPickerIfVisible() },
            requestTileAndWidget = ::requestTileAndWidget,
            toast = ::toast,
            delayTimeoutMs = DELAY_TIMEOUT_MS,
            delayParallelism = DELAY_CHECK_PARALLELISM
        )
    }

    /**
     * Шторка уведомлений: каналы, постоянный статус со скоростью и список серверов.
     * Логика вынесена из сервиса, чтобы он занимался только жизненным циклом туннеля.
     */
    private val notifications: TunnelNotificationController by lazy {
        TunnelNotificationController(
            context = this,
            mainHandler = mainHandler,
            clashApi = clashApi,
            workers = workers,
            isRunning = { isRunning },
            isCancelled = ::isCancelled,
            // Остановка уже началась: снятое уведомление нельзя «воскресить» тиком.
            isStopping = { stopping },
            startForegroundFn = { id, notification -> startForeground(id, notification) },
            loadFavorites = { favoriteNodes(getSharedPreferences(PREFS_NAME, MODE_PRIVATE)) },
            loadBlacklisted = ::getBlacklistedNodes,
            loadCountryCache = { geminiScanner.loadCountryCache() },
            formatNodeLabel = ::formatNodeLabel,
            delayTimeoutMs = DELAY_TIMEOUT_MS,
            delayParallelism = DELAY_CHECK_PARALLELISM,
            styleProvider = { Prefs.getNotificationStyle(this) },
            isPinMode = ::isPinMode,
            // Шторка в режиме «Только Smart DNS» показывает каталог DNS, а не узлы:
            // Clash API там нет, статусы берутся из кэша честных проверок.
            isSmartDnsActive = { activeSmartDnsSession },
            smartDnsAddress = { activeSmartDnsAddress }
        )
    }

    /**
     * Мост с libbox: `PlatformInterface`, TUN и единый монитор физических сетей.
     * Адаптер владеет дескриптором TUN под общим [resourceLock].
     */
    private val platformAdapter: LibboxPlatformAdapter by lazy {
        LibboxPlatformAdapter(
            vpnService = this,
            resourceLock = resourceLock,
            createTunBuilder = { Builder() },
            isRunning = { isRunning },
            isAdBlockDnsEnabled = ::isAdBlockDnsEnabled,
            isExcludeSplitMode = ::isExcludeSplitMode,
            onActiveNetworkChanged = { previous, next ->
                AppLog.i(TAG, "Смена сети ($previous -> $next), сбрасываем соединения")
                // Новая сеть — новый узел может ответить иначе: счётчик сбоев с нуля.
                watchdog.reset()
                workers.start(WORKER_NET_RESET) { clashApi.closeAllConnections() }
            },
            // В режиме Smart DNS DNS VPN-интерфейса — виртуальный адрес TUN (172.19.0.2):
            // запросы перехватывает правило `protocol: dns`, а не 1.1.1.1 — у Cloudflare
            // есть DoT на 853, и Android уводил бы запросы мимо выбранного сервера.
            isSmartDnsMode = { activeSmartDnsSession || Prefs.isSmartDnsMode(this) }
        )
    }

    /**
     * Публикация ресурсов и остановка идут под одним замком: иначе STOP, попавший ровно
     * между `markRunning()` и `boxService = service`, закрывал бы пустую ссылку, а поток
     * запуска оставлял работающий libbox без владельца.
     */
    private val resourceLock = Any()

    /**
     * Последовательное закрытие libbox/TUN: новый запуск ждёт освобождения портов 9090/2080.
     * Иначе быстрый STOP → START поднимал второй `Libbox.newService()`, пока старый поток
     * ещё держал порты, и sing-box падал с «address already in use».
     */
    private val closeExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "tunnelClose")
    }

    /** Задача закрытия предыдущего туннеля: запуск дожидается её перед `Libbox.setup`. */
    @Volatile
    private var lastCloseFuture: java.util.concurrent.Future<*>? = null

    /** Перезапуск уже стоит в очереди: второй ACTION_RESTART не поднимает ещё один туннель. */
    @Volatile
    private var restartPending = false

    /** Признак «туннель поднял монитор» для отложенного перезапуска. */
    @Volatile
    private var restartPendingFromMonitor = false

    /** Один писатель файла кэша конфига за раз: фоновая докачка и старт не спорят. */
    private val cacheFileLock = Any()

    /** Избранное и чёрный список читаются-пишутся парами: иначе списки расходятся. */
    private val nodeListLock = Any()

    private var screenReceiverRegistered = false

    /**
     * Узлы, которые уже не подошли при автопереключении. Набор меняют поток
     * переключения ([WORKER_SWITCH]) и проверки Gemini ([GeminiScanner]), поэтому
     * он потокобезопасный: обычный `mutableSetOf` при одновременной записи терял
     * элементы и падал.
     */
    private val ignoredNodes: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Фоновые потоки сервиса: переключение сервера (switchThread), синхронизация
     * страны в шторке (countrySyncThread) и действия со списком узлов (пин, избранное,
     * чёрный список, докачка базы). [stopTunnel] их прерывает, поэтому после
     * выключения VPN ни одна проба не продолжается.
     */
    private val workers = BackgroundWorkers()

    /**
     * Watchdog связности текущего узла: 3 провала пробы подряд при живом интернете
     * дают автопереключение (см. [ConnectivityWatchdog]). Счётчик сбрасывается при
     * ручном выборе узла, смене физической сети и остановке туннеля.
     */
    private val watchdog = ConnectivityWatchdog()

    /**
     * Переходы «старт/стоп» атомарны: см. [TunnelLifecycle]. Без него быстрые
     * ACTION_START/ACTION_STOP из кнопки, плитки, виджета и уведомления перекрывали
     * `boxService`/`tunInterface` и оставляли работающий libbox без владельца.
     */
    private val lifecycle = TunnelLifecycle()

    @Volatile
    private var lastTrafficBytes = -1L
    @Volatile
    private var idleSinceMs = 0L

    /** Когда последний раз обновляли SystemUI из-за скорости (не чаще [UI_SPEED_REFRESH_MS]). */
    @Volatile
    private var lastSpeedUiAt = 0L

    private fun getStopMode(): String {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getString(KEY_STOP_MODE, MODE_SCREEN_OFF) ?: MODE_SCREEN_OFF
    }

    /**
     * Работа отменена: VPN остановлен или текущий поток прерван ([stopTunnel] прерывает
     * все слоты [BackgroundWorkers]). Длинные шаги проверяют это до старта, чтобы после
     * выключения VPN не было ни сетевых проб, ни тостов.
     */
    private fun isCancelled(): Boolean = WorkCancellation.isCancelled(isRunning)

    private fun getScreenOffPendingIntent(): PendingIntent {
        val intent = Intent(this, TunnelVpnService::class.java).apply {
            action = ACTION_SCREEN_OFF_TIMEOUT
        }
        return PendingIntent.getService(
            this,
            2,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleScreenOffAlarm() {
        val am = getSystemService(ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = SystemClock.elapsedRealtime() + SCREEN_OFF_TIMEOUT_MS
        val pi = getScreenOffPendingIntent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        } else {
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
        }
    }

    private fun cancelScreenOffAlarm() {
        val am = getSystemService(ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(getScreenOffPendingIntent())
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    cancelScreenOffAlarm()
                    if (getStopMode() == MODE_SCREEN_OFF) {
                        scheduleScreenOffAlarm()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    cancelScreenOffAlarm()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTunnel(
                fromMonitor = intent.getBooleanExtra(EXTRA_STARTED_BY_MONITOR, false),
                preferredNode = intent.getStringExtra(EXTRA_SERVER_NAME)
            )
            ACTION_STOP -> stopTunnel()
            ACTION_RESTART -> restartTunnel()
            ACTION_REFRESH_SUBSCRIPTION ->
                when {
                    // Без активного туннеля скачивать некуда (и нечем): следующий старт
                    // соберёт конфиг сам, а сервис не держим в памяти зря.
                    !isRunning -> stopSelf()
                    // В Smart DNS подписок нет: «Обновить базу» = перепроверить все серверы.
                    activeSmartDnsSession -> scanSmartDnsAsync(sweepAll = true)
                    else -> refreshSubscriptionInBackground()
                }
            ACTION_SWITCH_SERVER ->
                switchToNextServer(manual = intent.getBooleanExtra(EXTRA_MANUAL, false))
            ACTION_UPDATE_MODE -> applyStopMode()
            ACTION_UPDATE_NOTIFICATION_STYLE -> {
                // Перерисовка канала/текста без перезапуска: после выключенного VPN
                // сервис не держим в памяти ради несуществующего туннеля.
                if (isRunning) notifications.onStyleChanged() else stopSelf()
            }
            ACTION_VERIFY_GEMINI ->
                when {
                    !isRunning -> {
                        toast("Сначала запустите туннель")
                        stopSelf()
                    }
                    // В Smart DNS проверяются не узлы, а сами DNS-серверы: проба идёт
                    // напрямую (свой процесс исключён из TUN) и не требует прокси.
                    activeSmartDnsSession -> scanSmartDnsAsync(
                        sweepAll = intent.getBooleanExtra(EXTRA_SWEEP_ALL, false)
                    )
                    else -> geminiScanner.verifyGeminiAsync(
                        force = true,
                        sweepAll = intent.getBooleanExtra(EXTRA_SWEEP_ALL, false)
                    )
                }
            ACTION_TRUST_NODE ->
                when {
                    !isRunning -> {
                        toast("Сначала запустите туннель")
                        stopSelf()
                    }
                    // Группы `proxy` в Smart DNS конфиге нет: «доверять» нечему,
                    // доступность проверяется честной DNS+HTTPS-пробой.
                    activeSmartDnsSession -> {
                        val hint = "В режиме Smart DNS доступность проверяется напрямую"
                        toast(hint)
                        notifications.update(hint)
                    }
                    else -> geminiScanner.trustNodeAsync(intent.getStringExtra(EXTRA_SERVER_NAME))
                }
            ACTION_CANCEL_SCAN ->
                when {
                    !isRunning -> stopSelf()
                    activeSmartDnsSession -> cancelSmartDnsScan()
                    else -> geminiScanner.cancelGeminiScan()
                }
            ACTION_PIN_NODE -> pinCurrentNode()
            ACTION_TOGGLE_FAVORITE -> toggleFavoriteCurrentNode()
            ACTION_TOGGLE_BLACKLIST -> toggleBlacklistAsync(intent.getStringExtra(EXTRA_SERVER_NAME))
            ACTION_SELECT_SERVER -> {
                val name = intent.getStringExtra(EXTRA_SERVER_NAME)
                if (!name.isNullOrEmpty()) selectServer(name)
            }
            ACTION_PICK_SERVER -> {
                if (!isRunning) {
                    // Список серверов из старого уведомления после выключения VPN:
                    // сервис не должен оставаться в памяти ради несуществующего туннеля.
                    stopSelf()
                } else {
                    notifications.showServerPicker(0)
                }
            }
            ACTION_PICKER_PAGE -> {
                if (!isRunning) {
                    stopSelf()
                } else {
                    notifications.showServerPicker(intent.getIntExtra(EXTRA_PAGE, 0))
                }
            }
            ACTION_SCREEN_OFF_TIMEOUT -> {
                val pm = getSystemService(POWER_SERVICE) as? PowerManager
                val isScreenOn = pm?.isInteractive ?: false
                if (isRunning && getStopMode() == MODE_SCREEN_OFF && !isScreenOn) {
                    AppLog.i(TAG, "Экран выключен более 60 сек (AlarmManager), останавливаем VPN")
                    stopTunnel()
                } else if (!isRunning) {
                    // Будильник сработал уже после остановки VPN — не оставляем сервис висеть.
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun applyStopMode() {
        cancelScreenOffAlarm()
        // Простой трафика теперь считает монитор (startProMonitor): отдельный будильник
        // каждые 30 секунд только мешал спать радиомодулю.
        lastTrafficBytes = -1L
        idleSinceMs = 0L
    }

    private fun registerSystemWatchers() {
        if (!screenReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }

        // Физические сети отслеживает единый колбэк адаптера: он же отдаёт libbox
        // default interface и сбрасывает соединения при смене Wi-Fi ↔ 4G.
        platformAdapter.registerNetworkMonitor()
    }

    private fun unregisterSystemWatchers() {
        cancelScreenOffAlarm()
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            screenReceiverRegistered = false
        }
        platformAdapter.unregisterNetworkMonitor()
    }

    /**
     * @param preferredNode узел из ACTION_START (тап по серверу в оффлайн-списке);
     *   null — обычный запуск, стартовый узел выбирает [NodeSelection.preferredOnStart].
     */
    private fun startTunnel(fromMonitor: Boolean, preferredNode: String? = null) {
        // Повторный ACTION_START (кнопка, плитка, виджет, уведомление) не должен поднимать
        // второй boxService: переход состояния делает только TunnelLifecycle, иначе второй
        // поток затирал ссылку на первый, а поток libbox оставался жить без владельца.
        val token: Int = lifecycle.beginStart() ?: run {
            // Ручной старт уже работающего туннеля делает его «пользовательским»:
            // монитор больше не должен выключать его по таймеру.
            if (!fromMonitor) startedByMonitor = false
            AppLog.i(TAG, "Туннель уже запущен или запускается — повторный старт проигнорирован")
            return
        }
        startedByMonitor = fromMonitor
        isRunning = true
        isReady = false
        // Новый запуск: остановка больше не идёт, «зомби»-защита шторки снимается,
        // а страховочный таймер прошлой остановки отменяется.
        stopping = false
        mainHandler.removeCallbacks(stopSelfWatchdog)
        ignoredNodes.clear()
        // Режим «Только Smart DNS» решает всё остальное: подписок нет, узлов нет,
        // стартовый сервер выбирает [SmartDnsSelector].
        val smartDnsMode = Prefs.isSmartDnsMode(this)
        // Флаг сессии ставим синхронно, до запуска WORKER_START: действия ACTION_VERIFY_GEMINI,
        // ACTION_CANCEL_SCAN, ACTION_SWITCH_SERVER и ACTION_PIN_NODE, пришедшие во время
        // старта, должны сразу идти в ветку Smart DNS. Иначе они уходили бы в сканер узлов
        // и Clash API, которого в этом режиме нет. Неудачный старт сбросит флаг в [stopTunnel].
        activeSmartDnsSession = smartDnsMode
        // Плитка и виджет получают фазу STARTING сразу: до этого они показывали «Выкл»
        // всё время, пока грузилась подписка и поднимался libbox.
        TunnelState.starting(
            nodeCount = if (smartDnsMode) {
                Prefs.getSmartDnsEntries(this).size
            } else {
                Prefs.getLastNodeCount(this)
            }
        )
        requestTileAndWidget()
        // Смена фазы STARTING должна попасть в виджет сразу, без троттлинга.
        requestWidgetForce()
        registerSystemWatchers()
        if (!smartDnsMode) {
            geminiScanner.installLocalProxyAuth()
            // Стартовый узел выбираем до чтения конфига:
            //  - тап по серверу в оффлайн-списке приходит в ACTION_START с EXTRA_SERVER_NAME
            //    и важнее избранного (preferredOnStart увёл бы старт на «звёздочку»);
            //  - без extra приводим last_node и favorite_node к одному узлу: иначе шторка
            //    и список серверов показывают разные «текущие» серверы (а после
            //    «Обновить базу» избранным остаётся тег из старой подписки).
            val requestedNode = preferredNode?.trim().orEmpty()
            if (requestedNode.isNotEmpty()) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(NodeSelection.KEY_LAST_NODE, requestedNode)
                    .apply()
                AppLog.i(TAG, "Стартовый узел из списка серверов: $requestedNode")
            } else {
                syncNodePrefsOnStart()
            }
        }
        notifications.startForeground(
            if (smartDnsMode) "Запуск Smart DNS..." else "Запуск туннеля..."
        )
        startProMonitor()

        // Слот startThread: новый запуск прерывает прежний, а stopTunnel() прерывает его
        // совсем — иначе поток запуска поднимал libbox уже после выключения VPN.
        workers.start(WORKER_START) {
            try {
                // В режиме exclude пустой список — это нормально: через VPN идёт весь
                // телефон, кроме отмеченных. Fail-closed нужен только для include.
                if (!isExcludeSplitMode() && platformAdapter.resolveAllowedPackages().isEmpty()) {
                    val target = Prefs.getTargetPackages(this)
                    throw IllegalStateException(
                        if (target.isEmpty()) {
                            "Список приложений туннеля пуст. Откройте «Настройки» → " +
                                "«Выбрать приложения» и отметьте нужные"
                        } else {
                            "Ни одно приложение из списка туннеля не установлено " +
                                "(${target.joinToString(", ")}). Отметьте установленные заново"
                        }
                    )
                }
                // Кэши прошлых схем конфига (v13 — один probe-слот, v14 — 4 слота, но
                // формат sing-box v1.10) больше не нужны: файлы удаляем до чтения, иначе
                // они занимали бы место в filesDir у всех, кто обновился.
                deleteLegacyCacheFile()
                val cacheFile = File(filesDir, CACHE_FILE_NAME)
                var configJson: String
                val nodeCount: Int
                /** Выбранный Smart DNS: null — обычный режим с подпиской. */
                val smartEntry: SmartDnsCatalog.SmartDnsEntry?

                if (smartDnsMode) {
                    // Подписки, кэш конфига и сканер узлов в этом режиме не нужны:
                    // конфиг — минимальный набор sing-box «DNS + direct».
                    val entries = Prefs.getSmartDnsEntries(this)
                    val entry = SmartDnsSelector.pickOnStart(
                        entries = entries,
                        selectedAddress = Prefs.getSelectedSmartDns(this),
                        preferredAddress = preferredNode,
                        cache = Prefs.getSmartDnsCache(this),
                        now = System.currentTimeMillis()
                    )
                    if (entry == null) {
                        // Каталог пуст: включать нечего, честная причина вместо пустого VPN.
                        AppLog.w(TAG, "Smart DNS: список серверов пуст")
                        publishStartFailure(token, "Список Smart DNS пуст")
                        return@start
                    }
                    val config = try {
                        SmartDnsConfigBuilder.buildConfig(
                            entry.address,
                            clashSecret = Prefs.getClashSecret(this),
                            blockQuic = Prefs.isSmartDnsBlockQuic(this)
                        )
                    } catch (e: IllegalArgumentException) {
                        // Без причины в логе пользователь видит только «VPN не запустился»:
                        // чаще всего адрес в каталоге битый, и sing-box не сможет ни
                        // разрешить DoH/DoT-хост через bootstrap, ни поднять Smart DNS.
                        AppLog.e(
                            TAG,
                            "Smart DNS: адрес ${entry.address} не разбирается — резолв через " +
                                "bootstrap ${SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS} " +
                                "невозможен (${e.message})",
                            e
                        )
                        throw IllegalStateException("Некорректный адрес Smart DNS: ${entry.address}")
                    }
                    Prefs.setSelectedSmartDns(this, entry.address)
                    activeSmartDnsAddress = entry.address
                    activeSmartDnsSession = true
                    activeSmartDnsPingMs = SmartDnsResultCache.totalLatencyMs(
                        Prefs.getSmartDnsCache(this)[entry.address]
                    )
                    AppLog.i(
                        TAG,
                        "Smart DNS: поднимаем конфиг для ${entry.address} " +
                            "(bootstrap ${SmartDnsConfigBuilder.BOOTSTRAP_DNS_ADDRESS}, detour direct, " +
                            "TUN DNS ${SmartDnsConfigBuilder.TUN_DNS_ADDRESS})"
                    )
                    configJson = config
                    // Счётчик «узлов» для плитки и шторки: серверы каталога.
                    nodeCount = entries.size
                    smartEntry = entry
                } else {
                    // Все источники выключены (например, после ручной правки бэкапа):
                    // молча качать DEFAULT_SUB_URL нельзя — пользователь их отключил.
                    val activeProxyUri = Prefs.getActiveProxyUri(this)
                    if (activeProxyUri.isBlank()) {
                        throw IllegalStateException(ERROR_ALL_SUBSCRIPTIONS_DISABLED)
                    }
                    val forceRefresh = Prefs.consumeForceRefresh(this)
                    val lastFetch = Prefs.getLastFetchTime(this)
                    val now = System.currentTimeMillis()
                    val isStale = (now - lastFetch) > REFRESH_INTERVAL_MS

                    // Проверку и чтение кэша держим под тем же замком, что и запись
                    // ([writeCacheAtomically]): иначе фоновая докачка успевала подменить
                    // файл посреди readText(), и в libbox уходил обрезанный конфиг.
                    val cachedConfig = if (forceRefresh) {
                        null
                    } else {
                        synchronized(cacheFileLock) {
                            if (cacheFile.exists() && cacheFile.length() > 100) {
                                cacheFile.readText()
                            } else {
                                null
                            }
                        }
                    }

                    if (cachedConfig != null) {
                        configJson = applyRuntimePatches(cachedConfig)
                        nodeCount = Prefs.getLastNodeCount(this)
                        if (isStale) {
                            refreshCacheInBackground(cacheFile)
                        }
                    } else {
                        val result = SubscriptionParser.fetchAndBuildConfig(
                            activeProxyUri,
                            Prefs.FALLBACK_SUB_URLS,
                            clashSecret = Prefs.getClashSecret(this),
                            // Пароль локального прокси — отдельный, не секрет Clash API.
                            httpProxyPassword = Prefs.getLocalProxyPassword(this),
                            adBlockDns = isAdBlockDnsEnabled(),
                            // Мёртвые TCP-серверы отсеиваются до лимита узлов, живые
                            // сортируются по задержке: в конфиг попадают рабочие серверы.
                            tcpProber = TcpReachabilityFilter::probeTcp
                        )
                        writeCacheAtomically(cacheFile, result.configJson)
                        Prefs.setLastFetchTime(this, now)
                        Prefs.setLastNodeCount(this, result.nodeCount)
                        geminiScanner.pruneCountryCacheKeepTrusted(result.nodeTags)
                        configJson = applyRuntimePatches(result.configJson)
                        nodeCount = result.nodeCount
                    }
                    smartEntry = null
                }

                // Пароль `http-in` в конфиге обязан совпадать с тем, что отправит
                // GeminiScanner: старый кэш CACHE_FILE_NAME мог остаться с другим
                // паролем (переустановка/сброс) — тогда 127.0.0.1:2080 отвечал бы
                // HTTP 407 на каждую пробу, и все узлы выглядели непроверенными.
                configJson = alignLocalProxyPassword(configJson)

                // Пока грузили подписку и собирали конфиг, VPN могли выключить:
                // поднимать libbox уже не нужно.
                if (lifecycle.isStale(token)) {
                    AppLog.i(TAG, "Запуск отменён остановкой VPN")
                    return@start
                }

                // Предыдущий туннель мог ещё закрываться: Libbox.setup()/newService()
                // поднимают те же порты 9090/2080, и без ожидания новый sing-box падал бы
                // с «address already in use».
                try {
                    lastCloseFuture?.get()
                } catch (_: Exception) {
                }
                if (lifecycle.isStale(token)) {
                    AppLog.i(TAG, "Запуск отменён остановкой VPN")
                    return@start
                }

                val setupOptions = SetupOptions().apply {
                    basePath = filesDir.path
                    workingPath = filesDir.path
                    tempPath = cacheDir.path
                    // Обход golang/go#68760: запуск sing-box в отдельном потоке на Android
                    fixAndroidStack = true
                }
                Libbox.setup(setupOptions)

                val platformInterface = platformAdapter.createPlatformProxy()
                val service = Libbox.newService(configJson, platformInterface)
                // STOP мог прийти, пока libbox создавался: сервис не публикуем, а закрываем,
                // иначе он остался бы работать без единого владельца (утечка потоков лишнего
                // туннеля и второй TUN на тот же адрес).
                val published = synchronized(resourceLock) {
                    if (!lifecycle.markRunning(token)) {
                        false
                    } else {
                        boxService = service
                        true
                    }
                }
                if (!published) {
                    // Закрываем через последовательную очередь [submitCloseTask]: следующий
                    // startTunnel дождётся освобождения портов 9090/2080 через [lastCloseFuture].
                    // Прямое закрытие здесь оставляло бы его без этого ожидания.
                    submitCloseTask {
                        try {
                            service.close()
                        } catch (e: Exception) {
                            AppLog.w(TAG, "Не удалось закрыть невостребованный boxService", e)
                        }
                    }
                    platformAdapter.stopDefaultInterfaceMonitor()
                    AppLog.i(TAG, "Запуск отменён остановкой VPN")
                    return@start
                }
                service.start()

                // STOP мог прийти сразу после start(): дальше публиковать готовность
                // нельзя, иначе шторка показала бы «активен» уже выключенный туннель.
                if (lifecycle.isStale(token)) {
                    AppLog.i(TAG, "Запуск отменён остановкой VPN сразу после start()")
                    return@start
                }

                isReady = true
                // Туннель реально работает: плитка, виджет и ярлык Gemini узнают об этом
                // событием из TunnelState, а не опросом флага раз в 150 мс.
                TunnelState.nodeCount(nodeCount)
                TunnelState.ready()
                requestTileAndWidget()
                requestWidgetForce()
                if (smartEntry != null) {
                    // Smart DNS: «текущий сервер» — сам DNS-адрес, имени узла и страны
                    // выхода у него нет. Подписок и сканера узлов в этом режиме нет.
                    publishSmartDnsState(smartEntry)
                    notifications.onNodeStatusUpdated(smartDnsStatusLine(smartEntry))
                    mainHandler.post { applyStopMode() }
                    // Кэш проверок мог устареть: честная DNS+HTTPS-проба идёт сразу
                    // после старта (сокеты приложения не попадают в TUN).
                    probeActiveSmartDnsAsync()
                    return@start
                }
                // Установившийся статус: временная строка «Запуск туннеля...» сразу
                // сменяется чистым видом (страна/пинг/скорость приходят из монитора).
                notifications.onNodeStatusUpdated(
                    if (isPinMode()) "Туннель активен ($nodeCount узлов) 🔒"
                    else "Туннель активен ($nodeCount узлов)"
                )
                mainHandler.post { applyStopMode() }
                updateCountryNotificationAsync()
                // Раз в 10 минут проверяем, что страница Gemini всё ещё открывается
                // через выбранный узел: если сервер деградировал — меняем автоматически.
                geminiScanner.startHealthWatch()
            } catch (e: Exception) {
                // Остановка VPN во время запуска — штатный выход, а не ошибка туннеля:
                // тост «Ошибка туннеля» и запись в снимок только пугали бы пользователя.
                if (lifecycle.isStale(token)) {
                    AppLog.i(TAG, "Запуск прерван остановкой VPN: ${e.message}")
                    return@start
                }
                AppLog.e(TAG, "Ошибка запуска libbox", e)
                val errorMsg = "Ошибка туннеля: ${e.message}"
                // stopTunnel() всегда идёт на Main Thread: иначе он гонялся бы
                // с ACTION_STOP и закрывал бы ресурсы дважды.
                mainHandler.post {
                    if (lifecycle.isStale(token)) return@post
                    Toast.makeText(applicationContext, errorMsg, Toast.LENGTH_LONG).show()
                    stopTunnel()
                    // Причину оставляем в снимке: ярлык Gemini показывает её в карточке,
                    // иначе пользователь видел бы только «Ожидаю запуск туннеля...».
                    TunnelState.failure(errorMsg)
                    requestTileAndWidget()
                    requestWidgetForce()
                }
            }
        }
    }

    /**
     * Остановка запуска с понятной причиной: тост, снимок и плитка/виджет.
     * Используется, когда поднимать туннель не из чего (например, пустой каталог Smart DNS).
     */
    private fun publishStartFailure(token: Int, message: String) {
        mainHandler.post {
            if (lifecycle.isStale(token)) return@post
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
            stopTunnel()
            // Причину оставляем в снимке: ярлык Gemini показывает её в карточке.
            TunnelState.failure(message)
            requestTileAndWidget()
            requestWidgetForce()
        }
    }

    // --- Режим «Только Smart DNS» ---
    //
    // Подписок и группы `proxy` в этом режиме нет: «сервер» — сам DNS-адрес, а его
    // доступность проверяет честная DNS+HTTPS-проба ([SmartDnsProbe]). Сокеты пробы
    // идут мимо TUN (свой процесс исключён из VPN), поэтому прокси 127.0.0.1:2080
    // здесь не нужен даже во время работы туннеля.

    /** Запись каталога по нормализованному адресу. */
    private fun smartDnsEntryOf(address: String): SmartDnsCatalog.SmartDnsEntry? =
        Prefs.getSmartDnsEntries(this).firstOrNull { it.address == address }

    /** Имя сервера для шторки: подпись из каталога, а не URL DoH/DoT. */
    private fun smartDnsLabel(address: String): String =
        smartDnsEntryOf(address)?.name?.takeIf { it.isNotEmpty() } ?: address

    private fun smartDnsStatusLine(entry: SmartDnsCatalog.SmartDnsEntry): String =
        nodeStatusText(smartDnsLabel(entry.address))

    /**
     * Публикует активный Smart DNS в [TunnelState]: адрес вместо тега узла, имя для
     * плитки/виджета/шторки, вердикт и пинг из кэша проверок.
     */
    private fun publishSmartDnsState(entry: SmartDnsCatalog.SmartDnsEntry) {
        val cached = Prefs.getSmartDnsCache(this)[entry.address]
        val status = SmartDnsResultCache.geminiStatus(cached, System.currentTimeMillis())
        val delayMs = SmartDnsResultCache.totalLatencyMs(cached)
        if (delayMs > 0) activeSmartDnsPingMs = delayMs
        TunnelState.nodeChanged(
            node = entry.address,
            country = null,
            geminiStatus = status,
            pageVerified = status == GeminiRegions.Status.OK,
            delayMs = delayMs,
            smartDnsMode = true,
            nodeLabel = entry.name.ifEmpty { entry.address }
        )
        requestTileAndWidget()
        // Сменился «сервер» Smart DNS: виджет показывает новое имя сразу.
        requestWidgetForce()
    }

    /** Кладёт результат пробы в кэш: список серверов обновляется событием, а не опросом. */
    private fun saveSmartDnsProbeResult(result: SmartDnsProbe.ProbeResult) {
        val key = SmartDnsCatalog.parseAddress(result.address)?.normalizedAddress
            ?: result.address
        val now = System.currentTimeMillis()
        lastSmartDnsProbeAt = now
        synchronized(smartDnsCacheLock) {
            val cache = Prefs.getSmartDnsCache(this)
            cache[key] = SmartDnsResultCache.Entry(
                verdict = result.verdict,
                resolvedIp = result.resolvedIp,
                dnsLatencyMs = result.dnsLatencyMs,
                httpLatencyMs = result.httpLatencyMs,
                httpCode = result.httpCode,
                reason = result.reason,
                checkedAt = now
            )
            Prefs.saveSmartDnsCache(this, cache, now)
        }
        AppLog.i(
            TAG,
            "Smart DNS $key: ${result.verdict}, DNS ${result.dnsLatencyMs} мс, " +
                "HTTPS ${result.httpLatencyMs} мс"
        )
    }

    /**
     * Проверка активного Smart DNS сразу после старта (или из планового тика):
     * свежий кэш не тратит сеть, устаревший — перепроверяется честной пробой.
     */
    private fun probeActiveSmartDnsAsync() {
        val address = activeSmartDnsAddress
        if (address.isEmpty() || isCancelled()) return
        workers.start(WORKER_SMART_DNS_PROBE) {
            lastSmartDnsProbeAt = System.currentTimeMillis()
            try {
                val cached = Prefs.getSmartDnsCache(this)[address]
                if (SmartDnsResultCache.isFresh(cached, System.currentTimeMillis())) {
                    val entry = smartDnsEntryOf(address)
                    if (entry != null) {
                        publishSmartDnsState(entry)
                        notifications.onNodeStatusUpdated(smartDnsStatusLine(entry))
                    }
                    return@start
                }
                notifications.update("Проверяю Smart DNS...")
                val result = SmartDnsProbe.probe(address)
                if (isCancelled()) return@start
                saveSmartDnsProbeResult(result)
                val entry = smartDnsEntryOf(address)
                if (entry != null) {
                    publishSmartDnsState(entry)
                    notifications.onNodeStatusUpdated(smartDnsStatusLine(entry))
                }
                if (result.verdict == GeminiProbe.Verdict.BLOCKED && !isPinMode()) {
                    AppLog.w(TAG, "Smart DNS $address не открывает Gemini — ищем рабочий")
                    scanSmartDnsAsync(sweepAll = false)
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "Проверка Smart DNS не удалась", e)
            }
        }
    }

    private fun switchToNextServer(manual: Boolean) {
        if (!isRunning) {
            // Автопереключение или виджет после выключения VPN: сервис не держим.
            stopSelf()
            return
        }
        if (activeSmartDnsSession) {
            switchToNextSmartDns(manual)
            return
        }
        // Пользователь переключил сервер сам — туннель больше не «автоматический»,
        // и монитор приложений не должен его выключать.
        if (manual) {
            startedByMonitor = false
            // Ручная смена узла — новый узел: счётчик сбоев и cooldown watchdog с нуля.
            watchdog.reset()
        }
        if (!manual && isPinMode()) {
            AppLog.i(TAG, "Автопереключение отключено: сервер закреплён")
            return
        }
        notifications.update("Переключение сервера...")

        // Слот switchThread: повторная смена сервера прерывает прежнюю, а stopTunnel()
        // прерывает её совсем — иначе поток переключил бы узел уже после выключения VPN.
        workers.start(WORKER_SWITCH) {
            try {
                if (isCancelled()) return@start
                val proxies = clashApi.fetchProxies() ?: return@start
                val now = System.currentTimeMillis()
                val cache = geminiScanner.loadCountryCache()
                val blacklisted = getBlacklistedNodes()
                val all = GeminiScanner.buildCandidates(proxies, cache, now)
                // Узлы из чёрного списка не выбираем автоматически: пользователь их скрыл.
                val candidates = all.filter { it.name !in blacklisted }
                if (candidates.isEmpty()) {
                    if (all.isNotEmpty()) {
                        toast("Все серверы в чёрном списке — снимите 🙈 в «Выбрать сервер»")
                    }
                    return@start
                }

                val current = candidates.firstOrNull { it.current }?.name ?: ""
                if (current.isNotEmpty()) ignoredNodes.add(current)

                var ordered = GeminiRegionPicker.order(candidates).filter { it.name !in ignoredNodes }
                if (ordered.isEmpty()) {
                    ignoredNodes.clear()
                    ordered = GeminiRegionPicker.order(candidates)
                }
                val next = ordered.first()
                if (isCancelled()) return@start

                selectNodeInternal(next.name)
                if (!isCancelled()) geminiScanner.afterNodeChangeAsync(next.delay)
            } catch (e: Exception) {
                AppLog.w(TAG, "Ошибка переключения сервера", e)
            }
        }
    }

    /**
     * Переключение на следующий Smart DNS. Перезапуск минимального конфига быстрый
     * и чистый: TUN/libbox поднимаются заново с новым DNS-адресом, старые сокеты
     * приложений разрешаются через новый сервер.
     */
    private fun switchToNextSmartDns(manual: Boolean) {
        if (manual) {
            startedByMonitor = false
            watchdog.reset()
        }
        if (!manual && isPinMode()) {
            AppLog.i(TAG, "Автопереключение Smart DNS отключено: сервер закреплён")
            return
        }
        val entries = Prefs.getSmartDnsEntries(this)
        val next = SmartDnsSelector.pickNext(
            entries = entries,
            currentAddress = activeSmartDnsAddress,
            cache = Prefs.getSmartDnsCache(this),
            now = System.currentTimeMillis()
        )
        if (next == null) {
            toast(
                if (entries.size <= 1) "В списке только один Smart DNS"
                else "Другой Smart DNS не найден"
            )
            return
        }
        AppLog.i(TAG, "Smart DNS: переключаемся на ${next.address} (${next.name})")
        Prefs.setSelectedSmartDns(this, next.address)
        watchdog.reset()
        toast("Smart DNS: ${next.name}")
        restartTunnel()
    }

    /**
     * Проверка каталога Smart DNS: честная DNS+HTTPS-проба каждого сервера
     * ([SmartDnsProbe.probeAll]) в слоте scanThread.
     *
     * Прогресс виден на главной и в шторке, результат каждого сервера сразу ложится
     * в кэш, а по завершении сервис решает, менять ли активный сервер.
     *
     * @param sweepAll полный проход: в нём автопереключение трогает только явно
     *   заблокированный сервер (обычная проверка меняет любой не-OK)
     */
    private fun scanSmartDnsAsync(sweepAll: Boolean) {
        if (!isRunning) {
            stopSelf()
            return
        }
        if (smartDnsScanActive) {
            toast("Проверка уже идёт")
            return
        }
        val entries = Prefs.getSmartDnsEntries(this)
        if (entries.isEmpty()) {
            toast("Список Smart DNS пуст")
            return
        }
        smartDnsScanActive = true
        TunnelState.scanStarted(entries.size)
        val addresses = entries.map { it.address }
        workers.start(WORKER_SCAN) {
            val okCount = java.util.concurrent.atomic.AtomicInteger(0)
            try {
                notifications.update("Проверяю Smart DNS...")
                SmartDnsProbe.probeAll(
                    addresses = addresses,
                    isCancelled = ::isCancelled,
                    onProgress = { result, completed, total ->
                        saveSmartDnsProbeResult(result)
                        if (result.verdict == GeminiProbe.Verdict.OK) okCount.incrementAndGet()
                        TunnelState.scanProgress(completed, total, okCount.get())
                    }
                )
                if (isCancelled()) return@start
                finishSmartDnsScan(sweepAll, entries)
            } catch (e: Exception) {
                AppLog.w(TAG, "Скан Smart DNS не удался", e)
            } finally {
                smartDnsScanActive = false
                TunnelState.scanFinished()
            }
        }
    }

    /**
     * Итог скана Smart DNS: статус текущего сервера, автопереключение на лучший `OK`
     * и понятная ошибка, если Gemini не открылся ни через один сервер.
     */
    private fun finishSmartDnsScan(
        sweepAll: Boolean,
        entries: List<SmartDnsCatalog.SmartDnsEntry>
    ) {
        val current = activeSmartDnsAddress
        val now = System.currentTimeMillis()
        val cache = Prefs.getSmartDnsCache(this)
        val currentStatus = SmartDnsResultCache.geminiStatus(cache[current], now)
        val currentEntry = smartDnsEntryOf(current)
        if (currentEntry != null) {
            publishSmartDnsState(currentEntry)
            notifications.onNodeStatusUpdated(smartDnsStatusLine(currentEntry))
        }

        val okEntries = entries.filter {
            SmartDnsResultCache.geminiStatus(cache[it.address], now) == GeminiRegions.Status.OK
        }
        if (okEntries.isEmpty()) {
            val message =
                "Ни один Smart DNS не открыл Gemini — попробуйте другой DNS или режим VPN"
            AppLog.w(TAG, message)
            TunnelState.failure(message)
            notifications.onNodeStatusUpdated("Smart DNS: Gemini недоступен")
            toast(message)
            return
        }

        // Текущий не подошёл: в полном проходе меняем только явно закрытый регион,
        // в обычной проверке — любой сервер без свежего OK.
        val shouldSwitch = currentStatus != GeminiRegions.Status.OK &&
            (!sweepAll || currentStatus == GeminiRegions.Status.UNSUPPORTED)
        if (!shouldSwitch || isPinMode()) return
        val best = okEntries.minByOrNull { entry ->
            val ms = SmartDnsResultCache.totalLatencyMs(cache[entry.address])
            if (ms > 0) ms else Int.MAX_VALUE
        } ?: return
        if (best.address == current) return
        AppLog.i(TAG, "Smart DNS: переключаемся на ${best.address} (${best.name})")
        Prefs.setSelectedSmartDns(this, best.address)
        watchdog.reset()
        toast("Smart DNS: ${best.name}")
        mainHandler.post {
            if (isRunning) restartTunnel()
        }
    }

    /** «Стоп скан» в режиме Smart DNS: прерывает только слот scanThread. */
    private fun cancelSmartDnsScan() {
        if (!smartDnsScanActive) {
            toast("Проверка Smart DNS не запущена")
            return
        }
        smartDnsScanActive = false
        workers.cancel(WORKER_SCAN)
        TunnelState.scanFinished()
        if (isRunning) notifications.update(nodeStatusText("Проверка Smart DNS остановлена"))
        toast("Проверка Smart DNS остановлена")
    }

    /**
     * Плановая проверка активного Smart DNS из монитора (раз в
     * [SMART_DNS_HEALTH_INTERVAL_MS]). Группы `proxy` в этом режиме нет, поэтому
     * `measureDelay("proxy")` не годится: watchdog получает результат честной пробы.
     */
    private fun smartDnsHealthTick() {
        val address = activeSmartDnsAddress
        if (address.isEmpty() || isCancelled()) return
        lastSmartDnsProbeAt = System.currentTimeMillis()
        var result = try {
            SmartDnsProbe.probe(address)
        } catch (e: Exception) {
            AppLog.w(TAG, "Плановая проверка Smart DNS не удалась", e)
            return
        }
        if (isCancelled()) return
        // Первая проба и повтор через [SMART_DNS_RETRY_DELAY_MS] обе вернули `UNKNOWN`.
        var repeatedFailure = false
        // `UNKNOWN` при живом интернете — чаще всего таймаут, капча или медленный DNS,
        // а не мёртвый сервер. Повторяем пробу через [SMART_DNS_RETRY_DELAY_MS] и только
        // повторный `UNKNOWN` отдаём watchdog как провал: иначе переключение откладывалось
        // бы на три тика по 5 минут.
        if (result.verdict == GeminiProbe.Verdict.UNKNOWN &&
            platformAdapter.hasPhysicalInternet()
        ) {
            if (!waitBeforeSmartDnsRetry()) return
            result = try {
                SmartDnsProbe.probe(address)
            } catch (e: Exception) {
                AppLog.w(TAG, "Повторная проверка Smart DNS не удалась", e)
                return
            }
            if (isCancelled()) return
            repeatedFailure = result.verdict == GeminiProbe.Verdict.UNKNOWN
            AppLog.i(TAG, "Smart DNS $address: повторная проба после UNKNOWN — ${result.verdict}")
        }
        saveSmartDnsProbeResult(result)
        val entry = smartDnsEntryOf(address)
        if (entry != null) {
            publishSmartDnsState(entry)
            notifications.onNodeStatusUpdated(smartDnsStatusLine(entry))
        }
        val hasPhysicalInternet = platformAdapter.hasPhysicalInternet()
        val decision = watchdog.onProbeResult(
            success = result.verdict != GeminiProbe.Verdict.UNKNOWN,
            hasPhysicalInternet = hasPhysicalInternet,
            pinMode = isPinMode(),
            scanActive = smartDnsScanActive,
            nowMs = System.currentTimeMillis()
        )
        val blocked = result.verdict == GeminiProbe.Verdict.BLOCKED
        // Два `UNKNOWN` подряд при живом интернете — уже подтверждённый отказ: иначе
        // [ConnectivityWatchdog.FAILURE_THRESHOLD] копился бы по одному сбою за тик,
        // и мёртвый сервер переключался бы через 10–15 минут.
        val confirmedFailure = repeatedFailure &&
            hasPhysicalInternet &&
            !isPinMode() &&
            !smartDnsScanActive
        val shouldSwitch = blocked ||
            confirmedFailure ||
            decision == ConnectivityWatchdog.Decision.SWITCH_NODE
        if (shouldSwitch) {
            if (isPinMode()) {
                // Закреплённый сервер не трогаем: switchToNextSmartDns проверяет это сам,
                // но писать «переключаем сервер» при закреплении — прямая ложь в логе.
                AppLog.i(TAG, "Smart DNS $address: автопереключение отключено — сервер закреплён")
            } else {
                AppLog.w(TAG, "Smart DNS $address не открывает Gemini — переключаем сервер")
                mainHandler.post { switchToNextServer(manual = false) }
            }
        }
    }

    /**
     * Пауза перед повторной пробой Smart DNS.
     *
     * @return false — туннель выключили или поток прервали, повторять пробу незачем.
     */
    private fun waitBeforeSmartDnsRetry(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + SMART_DNS_RETRY_DELAY_MS
        while (true) {
            if (isCancelled()) return false
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return true
            try {
                Thread.sleep(minOf(left, SMART_DNS_RETRY_STEP_MS))
            } catch (_: InterruptedException) {
                // Остановка VPN: прерывание нужно сохранить, иначе следующий sleep
                // пройдёт мгновенно и проба всё-таки уйдёт в сеть.
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    private fun selectServer(nodeName: String) {
        if (!isRunning) {
            Toast.makeText(applicationContext, "Сначала запустите туннель", Toast.LENGTH_SHORT).show()
            // Тап по пункту списка из старого уведомления: сервис держать незачем.
            stopSelf()
            return
        }
        if (activeSmartDnsSession || Prefs.isSmartDnsMode(this)) {
            // В Smart DNS «сервер» — адрес DNS: тап по строке списка сохраняет выбор
            // и перезапускает минимальный конфиг (быстро и без остатков старого TUN).
            val parsed = SmartDnsCatalog.parseAddress(nodeName)
            if (parsed == null) {
                toast("Некорректный адрес Smart DNS")
                return
            }
            // Ручной выбор сервера из списка: туннель становится «пользовательским».
            startedByMonitor = false
            watchdog.reset()
            Prefs.setSelectedSmartDns(this, parsed.normalizedAddress)
            notifications.cancelServerPicker()
            AppLog.i(TAG, "Smart DNS выбран вручную: ${parsed.normalizedAddress}")
            restartTunnel()
            return
        }
        // Ручной выбор сервера из списка: туннель становится «пользовательским».
        startedByMonitor = false
        // Новый узел не должен «наследовать» сбои прежнего: watchdog начинает с нуля.
        watchdog.reset()
        notifications.update("Переключение на $nodeName...")

        // Слот switchThread: повторный выбор отменяет прежний, а stopTunnel()
        // прерывает работу совсем — узел не переключится после выключения VPN.
        workers.start(WORKER_SWITCH) {
            try {
                if (isCancelled()) return@start
                val proxies = clashApi.fetchProxies() ?: run {
                    AppLog.w(TAG, "selectServer: Clash API недоступен")
                    return@start
                }
                val nodeObj = proxies.optJSONObject(nodeName) ?: run {
                    AppLog.w(TAG, "selectServer: узел $nodeName не найден")
                    return@start
                }

                selectNodeInternal(nodeName)
                ignoredNodes.remove(nodeName)

                val delay = ClashApiClient.lastDelay(nodeObj)
                if (!isCancelled()) geminiScanner.afterNodeChangeAsync(delay)
                // Список в шторке больше не нужен: сервер выбран.
                notifications.cancelServerPicker()
            } catch (e: Exception) {
                AppLog.w(TAG, "Ошибка выбора сервера $nodeName", e)
            }
        }
    }

    private fun updateCountryNotificationAsync() {
        // Слот countrySyncThread: stopTunnel() прерывает ожидание, и старый поток
        // больше не пишет в шторку страну уже несуществующего узла.
        workers.start(WORKER_COUNTRY_SYNC) {
            try {
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                val savedNode = prefs.getString(NodeSelection.KEY_LAST_NODE, null)
                // Скрытый узел не должен «закрепляться» при старте: выбираем рабочий.
                val blacklisted = getBlacklistedNodes()

                for (attempt in 1..6) {
                    // Первую попытку делаем сразу: иначе urltest успевает увести на другой узел.
                    Thread.sleep(if (attempt == 1) 500L else 2000L)
                    if (isCancelled()) return@start

                    val proxies = clashApi.fetchProxies() ?: continue

                    val saved = savedNode?.takeIf {
                        it.isNotEmpty() && proxies.has(it) && it !in blacklisted
                    }
                    val nodeTag = saved ?: ClashApiClient.currentProxyNode(proxies)
                    if (nodeTag.isEmpty()) continue

                    // Закрепляем узел: иначе selector остаётся на "auto" (urltest)
                    // и sing-box сам перескакивает на другой сервер. Скрытый узел
                    // закреплять нельзя — пользователь его исключил.
                    if ((saved != null || isPinMode()) && nodeTag !in blacklisted) {
                        clashApi.selectProxy("proxy", nodeTag)
                        clashApi.closeAllConnections()
                        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                            .edit()
                            .putString(NodeSelection.KEY_LAST_NODE, nodeTag)
                            .apply()
                        AppLog.i(TAG, "Сервер закреплён: $nodeTag")
                    }

                    val delay = ClashApiClient.lastDelay(proxies.optJSONObject(nodeTag))
                    if (!isCancelled()) {
                        // Проверяем именно текущий узел: если Gemini отсюда не открывается,
                        // afterNodeChangeAsync сам запустит поиск другого сервера.
                        geminiScanner.afterNodeChangeAsync(delay)
                    }
                    return@start
                }
            } catch (e: InterruptedException) {
                // Поток прервали при остановке VPN — это штатный выход, не ошибка.
                AppLog.i(TAG, "Синхронизация страны прервана остановкой VPN")
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось обновить страну в шторке", e)
            }
        }
    }

    private fun isPinMode(): Boolean =
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_PIN_NODE, false)

    /**
     * Строка статуса узла для шторки. Служебного префикса «Активен» больше нет: он
     * только раздувал строку, а стиль уведомления сам добавляет страну, пинг и 🔒.
     */
    private fun nodeStatusText(label: String): String =
        if (isPinMode()) "$label 🔒" else label

    /** Замыкает текущий узел в selector — для кнопки «закрепить» в приложении. */
    private fun pinCurrentNode() {
        if (!isRunning) {
            // Галочка «закрепить» могла прийти из старого уведомления/виджета.
            stopSelf()
            return
        }
        workers.start(WORKER_PIN) {
            try {
                if (isCancelled()) return@start
                // В Smart DNS группы `proxy` нет: Clash API вернул бы пустой список и
                // закрепление молча ничего не делало. Закреплять здесь нечего — адрес
                // и так выбран вручную, а «🔒» лишь выключает автопереключение.
                if (activeSmartDnsSession) {
                    val address = activeSmartDnsAddress
                    val entry = smartDnsEntryOf(address)
                    if (entry != null) {
                        AppLog.i(TAG, "Smart DNS: сервер закреплён вручную (${entry.name})")
                    } else {
                        // Старт ещё не выбрал адрес: закреплять нечего, но шторку с «🔒»
                        // всё равно перерисовываем — иначе тумблер выглядел бы не применённым.
                        AppLog.i(TAG, "Smart DNS: активный сервер ещё не выбран, закреплять нечего")
                    }
                    notifications.onStyleChanged()
                    if (entry != null) {
                        notifications.onNodeStatusUpdated(smartDnsStatusLine(entry))
                    }
                    return@start
                }
                val proxies = clashApi.fetchProxies() ?: return@start
                val current = ClashApiClient.currentProxyNode(proxies)
                if (current.isEmpty()) return@start

                selectNodeInternal(current)
                if (isRunning) {
                    geminiScanner.afterNodeChangeAsync(
                        ClashApiClient.lastDelay(proxies.optJSONObject(current))
                    )
                }
                AppLog.i(TAG, "Сервер закреплён вручную: $current")
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось закрепить текущий сервер", e)
            }
        }
    }

    private fun toast(text: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Перерисовать плитку и виджет. Раньше вызовы были разбросаны по сервису, и после
     * смены узла/страны UI оставался с прошлым флагом до следующего открытия шторки.
     */
    private fun requestTileAndWidget() {
        TunnelTileService.requestUpdate(this)
        // Виджет: тик скорости идёт раз в 3 секунды, а RemoteViews для лаунчера — дорогая
        // операция, поэтому перерисовка троттлится внутри провайдера (force = false).
        // Сбой RemoteViews не должен влиять на работу сервиса.
        runCatching { TunnelWidgetProvider.requestUpdate(applicationContext) }
    }

    /**
     * Смена фазы, узла или матовости: виджет перерисовывается немедленно (`force = true`),
     * без троттлинга — иначе лаунчер до трёх секунд показывал бы прошлый статус.
     */
    private fun requestWidgetForce() {
        runCatching { TunnelWidgetProvider.requestUpdate(applicationContext, force = true) }
    }

    /**
     * Обновление из-за скорости: тик монитора идёт раз в 3 секунды, а RemoteViews и плитка
     * в SystemUI — дорогие; чаще раза в [UI_SPEED_REFRESH_MS] их не трогаем.
     */
    private fun requestSpeedUi() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSpeedUiAt < UI_SPEED_REFRESH_MS) return
        lastSpeedUiAt = now
        requestTileAndWidget()
    }

    /**
     * Переключает selector и сбрасывает старые соединения.
     *
     * @return `false` — туннель уже выключают или Clash API узел не принял: вызывающий
     *   код не должен считать узел выбранным (и писать его в `last_node`)
     */
    private fun selectNodeInternal(node: String): Boolean {
        // VPN уже выключили — переключать нечего, Clash API вот-вот станет недоступен.
        if (isCancelled()) return false
        val ok = clashApi.selectProxy("proxy", node)
        if (!ok) {
            // Clash API узел не принял: записывать его в last_node нельзя — шторка,
            // плитка и следующий запуск показывали бы узел, через который трафик не шёл.
            // Тёплая пауза тоже не нужна: selector остался на прежнем сервере.
            AppLog.w(TAG, "Не удалось переключить узел на $node: Clash API отказал")
            return false
        }
        clashApi.closeAllConnections()
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(NodeSelection.KEY_LAST_NODE, node)
            .apply()
        // Смена узла видна в UI сразу: флаг берём из тега (реальную страну уточнит проба).
        TunnelState.nodeChanged(
            node = node,
            country = GeminiRegions.codeOfTag(node).ifEmpty { null }
        )
        requestTileAndWidget()
        // Новый узел в виджете: без force лаунчер до трёх секунд показывал бы прошлый.
        requestWidgetForce()
        // Даём sing-box пересоздать соединения, иначе проба уйдёт через прежний узел.
        try {
            Thread.sleep(WARMUP_DELAY_MS)
        } catch (_: InterruptedException) {
            // Остановка VPN: прерывание нужно сохранить, иначе цикл скана пойдёт дальше.
            Thread.currentThread().interrupt()
        }
        return true
    }

    private fun formatNodeLabel(nodeTag: String, delay: Int): String {
        val code = GeminiRegions.codeOfTag(nodeTag)
        val country = if (code.isEmpty()) "🌍 $nodeTag" else GeminiRegions.label(code)
        val pingStr = if (delay > 0) " (${delay} ms)" else ""
        return "$country$pingStr"
    }

    /**
     * Удаляет кэши предыдущих версий схемы конфига ([LEGACY_CACHE_FILE_NAMES]).
     *
     * Вызывается при старте туннеля и при записи нового кэша: имя [CACHE_FILE_NAME]
     * уже другое, поэтому файлы прошлых версий только занимали бы место в `filesDir`.
     */
    private fun deleteLegacyCacheFile() {
        for (name in LEGACY_CACHE_FILE_NAMES) {
            val legacyFile = File(filesDir, name)
            if (!legacyFile.exists()) continue
            if (legacyFile.delete()) {
                AppLog.i(TAG, "Удалён устаревший кэш конфига $name")
            } else {
                AppLog.w(TAG, "Не удалось удалить устаревший кэш конфига $name")
            }
        }
    }

    /** Пишет кэш конфига под замком: иначе фоновая докачка и старт бьют один файл. */
    private fun writeCacheAtomically(cacheFile: File, content: String) {
        synchronized(cacheFileLock) {
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmpFile.writeText(content)
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.writeText(content)
                tmpFile.delete()
            }
        }
        // Новый конфиг уже записан: кэш прошлой схемы больше не нужен.
        deleteLegacyCacheFile()
    }

    private fun refreshCacheInBackground(cacheFile: File) {
        // Запоминаем подписки на момент старта докачки: если пользователь изменил их,
        // старая загрузка не должна перетереть только что сохранённый список.
        val urlsSnapshot = Prefs.getActiveSubscriptionUrls(this)
        // Все подписки выключены — качать нечего: старый кэш продолжает работать,
        // а DEFAULT_SUB_URL вместо выключенных ссылок подставлять нельзя.
        if (urlsSnapshot.isEmpty()) {
            AppLog.i(TAG, "Фоновое обновление базы пропущено: все подписки выключены")
            return
        }
        workers.start(WORKER_CACHE_REFRESH) {
            try {
                val result = SubscriptionParser.fetchAndBuildConfig(
                    urlsSnapshot.joinToString("\n"),
                    Prefs.FALLBACK_SUB_URLS,
                    clashSecret = Prefs.getClashSecret(this),
                    // Пароль локального прокси — отдельный, не секрет Clash API.
                    httpProxyPassword = Prefs.getLocalProxyPassword(this),
                    adBlockDns = isAdBlockDnsEnabled(),
                    // Докачка базы тоже проходит TCP-отсев: мёртвые серверы не
                    // попадают в конфиг даже при фоновом обновлении.
                    tcpProber = TcpReachabilityFilter::probeTcp
                )
                // VPN выключили или подписки поменяли, пока шла докачка — файл не трогаем.
                if (isCancelled() || Prefs.getActiveSubscriptionUrls(this) != urlsSnapshot) {
                    AppLog.i(TAG, "Фоновое обновление базы отменено: подписки или VPN изменились")
                    return@start
                }
                writeCacheAtomically(cacheFile, result.configJson)
                Prefs.setLastFetchTime(this, System.currentTimeMillis())
                Prefs.setLastNodeCount(this, result.nodeCount)
                // Стабильные теги: проверки оставшихся в подписке узлов не теряем.
                geminiScanner.pruneCountryCacheKeepTrusted(result.nodeTags)
                AppLog.i(TAG, "Фоновое обновление базы успешно: ${result.nodeCount} узлов")
            } catch (e: Exception) {
                AppLog.w(TAG, "Фоновое обновление базы не удалось", e)
            }
        }
    }

    /**
     * «Обновить базу» при работающем VPN: скачиваем подписки, пока старый libbox
     * ещё работает (и локальный прокси `127.0.0.1:2080` доступен), и только после
     * успеха атомарно меняем кэш и перезапускаем туннель.
     *
     * Если загрузка не удалась, старый кэш и активный туннель НЕ трогаются:
     * пользователь остаётся со рабочей базой и видит понятную причину.
     */
    private fun refreshSubscriptionInBackground() {
        val cacheFile = File(filesDir, CACHE_FILE_NAME)
        // Снимок подписок: если пользователь поменяет их, пока идёт загрузка,
        // свежий (уже сохранённый) список не должен быть перетёрт старым.
        val urlsSnapshot = Prefs.getActiveSubscriptionUrls(this)
        // Все источники выключены — пустой цикл загрузки не запускаем и молча
        // не подставляем DEFAULT_SUB_URL: пользователь их отключил осознанно.
        if (urlsSnapshot.isEmpty()) {
            toast(TunnelVpnService.ERROR_ALL_SUBSCRIPTIONS_DISABLED)
            TunnelState.failure(ERROR_ALL_SUBSCRIPTIONS_DISABLED)
            notifications.onNodeStatusUpdated(
                if (isPinMode()) "Туннель активен 🔒" else "Туннель активен"
            )
            return
        }
        notifications.update("Обновляю подписки...")
        workers.start(WORKER_CACHE_REFRESH) {
            try {
                val result = SubscriptionParser.fetchAndBuildConfig(
                    urlsSnapshot.joinToString("\n"),
                    Prefs.FALLBACK_SUB_URLS,
                    clashSecret = Prefs.getClashSecret(this),
                    httpProxyPassword = Prefs.getLocalProxyPassword(this),
                    adBlockDns = isAdBlockDnsEnabled(),
                    // Провайдер может резать прямой запрос даже при живом VPN:
                    // локальный прокси туннеля — резервный путь загрузки.
                    useLocalProxyFallback = true,
                    // «Обновить базу» тоже отсеивает мёртвые TCP-серверы до лимита.
                    tcpProber = TcpReachabilityFilter::probeTcp
                )
                if (isCancelled()) return@start
                if (Prefs.getActiveSubscriptionUrls(this) != urlsSnapshot) {
                    AppLog.i(TAG, "Обновление подписок отменено: список источников изменился")
                    toast("Подписки изменились — обновление отменено")
                    return@start
                }
                writeCacheAtomically(cacheFile, result.configJson)
                Prefs.setLastFetchTime(this, System.currentTimeMillis())
                Prefs.setLastNodeCount(this, result.nodeCount)
                // Кэш уже собран из актуального списка источников: флаг «перекачать»
                // больше не нужен, иначе перезапуск снова пошёл бы в сеть.
                Prefs.consumeForceRefresh(this)
                // Стабильные теги: проверки оставшихся в подписке узлов не теряем.
                geminiScanner.pruneCountryCacheKeepTrusted(result.nodeTags)
                // Номера узлов поменялись вместе с базой: last_node больше не актуален.
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                val editor = prefs.edit()
                for (key in NodeSelection.keysToResetOnRefresh()) {
                    editor.remove(key)
                }
                editor.apply()
                AppLog.i(TAG, "Подписки обновлены: ${result.nodeCount} узлов — перезапуск туннеля")
                mainHandler.post {
                    if (!isRunning) return@post
                    // Фазу STARTING и количество узлов выставит сам перезапуск:
                    // снимок не должен «мигать» промежуточным состоянием.
                    requestTileAndWidget()
                    notifications.onNodeStatusUpdated("Подписки обновлены (${result.nodeCount} узлов)")
                    restartTunnel()
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "Обновление подписок не удалось", e)
                if (isCancelled()) return@start
                val reason = e.message?.takeIf { it.isNotBlank() } ?: "нет соединения"
                val message = "Не удалось обновить подписки: $reason"
                toast("$message — оставлена прежняя база")
                // Причина остаётся в снимке: ярлык Gemini и логи покажут её без тоста.
                TunnelState.failure(message)
                notifications.onNodeStatusUpdated(
                    if (isPinMode()) "Туннель активен 🔒" else "Туннель активен"
                )
            }
        }
    }

    /**
     * `last_node` и набор избранных должны указывать на один узел.
     *
     * Приложение меняет набор избранного звёздочкой, сервис — `last_node` при каждом
     * переключении. Если ключи разъедутся, шторка покажет один сервер, а список
     * в приложении — другой. Согласуем при старте: первое избранное важнее последнего.
     * Здесь же переносим старый одиночный `favorite_node` в набор.
     */
    private fun syncNodePrefsOnStart() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val lastNode = prefs.getString(NodeSelection.KEY_LAST_NODE, null)
        val favorites = favoriteNodes(prefs)
        val preferred = NodeSelection.preferredOnStart(lastNode, favorites)
        if (preferred.isEmpty() || preferred == lastNode) return
        prefs.edit().putString(NodeSelection.KEY_LAST_NODE, preferred).apply()
        AppLog.i(
            TAG,
            "Узел на старте: $preferred (last_node=${lastNode ?: "—"}, " +
                "избранных=${favorites.size})"
        )
    }

    /**
     * Избранные узлы из prefs с обратной миграцией старого одиночного ключа.
     * Миграция пишется сразу: иначе каждое чтение заново собирало бы набор.
     */
    private fun favoriteNodes(prefs: android.content.SharedPreferences): Set<String> {
        val saved = prefs.getString(KEY_FAVORITE_NODES, null)
        val legacy = prefs.getString(KEY_FAVORITE_NODE, null)
        val favorites = NodeSelection.merge(saved, legacy)
        if (!legacy.isNullOrBlank() || saved != NodeSelection.serializeSet(favorites)) {
            prefs.edit()
                .putString(KEY_FAVORITE_NODES, NodeSelection.serializeSet(favorites))
                .remove(KEY_FAVORITE_NODE)
                .apply()
        }
        return favorites
    }

    /** Постоянный чёрный список узлов: они не участвуют в автопереключении. */
    private fun getBlacklistedNodes(): Set<String> = NodeSelection.parseSet(
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_BLACKLISTED_NODES, null)
    )

    /**
     * Узел ([EXTRA_SERVER_NAME], иначе текущий) переключается в чёрном списке.
     *
     * Скрытый узел исключается из автопереключения и скана Gemini, уходит в низ списка
     * с меткой «🙈 скрыт» и снимается из избранного. Если скрыли текущий узел — сразу
     * переключаемся на другой, чтобы туннель не остался на «запрещённом» сервере.
     */
    private fun toggleBlacklistAsync(nodeName: String?) {
        workers.start(WORKER_BLACKLIST) {
            try {
                val node = nodeName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: clashApi.currentSelectedNode()
                if (node == null || node.isEmpty()) {
                    toast("Не удалось определить узел для чёрного списка")
                    return@start
                }
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                // Чтение и запись обоих списков — под одним замком: иначе звезда
                // и «скрыть», нажатые одновременно, затирали друг друга.
                val hidden = synchronized(nodeListLock) {
                    val blacklisted = NodeSelection.toggle(getBlacklistedNodes(), node)
                    val nowHidden = node in blacklisted
                    val editor = prefs.edit()
                        .putString(KEY_BLACKLISTED_NODES, NodeSelection.serializeSet(blacklisted))
                    if (nowHidden) {
                        // Скрытый узел исключается из избранного: два списка не спорят.
                        val favorites = favoriteNodes(prefs) - node
                        editor.putString(KEY_FAVORITE_NODES, NodeSelection.serializeSet(favorites))
                            .remove(KEY_FAVORITE_NODE)
                    }
                    editor.apply()
                    nowHidden
                }
                AppLog.i(
                    TAG,
                    if (hidden) "Узел скрыт (чёрный список): $node"
                    else "Узел снова доступен: $node"
                )
                toast(if (hidden) "🙈 Скрыт: $node" else "Узел снова доступен: $node")
                notifications.refreshPickerIfVisible()
                if (hidden && isRunning && clashApi.currentSelectedNode() == node) {
                    // Ручное действие пользователя — переключаемся даже в режиме закрепления.
                    switchToNextServer(manual = true)
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось изменить чёрный список", e)
            }
        }
    }

    /**
     * «Применить»: мягкий перезапуск под новые настройки.
     *
     * Не выключает VPN насовсем (иначе система показала бы «VPN отключён»,
     * а ярлык Gemini — пустой экран): аккуратно останавливает текущий туннель,
     * закрывает TUN/libbox и сразу поднимает их заново. Переходы идут через
     * [TunnelLifecycle], поэтому повторное нажатие «Применить» не оставит
     * второй libbox без владельца.
     */
    private fun restartTunnel() {
        val fromMonitor = startedByMonitor
        if (restartPending) {
            // Перезапуск уже ждёт освобождения ресурсов — не запускаем второй параллельно.
            restartPendingFromMonitor = restartPendingFromMonitor && fromMonitor
            AppLog.i(TAG, "ACTION_RESTART уже в очереди — повтор проигнорирован")
            return
        }
        if (!isRunning && boxService == null && !platformAdapter.hasTun()) {
            // Туннель уже выключен — «перезапуск» превращается в обычный запуск.
            AppLog.i(TAG, "ACTION_RESTART без активного туннеля — просто запускаем")
            startTunnel(fromMonitor)
            return
        }
        AppLog.i(TAG, "ACTION_RESTART: пересобираем туннель под новые настройки")
        stopTunnel(restart = true, restartFromMonitor = fromMonitor)
    }

    /**
     * @param restart не гасить сервис, а сразу запустить туннель заново
     *   ([ACTION_RESTART]). Уведомление при этом не убираем: система не должна
     *   увидеть разрыв foreground-сервиса между остановкой и новым стартом.
     * @param restartFromMonitor сохранить признак «туннель поднял монитор»,
     *   чтобы автоотключение после выхода из приложения работало как раньше.
     */
    private fun stopTunnel(restart: Boolean = false, restartFromMonitor: Boolean = false) {
        // Токен остановки: если за время закрытия ресурсов пользователь успел нажать
        // «Старт», stopSelf() нового сервиса не касается (иначе VPN гас сразу после старта).
        val stopToken = lifecycle.beginStop()
        // Очередь перезапуска: новый ACTION_RESTART во время закрытия ресурсов
        // не поднимает второй libbox, а лишь запоминает признак «поднял монитор».
        restartPending = restart
        restartPendingFromMonitor = restartFromMonitor
        // Скан Gemini больше не актуален: старый поток не должен «дожать» проверку
        // уже выключенного туннеля и погасить прогресс будущего скана. Заодно
        // останавливаем health-watch активного узла.
        geminiScanner.onTunnelStopped()
        // Остановка туннеля: счётчик сбоев и cooldown не должны переезжать на
        // следующий запуск (там будет другой узел и, возможно, другая сеть).
        watchdog.reset()
        // Режим «Только Smart DNS»: сессия и адрес не переезжают на следующий запуск,
        // а идущий скан не должен «дожать» проверку уже выключенного туннеля.
        activeSmartDnsSession = false
        activeSmartDnsAddress = ""
        activeSmartDnsPingMs = -1
        smartDnsScanActive = false
        lastSmartDnsProbeAt = 0L
        // Флаги сервиса сбрасываем ДО публикации снимка. `TunnelState.effectivePhase()`
        // доверяет `serviceRunning`/`serviceReady` больше самого снимка: при старом
        // порядке `stopped()` уходил в UI, пока флаги ещё были true, и карточка главной
        // замирала на «Активен» — последующий сброс флагов StateFlow уже не будил.
        val wasActive = isRunning || boxService != null || platformAdapter.hasTun()
        // `stopping` закрывает второе окно «воскрешения»: тик монитора или смена узла,
        // поставленные в очередь до сброса флагов, уже не публикуют уведомление
        // (см. TunnelNotificationController.silenced()).
        stopping = true
        isRunning = false
        isReady = false
        // Снимок сбрасываем сразу: плитка, виджет и ярлык Gemini не должны показывать
        // страну и пинг уже выключенного туннеля.
        TunnelState.stopped()
        // Уведомление и иконка «VPN» — первое действие после сброса флагов, до любых
        // binder-вызовов и сетевых таймаутов. Раньше `stopForeground` стоял ниже
        // снятия вотчеров, отмены будильника и остановки монитора, а второй ID шторки
        // (список серверов) не гасился вообще.
        if (!restart) hideTunnelNotifications()
        // Дескриптор TUN держит системную иконку «VpnService»: забираем его под общим
        // замком сразу, не дожидаясь снятия вотчеров и остановки монитора, и отдаём
        // на закрытие в отдельный поток.
        val serviceToClose: BoxService?
        val tunToClose: ParcelFileDescriptor?
        synchronized(resourceLock) {
            serviceToClose = boxService
            boxService = null
            tunToClose = platformAdapter.detachTunLocked()
        }
        // Прерываем фоновые потоки до всех проверок: переключение сервера (switchThread),
        // синхронизацию страны (countrySyncThread) и действия со списком узлов. Иначе
        // после выключения VPN они продолжали сетевые пробы и показывали тосты.
        // Ни один поток не дожидаемся: `cancelAll()` только прерывает, поэтому
        // HTTP-таймауты Clash API и проб не тормозят остановку.
        workers.cancelAll()
        if (!wasActive) {
            startedByMonitor = false
            requestTileAndWidget()
            requestWidgetForce()
            if (restart) {
                mainHandler.post {
                    restartPending = false
                    startTunnel(restartPendingFromMonitor)
                }
            } else {
                stopSelf()
            }
            return
        }
        startedByMonitor = false
        unregisterSystemWatchers()
        platformAdapter.stopDefaultInterfaceMonitor()
        stopProMonitor()
        requestTileAndWidget()
        // Остановка: виджет обязан погасить «Активен» и метрики немедленно.
        requestWidgetForce()

        // Закрытие идёт в отдельном последовательном потоке: следующий запуск
        // дождётся его через lastCloseFuture и не займёт порты 9090/2080 дважды.
        submitCloseTask {
            closeTunnelResources(serviceToClose, tunToClose, stopToken, restart)
        }
        if (!restart) {
            // Страховка: даже если libbox залип в закрытии, сервис обязан умереть —
            // вместе с ним Android снимает VPN-интерфейс и остатки шторки.
            mainHandler.postDelayed(stopSelfWatchdog, STOP_SELF_WATCHDOG_MS)
        }
    }

    /**
     * Снимает foreground-уведомление туннеля и оба его ID из шторки.
     *
     * `stopForeground(STOP_FOREGROUND_REMOVE)` убирает постоянное уведомление, но на
     * части прошивок (MagicOS/HarmonyOS) запись остаётся до уничтожения сервиса,
     * а список серверов живёт отдельным уведомлением ([SERVERS_NOTIFICATION_ID]) и
     * раньше снимался только выбором сервера. Поэтому оба ID гасим явно.
     */
    private fun hideTunnelNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            // API < 24 не знает варианта с флагом: снимаем уведомление целиком.
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.cancel(TunnelNotificationController.NOTIFICATION_ID)
        manager?.cancel(TunnelNotificationController.SERVERS_NOTIFICATION_ID)
    }

    /**
     * Закрывает TUN и libbox в [closeExecutor] и завершает остановку.
     *
     * Порядок закрытия проверен по [LibboxPlatformAdapter.openTunInterface]: адаптер
     * отдаёт libbox сырой `established.fd`, но `ParcelFileDescriptor` остаётся
     * владельцем в Java. Интерфейс `tun0` — и системная иконка «VPN» — живёт, пока
     * открыт этот дескриптор, поэтому сначала закрываем его: иконка пропадает сразу,
     * а TUN-ридер sing-box получает EBADF и выходит точно так же, как при системном
     * `onRevoke()`. Обратный порядок (сначала `boxService.close()`) держал бы иконку
     * до конца shutdown libbox, а `ParcelFileDescriptor.close()` после Go закрывал бы
     * уже, возможно, переиспользованный номер дескриптора — то самое двойное закрытие.
     */
    private fun closeTunnelResources(
        serviceToClose: BoxService?,
        tunToClose: ParcelFileDescriptor?,
        stopToken: Int,
        restart: Boolean
    ) {
        try {
            tunToClose?.close()
        } catch (e: Exception) {
            AppLog.e(TAG, "Ошибка закрытия TUN", e)
        }
        try {
            serviceToClose?.close()
        } catch (e: Exception) {
            AppLog.e(TAG, "Ошибка остановки boxService", e)
        }
        if (!lifecycle.isCurrent(stopToken)) {
            // Туннель запустили заново: очередь перезапуска больше не актуальна,
            // иначе следующий ACTION_RESTART проигнорировался бы как «уже в очереди».
            restartPending = false
            AppLog.i(TAG, "Туннель запустили заново — сервис не останавливаем")
            return
        }
        if (restart) {
            AppLog.i(TAG, "Ресурсы освобождены — поднимаем туннель заново")
            mainHandler.post {
                if (!lifecycle.isCurrent(stopToken)) return@post
                val fromMonitor = restartPendingFromMonitor
                restartPending = false
                startTunnel(fromMonitor)
            }
        } else {
            mainHandler.post {
                if (lifecycle.isCurrent(stopToken)) stopSelf()
            }
        }
    }


    /**
     * Закрытие libbox/TUN в [closeExecutor]. Если сервис уже уничтожен и executor
     * остановлен, ресурсы всё равно закрываем на месте: порты 9090/2080 должны
     * освободиться, иначе следующий запуск sing-box упадёт.
     */
    private fun submitCloseTask(task: () -> Unit) {
        try {
            lastCloseFuture = closeExecutor.submit(Runnable { task() })
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            task()
        }
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        // Страховочный таймер остановки больше не нужен: сервис уже уничтожается.
        mainHandler.removeCallbacks(stopSelfWatchdog)
        // Уже отправленная задача закрытия libbox выполнится до конца, поток освободится.
        closeExecutor.shutdown()
        super.onDestroy()
    }

    override fun onCreate() {
        super.onCreate()
        // Каналы создаются один раз при старте сервиса: пересоздавать их на каждое
        // обновление статуса или скорости не нужно.
        notifications.ensureChannels()
    }

    /**
     * Переключает текущий узел в наборе избранных. Избранных может быть несколько:
     * звезда в списке серверов ставится каждой строке, а при старте выбирается первая.
     */
    private fun toggleFavoriteCurrentNode() {
        if (!isRunning) {
            // Звезда из старого уведомления: сервис держать незачем.
            stopSelf()
            return
        }
        workers.start(WORKER_FAVORITE) {
            try {
                val proxies = clashApi.fetchProxies() ?: run {
                    AppLog.w(TAG, "Избранное: Clash API недоступен")
                    return@start
                }
                val current = ClashApiClient.currentProxyNode(proxies)
                if (current.isEmpty()) {
                    AppLog.w(TAG, "Избранное: текущий узел не определён")
                    return@start
                }

                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                // Избранное и чёрный список правим под одним замком: иначе параллельное
                // «скрыть»/«звезда» затирало только что записанный список.
                val starred = synchronized(nodeListLock) {
                    val updated = NodeSelection.toggle(favoriteNodes(prefs), current)
                    val nowStarred = current in updated
                    val editor = prefs.edit()
                        .putString(KEY_FAVORITE_NODES, NodeSelection.serializeSet(updated))
                        .remove(KEY_FAVORITE_NODE)
                    if (nowStarred) {
                        // Скрытый узел не может быть избранным: звезда снимает 🙈.
                        val blacklisted = getBlacklistedNodes() - current
                        editor.putString(KEY_BLACKLISTED_NODES, NodeSelection.serializeSet(blacklisted))
                        editor.putString(NodeSelection.KEY_LAST_NODE, current)
                    }
                    editor.apply()
                    nowStarred
                }

                // Пометка ★ живёт в контроллере уведомлений: notify() должен идти
                // на Main Thread, а текст строки статуса принадлежит ему.
                notifications.setStarredPrefix(starred)
                toast(if (starred) "⭐ В избранном: $current" else "Убрано из избранного: $current")
                notifications.refreshPickerIfVisible()
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось переключить избранный узел", e)
            }
        }
    }

    @Volatile private var proMonitorActive = false
    private var proMonitorThread: Thread? = null

    private fun isAdBlockDnsEnabled(): Boolean =
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_ADBLOCK_DNS, false)

    /** Split Tunneling: exclude — весь телефон, кроме отмеченных приложений. */
    private fun isExcludeSplitMode(): Boolean = SplitMode.isExclude(Prefs.getSplitMode(this))

    /**
     * Обход локальных доменов работает только в `exclude`: в режиме «только выбранные»
     * мимо VPN и так идут все остальные приложения.
     */
    private fun isBypassLocalDomainsActive(): Boolean =
        isExcludeSplitMode() && Prefs.isBypassLocalDomains(this)

    /**
     * Правки готового конфига, которые не требуют перекачивания подписок:
     *  - DNS (обычный 1.1.1.1 ↔ AdGuard 94.140.14.14);
     *  - обход локальных доменов (`.ru`, `.by`, `.su`, `.xn--p1ai`) в exclude.
     *
     * Разбор идёт через [ConfigDnsPatcher] и [ConfigRoutePatcher]: строковая замена
     * адреса попадала в любые совпадения (`remark`, `sni`, `path`) и делала конфиг
     * невалидным — sing-box отвергал его целиком, и VPN не запускался.
     * Файл кэша не трогаем: иначе фоновая докачка возвращала бы обычный DNS и
     * AdGuard «отключался» сам.
     */
    private fun applyRuntimePatches(configJson: String): String {
        val withDns = ConfigDnsPatcher.patch(
            configJson = configJson,
            defaultDns = SubscriptionParser.DEFAULT_DNS_ADDRESS,
            adBlockDns = SubscriptionParser.ADGUARD_DNS_ADDRESS,
            adBlock = isAdBlockDnsEnabled()
        )
        return ConfigRoutePatcher.patchLocalDomains(
            withDns,
            bypassLocalDomains = isBypassLocalDomainsActive()
        )
    }

    /**
     * Пароль `http-in` в готовом конфиге должен совпадать с [Prefs.getLocalProxyPassword]:
     * сканер проб и резервная докачка подписок шлют `Proxy-Authorization` именно с ним.
     * Старый кэш `CACHE_FILE_NAME` мог быть собран с другим паролем (или без `users`) —
     * тогда каждая проба получала `HTTP 407`, и узлы оставались непроверенными.
     */
    private fun alignLocalProxyPassword(configJson: String): String {
        val password = Prefs.getLocalProxyPassword(this)
        val aligned = SubscriptionParser.ensureLocalProxyPassword(configJson, password)
        if (aligned !== configJson) {
            AppLog.w(TAG, "Пароль локального прокси в конфиге не совпадал — обновлён в JSON")
        }
        return aligned
    }

    private fun startProMonitor() {
        stopProMonitor()
        proMonitorActive = true
        proMonitorThread = Thread {
            var prevDown = -1L
            var prevUp = -1L
            var lastRxRate = -1L
            var lastTxRate = -1L
            var prevSampleMs = System.currentTimeMillis()
            var lastPingMs = -1
            /** Когда последний раз пробовали связность текущего узла (watchdog). */
            var lastWatchdogProbeAt = 0L
            /** Последний пинг, уже отправленный в SystemUI (чтобы не дёргать его зря). */
            var publishedPing = -1

            while (proMonitorActive && isRunning) {
                val pm = getSystemService(POWER_SERVICE) as? android.os.PowerManager
                val screenOn = pm?.isInteractive ?: true
                // С погашенным экраном обновляем строку реже — меньше будить CPU.
                val interval = if (screenOn) STATS_INTERVAL_MS else STATS_INTERVAL_SCREEN_OFF_MS
                try {
                    Thread.sleep(interval)
                } catch (_: InterruptedException) {
                    break
                }
                if (!proMonitorActive || !isRunning) break

                val now = System.currentTimeMillis()
                val elapsedMs = (now - prevSampleMs).coerceAtLeast(1L)
                prevSampleMs = now

                // Скорость считаем по счётчикам Clash API: там только трафик туннеля,
                // а TrafficStats.getTotalRxBytes() показывает весь телефон.
                val totals = clashApi.trafficTotals()
                if (totals != null) {
                    val (up, down) = totals
                    // После смены сервера /connections очищается: дельта отрицательная,
                    // просто переустанавливаем базовую точку.
                    if (prevDown >= 0 && down >= prevDown) {
                        lastRxRate = (down - prevDown) * 1000L / elapsedMs
                    }
                    if (prevUp >= 0 && up >= prevUp) {
                        lastTxRate = (up - prevUp) * 1000L / elapsedMs
                    }
                    prevDown = down
                    prevUp = up

                    // Автостоп «нет трафика»: считаем тем же тиком монитора, без
                    // отдельного будильника каждые 30 секунд.
                    if (getStopMode() == MODE_IDLE) {
                        val total = up + down
                        if (lastTrafficBytes >= 0L && total == lastTrafficBytes) {
                            if (idleSinceMs == 0L) {
                                idleSinceMs = now
                            } else if (now - idleSinceMs >= IDLE_TIMEOUT_MS) {
                                AppLog.i(TAG, "Нет трафика более 3 минут, останавливаем VPN")
                                mainHandler.post { stopTunnel() }
                                break
                            }
                        } else {
                            lastTrafficBytes = total
                            idleSinceMs = 0L
                        }
                    } else {
                        lastTrafficBytes = -1L
                        idleSinceMs = 0L
                    }
                } else {
                    // Clash API недоступен — не показываем «замороженную» скорость.
                    lastRxRate = -1
                    lastTxRate = -1
                    lastTrafficBytes = -1L
                    idleSinceMs = 0L
                }

                // Проверка связности текущего узла: watchdog решает, менять ли сервер.
                // Проба одна и не чаще WATCHDOG_INTERVAL_MS — батарея дороже скорости
                // реакции, а три подряд сбоя уже дают уверенный вывод.
                // Во время скана Gemini узел переключается сам: пробы через «proxy»
                // давали бы ложные провалы и лишние автопереключения.
                if (activeSmartDnsSession) {
                    // Группы `proxy` в Smart DNS конфиге нет: measureDelay("proxy") давал бы
                    // таймаут каждые 25 секунд, и watchdog счёл бы туннель мёртвым.
                    // Проверяем сам DNS-сервер честной пробой раз в SMART_DNS_HEALTH_INTERVAL_MS.
                    lastPingMs = activeSmartDnsPingMs
                    if (screenOn && !smartDnsScanActive && !isPinMode() &&
                        now - lastSmartDnsProbeAt >= SMART_DNS_HEALTH_INTERVAL_MS
                    ) {
                        // Проба идёт в фоновом слоте: тик монитора не должен ждать
                        // сетевые таймауты (DNS 2.5 с + HTTPS 4.5 с).
                        workers.start(WORKER_SMART_DNS_PROBE) { smartDnsHealthTick() }
                    }
                } else {
                    val watchdogInterval =
                        if (screenOn) WATCHDOG_INTERVAL_MS else WATCHDOG_INTERVAL_SCREEN_OFF_MS
                    if (!geminiScanner.isScanActive && now - lastWatchdogProbeAt >= watchdogInterval) {
                        lastWatchdogProbeAt = now
                        val delay = clashApi.measureDelay("proxy", timeoutMs = 3_000)
                        // Один таймаут — ещё не повод стирать пинг из шторки: значение
                        // обновится следующей удачной пробой (или пропадёт при переключении).
                        if (delay > 0) lastPingMs = delay
                        val decision = watchdog.onProbeResult(
                            success = delay > 0,
                            hasPhysicalInternet = platformAdapter.hasPhysicalInternet(),
                            pinMode = isPinMode(),
                            scanActive = geminiScanner.isScanActive,
                            nowMs = now
                        )
                        if (decision == ConnectivityWatchdog.Decision.SWITCH_NODE) {
                            lastPingMs = -1
                            AppLog.w(
                                TAG,
                                "Узел не ответил ${ConnectivityWatchdog.FAILURE_THRESHOLD} пробы " +
                                    "подряд при живом интернете — переключаем сервер"
                            )
                            // Переключение — на Main Thread: так оно не гоняется
                            // с ACTION_SWITCH_SERVER из шторки и виджета. Узел выбирает
                            // switchToNextServer: подтверждённые OK в приоритете, чёрный
                            // список и текущий узел исключены.
                            mainHandler.post { switchToNextServer(manual = false) }
                        }
                    }
                }

                // Живой снимок для плитки и виджета: пинг и скорости идут в TunnelState.
                // Пинг меняется редко и сразу виден пользователю — обновляем SystemUI
                // немедленно; чистая скорость ждёт троттлинга (не чаще [UI_SPEED_REFRESH_MS]).
                TunnelState.traffic(lastRxRate, lastTxRate)
                TunnelState.ping(lastPingMs)
                if (lastPingMs != publishedPing) {
                    publishedPing = lastPingMs
                    requestTileAndWidget()
                } else {
                    requestSpeedUi()
                }

                // Строку «статус + скорость/пинг» собирает контроллер уведомлений:
                // notify() уходит на Main Thread и только при реальном изменении текста.
                notifications.updateStats(lastRxRate, lastTxRate, lastPingMs)
            }
        }
        proMonitorThread?.start()
    }

    private fun stopProMonitor() {
        proMonitorActive = false
        proMonitorThread?.interrupt()
        proMonitorThread = null
    }
}


