package com.example.googleautotunnel

import android.app.AlarmManager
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
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy as NetProxy
import java.net.URL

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
        const val ACTION_SWITCH_SERVER = "com.example.googleautotunnel.SWITCH_SERVER"
        const val ACTION_UPDATE_MODE = "com.example.googleautotunnel.UPDATE_MODE"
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
        /** Фильтр «только серверы, где работает Gemini» (по умолчанию включён). */
        const val KEY_GEMINI_ONLY = "gemini_only"
        /** Строгий режим: переключать сервер, если регион не подходит (по умолчанию выкл.). */
        const val KEY_GEMINI_STRICT = "gemini_strict"
        /** Проверять доступность Gemini напрямую через gemini.google.com (по умолчанию вкл.). */
        const val KEY_GEMINI_PAGE_CHECK = "gemini_page_check"
        /** Кэш «узел → реальная страна выхода» (JSON, см. NodeCountryCache). */
        const val KEY_NODE_COUNTRY_CACHE = "node_country_cache"
        /** Включён ли AdGuard DNS (94.140.14.14) вместо обычного 1.1.1.1. */
        const val KEY_ADBLOCK_DNS = "adblock_dns"
        const val MODE_SCREEN_OFF = "screen_off"
        const val MODE_IDLE = "idle"
        const val MODE_MANUAL = "manual"

        /** Слоты фоновых потоков (см. [BackgroundWorkers]). */
        private const val WORKER_SCAN = "scanThread"
        private const val WORKER_SWITCH = "switchThread"
        private const val WORKER_COUNTRY_SYNC = "countrySyncThread"
        private const val WORKER_AFTER_NODE = "afterNodeThread"
        /** Подъём libbox/TUN: новый запуск не должен идти поверх старого. */
        private const val WORKER_START = "startThread"
        /** Сброс зависших соединений после смены физической сети. */
        private const val WORKER_NET_RESET = "netResetThread"

        /** Список серверов в шторке живёт в [TunnelNotificationController]. */
        const val ACTION_PICK_SERVER = "com.example.googleautotunnel.PICK_SERVER"
        const val ACTION_PICKER_PAGE = "com.example.googleautotunnel.PICKER_PAGE"
        const val EXTRA_PAGE = "page"
        const val CACHE_FILE_NAME = "singbox_config_v13.json"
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
        /** Сколько узлов максимум проверяем по стране за один скан. */
        private const val MAX_GEMINI_PROBES = 20
        /** Общий лимит времени на скан: дольше — прекращаем и честно сообщаем. */
        private const val GEMINI_SCAN_BUDGET_MS = 90_000L
        /** Автоматические повторные сканы не чаще, чем раз в столько. */
        private const val GEMINI_AUTO_RESCAN_MS = 2 * 60 * 1000L
        /** Полный проход «ПРОВЕРИТЬ GEMINI» идёт дольше обычного скана — видно прогресс. */
        private const val GEMINI_SWEEP_BUDGET_MS = 180_000L
        /** Сколько узлов максимум проверяем за один полный проход. */
        private const val MAX_GEMINI_SWEEP = 40
        /** Как часто в фоне перепроверяем страницу Gemini на активном узле. */
        private const val GEMINI_HEALTH_INTERVAL_MS = 10 * 60 * 1000L
        /** Шаг ожидания health-watch: чтобы реакция на остановку VPN была быстрой. */
        private const val HEALTH_TICK_MS = 5_000L
        /** Если у стольких живых узлов подряд не вышло узнать страну — проверка недоступна. */
        private const val MAX_PROBE_FAILURES = 3
        /** Лимит на одиночную проверку статуса узла (не скан): статус не должен висеть минуту. */
        private const val SINGLE_PROBE_BUDGET_MS = 20_000L
        /** Таймаут запроса страны: первый запрос через новый узел — это ещё TLS-хендшейк. */
        private const val COUNTRY_PROBE_TIMEOUT_MS = 4_000
        /** Страницу Gemini читаем дольше: там больше данных. */
        private const val PAGE_PROBE_TIMEOUT_MS = 5_000
        private const val PROBE_RETRY_DELAY_MS = 800L
        /** Пауза после переключения узла, чтобы sing-box успел поднять соединение. */
        private const val WARMUP_DELAY_MS = 700L
        private const val DELAY_TIMEOUT_MS = 1_500
        /** Сколько узлов максимум пингуем перед проверкой региона. */
        private const val MAX_DELAY_CHECKS = 40
        private const val DELAY_CHECK_PARALLELISM = 5
        /** UA обычного Android-браузера: Google иначе отдаёт «бот-челлендж» вместо страницы. */
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"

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
     * Клиент локального Clash API: HTTP и разбор JSON живут в [ClashApiClient],
     * чтобы сервис и экраны приложения не дублировали одни и те же запросы.
     */
    private val clashApi: ClashApiClient by lazy { ClashApiClient.forContext(this) }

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
            startForegroundFn = { id, notification -> startForeground(id, notification) },
            loadFavorites = { favoriteNodes(getSharedPreferences(PREFS_NAME, MODE_PRIVATE)) },
            loadBlacklisted = ::getBlacklistedNodes,
            loadCountryCache = ::loadCountryCache,
            formatNodeLabel = ::formatNodeLabel,
            delayTimeoutMs = DELAY_TIMEOUT_MS,
            delayParallelism = DELAY_CHECK_PARALLELISM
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
                workers.start(WORKER_NET_RESET) { clashApi.closeAllConnections() }
            }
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
     * переключения ([WORKER_SWITCH]), поток проверки после смены узла
     * ([WORKER_AFTER_NODE]) и скан ([WORKER_SCAN]), поэтому он потокобезопасный:
     * обычный `mutableSetOf` при одновременной записи терял элементы и падал.
     */
    private val ignoredNodes: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Фоновые потоки сервиса: скан регионов (scanThread), переключение сервера
     * (switchThread) и синхронизация страны в шторке (countrySyncThread).
     * [stopTunnel] их прерывает, поэтому после выключения VPN ни одна проба не продолжается.
     */
    private val workers = BackgroundWorkers()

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
     * scanThread/switchThread/countrySyncThread). Длинные шаги проверяют это до старта,
     * чтобы после выключения VPN не было ни сетевых проб, ни тостов.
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
                fromMonitor = intent.getBooleanExtra(EXTRA_STARTED_BY_MONITOR, false)
            )
            ACTION_STOP -> stopTunnel()
            ACTION_RESTART -> restartTunnel()
            ACTION_SWITCH_SERVER ->
                switchToNextServer(manual = intent.getBooleanExtra(EXTRA_MANUAL, false))
            ACTION_UPDATE_MODE -> applyStopMode()
            ACTION_VERIFY_GEMINI -> verifyGeminiAsync(
                force = true,
                sweepAll = intent.getBooleanExtra(EXTRA_SWEEP_ALL, false)
            )
            ACTION_TRUST_NODE -> trustNodeAsync(intent.getStringExtra(EXTRA_SERVER_NAME))
            ACTION_CANCEL_SCAN -> cancelGeminiScan()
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

    private fun startTunnel(fromMonitor: Boolean) {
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
        ignoredNodes.clear()
        // Плитка и виджет получают фазу STARTING сразу: до этого они показывали «Выкл»
        // всё время, пока грузилась подписка и поднимался libbox.
        TunnelState.starting(nodeCount = Prefs.getLastNodeCount(this))
        requestTileAndWidget()
        registerSystemWatchers()
        installLocalProxyAuth()
        // last_node и favorite_node приводим к одному узлу до чтения конфига: иначе
        // шторка и список серверов показывают разные «текущие» серверы (а после
        // «Обновить базу» избранным остаётся тег из старой подписки).
        syncNodePrefsOnStart()
        notifications.startForeground("Запуск туннеля...")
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
                val cacheFile = File(filesDir, CACHE_FILE_NAME)
                val forceRefresh = Prefs.consumeForceRefresh(this)
                val lastFetch = Prefs.getLastFetchTime(this)
                val now = System.currentTimeMillis()
                val isStale = (now - lastFetch) > REFRESH_INTERVAL_MS

                val configJson: String
                val nodeCount: Int

                if (!forceRefresh && cacheFile.exists() && cacheFile.length() > 100) {
                    configJson = patchDnsForAdBlock(cacheFile.readText())
                    nodeCount = Prefs.getLastNodeCount(this)
                    if (isStale) {
                        refreshCacheInBackground(cacheFile)
                    }
                } else {
                    val result = SubscriptionParser.fetchAndBuildConfig(
                        Prefs.getSubscriptionUrls(this).joinToString("\n"),
                        Prefs.FALLBACK_SUB_URLS,
                        clashSecret = Prefs.getClashSecret(this),
                        // Пароль локального прокси — отдельный, не секрет Clash API.
                        httpProxyPassword = Prefs.getLocalProxyPassword(this),
                        adBlockDns = isAdBlockDnsEnabled()
                    )
                    writeCacheAtomically(cacheFile, result.configJson)
                    Prefs.setLastFetchTime(this, now)
                    Prefs.setLastNodeCount(this, result.nodeCount)
                    pruneCountryCacheKeepTrusted(result.nodeTags)
                    configJson = result.configJson
                    nodeCount = result.nodeCount
                }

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
                    try {
                        service.close()
                    } catch (e: Exception) {
                        AppLog.w(TAG, "Не удалось закрыть невостребованный boxService", e)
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
                notifications.update(
                    when {
                        isPinMode() && isGeminiOnlyEnabled() ->
                            "Туннель активен ($nodeCount узлов · Gemini ✅) 🔒"
                        isPinMode() -> "Туннель активен ($nodeCount узлов · EU/US) 🔒"
                        isGeminiOnlyEnabled() -> "Туннель активен ($nodeCount узлов · Gemini ✅)"
                        else -> "Туннель активен ($nodeCount узлов · EU/US)"
                    }
                )
                mainHandler.post { applyStopMode() }
                updateCountryNotificationAsync()
                // Раз в 10 минут проверяем, что страница Gemini всё ещё открывается
                // через выбранный узел: если сервер деградировал — меняем автоматически.
                startGeminiHealthWatch()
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
                }
            }
        }
    }

    private fun switchToNextServer(manual: Boolean) {
        if (!isRunning) {
            // Автопереключение или виджет после выключения VPN: сервис не держим.
            stopSelf()
            return
        }
        // Пользователь переключил сервер сам — туннель больше не «автоматический»,
        // и монитор приложений не должен его выключать.
        if (manual) startedByMonitor = false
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
                val cache = loadCountryCache()
                val blacklisted = getBlacklistedNodes()
                val all = buildCandidates(proxies, cache, now)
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
                if (!isCancelled()) afterNodeChangeAsync(next.delay)
            } catch (e: Exception) {
                AppLog.w(TAG, "Ошибка переключения сервера", e)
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
        // Ручной выбор сервера из списка: туннель становится «пользовательским».
        startedByMonitor = false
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
                if (!isCancelled()) afterNodeChangeAsync(delay)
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
                        afterNodeChangeAsync(delay)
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

    private fun nodeStatusText(label: String): String =
        if (isPinMode()) "Активен · $label 🔒" else "Активен · $label"

    /** Замыкает текущий узел в selector — для кнопки «закрепить» в приложении. */
    private fun pinCurrentNode() {
        if (!isRunning) {
            // Галочка «закрепить» могла прийти из старого уведомления/виджета.
            stopSelf()
            return
        }
        Thread {
            try {
                val proxies = clashApi.fetchProxies() ?: return@Thread
                val current = ClashApiClient.currentProxyNode(proxies)
                if (current.isEmpty()) return@Thread

                selectNodeInternal(current)
                if (isRunning) afterNodeChangeAsync(ClashApiClient.lastDelay(proxies.optJSONObject(current)))
                AppLog.i(TAG, "Сервер закреплён вручную: $current")
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось закрепить текущий сервер", e)
            }
        }.start()
    }

    /**
     * Фильтр «только серверы, где работает Gemini».
     * Галочки в интерфейсе больше нет: проверка включена всегда, иначе приложение
     * снова начнёт выбирать узлы из закрытых регионов.
     */
    private fun isGeminiOnlyEnabled(): Boolean = true

    /**
     * Авто-переключение сервера, если регион не подходит. Раньше это был «строгий режим»
     * с галочкой; теперь выбор сервера для Gemini — штатное поведение приложения.
     */
    private fun isStrictMode(): Boolean = true

    /**
     * Проверять доступность Gemini напрямую через gemini.google.com.
     * Это главный источник вердикта (гео-IP только подпись страны и резерв),
     * поэтому выключателя больше нет.
     */
    private fun isGeminiPageCheckEnabled(): Boolean = true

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
        TunnelWidgetProvider.requestUpdate(this)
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

    private fun loadCountryCache(): MutableMap<String, NodeCountryCache.Entry> =
        NodeCountryCache.parse(
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_NODE_COUNTRY_CACHE, null)
        )

    private fun saveCountryCache(entries: Map<String, NodeCountryCache.Entry>) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(
                KEY_NODE_COUNTRY_CACHE,
                NodeCountryCache.serialize(entries, System.currentTimeMillis())
            )
            .apply()
        // Экран серверов перечитает кэш по этому событию, а не опросом раз в 2 секунды.
        TunnelState.notifyCacheUpdated()
    }

    /** Кэш читают и пишут несколько потоков (скан, статус, «доверять») — пишем атомарно. */
    private val countryCacheLock = Any()

    private fun rememberNodeCountry(node: String, country: String) {
        synchronized(countryCacheLock) {
            val entries = loadCountryCache()
            NodeCountryCache.put(entries, node, country, System.currentTimeMillis())
            saveCountryCache(entries)
        }
    }

    /**
     * После пересборки конфига кэш стран приводим к новому списку узлов.
     *
     * Теги стабильны (`<CODE>-<hash8>`, см. [NodeId]), поэтому запись узла, который
     * остался в подписке, описывает тот же сервер — её сохраняем. Удаляем только
     * просроченные записи и записи исчезнувших узлов; доверенные живут 30 дней.
     *
     * [nodeTags] = null — список узлов неизвестен (старый кэш конфига): тогда
     * оставляем лишь доверенные записи.
     */
    private fun pruneCountryCacheKeepTrusted(nodeTags: Collection<String>? = null) {
        synchronized(countryCacheLock) {
            val entries = loadCountryCache()
            val now = System.currentTimeMillis()
            if (nodeTags.isNullOrEmpty()) {
                NodeCountryCache.retainTrustedOnly(entries, now)
            } else {
                NodeCountryCache.retainKnownTags(entries, nodeTags, now)
            }
            saveCountryCache(entries)
        }
    }

    /** Узлы из Clash API вместе с известной (кэш) страной выхода. */
    private fun buildCandidates(
        proxies: JSONObject,
        cache: Map<String, NodeCountryCache.Entry>,
        now: Long
    ): List<GeminiRegionPicker.Candidate> {
        val group = proxies.optJSONObject("proxy") ?: return emptyList()
        val all = group.optJSONArray("all") ?: return emptyList()
        val current = ClashApiClient.currentProxyNode(proxies)
        val result = mutableListOf<GeminiRegionPicker.Candidate>()
        for (i in 0 until all.length()) {
            val name = all.optString(i, "")
            if (name.isEmpty() || name == "auto") continue
            result.add(
                GeminiRegionPicker.Candidate(
                    name = name,
                    delay = ClashApiClient.lastDelay(proxies.optJSONObject(name)),
                    status = NodeCountryCache.status(cache[name], now),
                    current = name == current
                )
            )
        }
        return result
    }

    /** Переключает selector и сбрасывает старые соединения. */
    private fun selectNodeInternal(node: String) {
        // VPN уже выключили — переключать нечего, Clash API вот-вот станет недоступен.
        if (isCancelled()) return
        clashApi.selectProxy("proxy", node)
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
        // Даём sing-box пересоздать соединения, иначе проба уйдёт через прежний узел.
        try {
            Thread.sleep(WARMUP_DELAY_MS)
        } catch (_: InterruptedException) {
            // Остановка VPN: прерывание нужно сохранить, иначе цикл скана пойдёт дальше.
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Переключает только селектор проб ([SubscriptionParser.PROBE_OUTBOUND_TAG]).
     *
     * Локальный HTTP-прокси (`http-in`) маршрутизируется через него, поэтому проба идёт
     * нужным узлом, а рабочий `proxy` и соединения пользователя остаются нетронутыми.
     */
    private fun selectProbeNodeInternal(node: String) {
        if (isCancelled()) return
        clashApi.selectProxy(SubscriptionParser.PROBE_OUTBOUND_TAG, node)
        // Небольшая пауза: sing-box должен применить выбор селектора до первого запроса.
        try {
            Thread.sleep(150L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Запрос через локальный HTTP-прокси: отвечает тот узел, который выбран в selector.
     * Возвращает тело ответа или null, если узел не пустил запрос.
     * Причину неудачи складываем в [lastProbeError], чтобы показать её пользователю.
     */
    private fun fetchThroughLocalProxy(url: String, timeoutMs: Int = COUNTRY_PROBE_TIMEOUT_MS): String? {
        val proxy = NetProxy(
            NetProxy.Type.HTTP,
            InetSocketAddress("127.0.0.1", SubscriptionParser.LOCAL_PROXY_PORT)
        )
        return try {
            val conn = (URL(url).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                setRequestProperty("User-Agent", "GoogleAutoTunnel")
                // Без `Connection: close` HttpURLConnection может переиспользовать сокет
                // из Keep-Alive-пула, открытый через предыдущий узел, и проба нового
                // узла уйдёт по старому маршруту.
                setRequestProperty("Connection", "close")
                // Авторизация локального прокси — на каждом запросе. Полагаться только на
                // глобальный Authenticator нельзя: он один на процесс, срабатывает лишь
                // после 407 (лишний круг запросов), а для HTTPS (CONNECT) может не
                // вызываться вовсе — проба молча получала «HTTP 407».
                LocalProxyAuth.authorize(
                    this,
                    SubscriptionParser.LOCAL_PROXY_USER,
                    localProxyPasswordValue()
                )
            }
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    lastProbeError = when (code) {
                        407 -> "локальный прокси требует авторизацию (HTTP 407)"
                        else -> "HTTP $code ($url)"
                    }
                    null
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            lastProbeError = describeProbeError(e, url)
            AppLog.w(TAG, "Запрос через $url не удался: $lastProbeError")
            null
        }
    }

    /** Человеческая причина, почему не удалось проверить страну. */
    private fun describeProbeError(e: Exception, url: String): String {
        val host = try {
            URL(url).host
        } catch (_: Exception) {
            url
        }
        return when (e) {
            is java.net.UnknownHostException -> "нет DNS для $host через узел"
            is java.net.SocketTimeoutException -> "таймаут ответа $host"
            is java.net.ConnectException -> "узел не принял соединение"
            else -> "${e.javaClass.simpleName}: ${e.message ?: host}"
        }
    }

    /**
     * Реальная страна выхода текущего узла (ISO-код) или null.
     * [deadlineMs] — общий дедлайн скана (0 = без дедлайна): чем меньше времени осталось,
     * тем меньше резервных сервисов и попыток, иначе один узел съедал целую минуту.
     */
    private fun probeExitCountry(deadlineMs: Long = 0L): String? {
        val urls = listOf(GeminiRegions.COUNTRY_API_URL) + GeminiRegions.FALLBACK_PROBE_URLS
        lastProbeError = null
        for ((index, url) in urls.withIndex()) {
            val now = System.currentTimeMillis()
            if (!ProbeBudget.canProbe(deadlineMs, now)) {
                lastProbeError = "закончилось время проверки региона"
                break
            }
            if (index >= ProbeBudget.maxUrls(deadlineMs, now, urls.size)) break
            val attempts = ProbeBudget.attempts(deadlineMs, now)
            for (attempt in 1..attempts) {
                val body = fetchThroughLocalProxy(url)
                if (body != null) {
                    val code = GeminiRegions.parseProbeResponse(url, body)
                    if (code != null) return code
                    lastProbeError = "непонятный ответ $url"
                }
                if (attempt < attempts) {
                    try {
                        Thread.sleep(PROBE_RETRY_DELAY_MS)
                    } catch (_: InterruptedException) {
                    }
                }
            }
        }
        return null
    }

    /** Состояние узла: страна выхода, вердикт Gemini и признак ручного доверия. */
    private data class NodeState(
        val country: String?,
        val status: GeminiRegions.Status,
        val pageVerified: Boolean,
        val trusted: Boolean,
        val determined: Boolean
    )

    /**
     * Состояние узла.
     *
     * Порядок проверки развёрнут: сначала спрашиваем саму страницу `gemini.google.com` —
     * это ответ Google, а не догадка гео-базы. Гео-IP нужен для подписи страны в шторке
     * («🇩🇪 Германия») и как резерв, когда страница не дала внятного ответа
     * (403/429/5xx, JS-челлендж, пустой Location).
     */
    private fun probeNodeState(node: String, deadlineMs: Long = 0L): NodeState {
        // Остановка VPN/прерывание потока: сетевые пробы не начинаем вообще.
        if (isCancelled()) return cancelledNodeState()
        val entries = loadCountryCache()
        val now = System.currentTimeMillis()
        val cached = entries[node]
        if (NodeCountryCache.isTrusted(cached, now)) {
            return NodeState(
                country = cached?.country,
                status = GeminiRegions.Status.OK,
                pageVerified = true,
                trusted = true,
                determined = true
            )
        }

        // 1. Страница Gemini — главный признак: открылась или заглушка «регион недоступен».
        // Перед пробами переключаем probe-селектор: рабочий `proxy` при скане не меняется.
        selectProbeNodeInternal(node)
        if (isCancelled()) return cancelledNodeState()
        var verdict = GeminiProbe.Verdict.UNKNOWN
        if (isGeminiPageCheckEnabled() &&
            ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())
        ) {
            verdict = fetchGeminiVerdict(GeminiProbe.PAGE_URL)
            if (verdict == GeminiProbe.Verdict.UNKNOWN &&
                ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())
            ) {
                for (url in GeminiProbe.SECONDARY_URLS) {
                    verdict = fetchGeminiVerdict(url)
                    if (verdict != GeminiProbe.Verdict.UNKNOWN) break
                }
            }
        }

        // Страницу проверили, но VPN успели выключить — второй запрос (страна) уже не нужен.
        if (isCancelled()) return cancelledNodeState()

        // 2. Страна выхода — только для подписи и как резерв. Если страница уже сказала
        //    «не работает», лишний запрос не тратим.
        val country = when {
            verdict == GeminiProbe.Verdict.BLOCKED -> null
            ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis()) -> probeExitCountry(deadlineMs)
            else -> null
        }
        if (isCancelled()) return cancelledNodeState()
        val geoStatus = if (country != null) {
            GeminiRegions.status(country)
        } else {
            GeminiRegions.Status.UNKNOWN
        }

        val status = GeminiProbe.decide(verdict, geoStatus)
        rememberNodeState(node, country, verdict, status)
        return NodeState(
            country = country,
            status = status,
            pageVerified = verdict == GeminiProbe.Verdict.OK,
            trusted = false,
            determined = country != null || verdict != GeminiProbe.Verdict.UNKNOWN
        )
    }

    /** Проверку прервали (VPN выключили): ни страны, ни вердикта нет. */
    private fun cancelledNodeState(): NodeState = NodeState(
        country = null,
        status = GeminiRegions.Status.UNKNOWN,
        pageVerified = false,
        trusted = false,
        determined = false
    )

    private fun rememberNodeState(
        node: String,
        country: String?,
        verdict: GeminiProbe.Verdict,
        status: GeminiRegions.Status
    ) {
        synchronized(countryCacheLock) {
            val entries = loadCountryCache()
            NodeCountryCache.put(
                entries = entries,
                node = node,
                country = country,
                now = System.currentTimeMillis(),
                pageOk = verdict == GeminiProbe.Verdict.OK,
                // Только реальная заглушка от Google. Раньше сюда попадал и вердикт гео-IP,
                // и ложное «страна RU» кэшировалось как подтверждённая блокировка на 12 часов.
                pageBlocked = verdict == GeminiProbe.Verdict.BLOCKED
            )
            saveCountryCache(entries)
        }
        AppLog.i(TAG, "Узел $node: страна=${country ?: "?"}, страница=$verdict, статус=$status")
    }

    /** Вердикт по ответу страницы Gemini через текущий узел. */
    private fun fetchGeminiVerdict(url: String): GeminiProbe.Verdict {
        val proxy = NetProxy(
            NetProxy.Type.HTTP,
            InetSocketAddress("127.0.0.1", SubscriptionParser.LOCAL_PROXY_PORT)
        )
        return try {
            val conn = (URL(url).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = PAGE_PROBE_TIMEOUT_MS
                readTimeout = PAGE_PROBE_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = false
                // Проба не должна переиспользовать сокет из Keep-Alive-пула прежнего узла.
                setRequestProperty("Connection", "close")
                setRequestProperty("User-Agent", BROWSER_USER_AGENT)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("Accept-Encoding", "identity")
                // Без этого заголовка sing-box отвечает 407 и вердикт всегда UNKNOWN.
                LocalProxyAuth.authorize(
                    this,
                    SubscriptionParser.LOCAL_PROXY_USER,
                    localProxyPasswordValue()
                )
            }
            try {
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val body = if (code in 200..299) readLimitedText(conn.inputStream, 64 * 1024) else ""
                val verdict = GeminiProbe.verdict(code, location, body)
                val redirect = if (location.isNullOrBlank()) "" else " → $location"
                AppLog.i(TAG, "Gemini-страница $url: HTTP $code$redirect = $verdict")
                verdict
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Проверка Gemini через $url не удалась: ${e.message}")
            GeminiProbe.Verdict.UNKNOWN
        }
    }

    /** Читаем не больше [limit] символов: дальше идёт скриптовая «начинка» страницы. */
    private fun readLimitedText(stream: InputStream, limit: Int): String {
        return try {
            stream.bufferedReader().use { reader ->
                val buffer = CharArray(8 * 1024)
                val out = StringBuilder()
                while (out.length < limit) {
                    val read = reader.read(buffer)
                    if (read <= 0) break
                    out.append(buffer, 0, read)
                }
                out.toString()
            }
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * После смены узла: проверяем, открывается ли Gemini с этого сервера, и показываем
     * страну в шторке. Если Google ответил заглушкой «регион недоступен» — сразу ищем
     * другой узел: пользователь не должен увидеть эту надпись в самом Gemini.
     */
    private fun afterNodeChangeAsync(delayHint: Int = 0) {
        if (isCancelled()) return
        // Слот afterNodeThread: новая проверка отменяет прежнюю, а stopTunnel()
        // прерывает её совсем — проба не пойдёт в сеть после выключения VPN.
        workers.start(WORKER_AFTER_NODE) {
            val node = clashApi.currentSelectedNode() ?: return@start
            val deadline = System.currentTimeMillis() + SINGLE_PROBE_BUDGET_MS
            val state = probeNodeState(node, deadline)
            if (isCancelled()) return@start
            showNodeStatus(node, state.country, delayHint, state.status, state.pageVerified)
            // Закреплённый узел — выбор пользователя: автопоиск другого его не трогает.
            if (isStrictMode() && !isPinMode() && !state.trusted &&
                state.status == GeminiRegions.Status.UNSUPPORTED
            ) {
                verifyGeminiAsync(force = false)
            }
        }
    }

    private fun showNodeStatus(
        node: String,
        country: String?,
        delay: Int,
        status: GeminiRegions.Status,
        pageVerified: Boolean = false
    ) {
        if (!isRunning) return
        // Вердикт Gemini и реальная страна выхода уходят в общий снимок: плитка и виджет
        // показывают «🇩🇪 64 мс», а не безликое «Активен».
        TunnelState.nodeChanged(
            node = node,
            country = country,
            geminiStatus = status,
            pageVerified = pageVerified,
            delayMs = delay
        )
        requestTileAndWidget()
        val label = if (country != null) GeminiRegions.label(country) else formatNodeLabel(node, delay)
        val pingStr = if (delay > 0) " (${delay} мс)" else ""
        // Сводка проверки: в шторке сразу видно, сколько серверов реально работает с Gemini.
        val summary = verificationSummary()
        val suffix = if (summary.isEmpty()) "" else " · $summary"
        val text = when {
            status == GeminiRegions.Status.OK && pageVerified ->
                "✅ Gemini (проверено страницей) · $label$pingStr$suffix"
            status == GeminiRegions.Status.OK -> "✅ Gemini · $label$pingStr$suffix"
            status == GeminiRegions.Status.UNSUPPORTED ->
                "🚫 Регион не поддерживает Gemini: $label$pingStr$suffix"
            else -> "❔ Регион не проверен · $label$pingStr$suffix"
        }
        notifications.update(nodeStatusText(text))
    }

    /**
     * Короткая сводка проверок для строки уведомления: «✅ 5/40 в списке».
     * Считается по кэшу, поэтому не требует сети и обновляется вместе со статусом.
     */
    private fun verificationSummary(): String {
        val cache = loadCountryCache()
        if (cache.isEmpty()) return ""
        val now = System.currentTimeMillis()
        var ok = 0
        var blocked = 0
        for (entry in cache.values) {
            when (NodeCountryCache.status(entry, now)) {
                GeminiRegions.Status.OK -> ok++
                GeminiRegions.Status.UNSUPPORTED -> blocked++
                GeminiRegions.Status.UNKNOWN -> {}
            }
        }
        val parts = mutableListOf("✅ $ok/${cache.size}")
        if (blocked > 0) parts.add("🚫 $blocked")
        return parts.joinToString(" · ")
    }

    /**
     * «✅ Gemini здесь работает»: узел (по имени или текущий) помечается доверенным,
     * автопереключение его не трогает. Доверие живёт 30 дней.
     */
    private fun trustNodeAsync(nodeName: String?) {
        if (!isRunning) {
            toast("Сначала запустите туннель")
            // «Gemini здесь работает» из старого списка после выключения VPN.
            stopSelf()
            return
        }
        Thread {
            val requested = nodeName?.takeIf { it.isNotEmpty() }
            val node = requested ?: clashApi.currentSelectedNode()
            if (node == null) {
                toast("Не удалось определить текущий узел")
                return@Thread
            }
            if (requested != null) {
                selectNodeInternal(requested)
                if (isCancelled()) return@Thread
            }
            // Проверка страны идёт через probe-селектор: рабочий узел уже выбран выше.
            selectProbeNodeInternal(node)
            if (isCancelled()) return@Thread
            val country = probeExitCountry(System.currentTimeMillis() + SINGLE_PROBE_BUDGET_MS)
            if (isCancelled()) return@Thread
            synchronized(countryCacheLock) {
                val entries = loadCountryCache()
                NodeCountryCache.markTrusted(entries, node, country, System.currentTimeMillis())
                saveCountryCache(entries)
            }
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString(NodeSelection.KEY_LAST_NODE, node)
                .apply()
            showNodeStatus(node, country, 0, GeminiRegions.Status.OK, pageVerified = true)
            AppLog.i(TAG, "Узел помечен доверенным: $node (${country ?: "?"})")
            toast("Сервер доверенный: Gemini здесь работает (30 дней)")
        }.start()
    }

    @Volatile
    private var geminiScanActive = false

    /**
     * Поколение скана: «Стоп скан» и новый скан не должны гасить прогресс друг друга.
     * Зависший в сети старый поток, выходя из `finally`, увидит чужое поколение
     * и не тронет состояние нового скана.
     */
    private val scanGeneration = java.util.concurrent.atomic.AtomicInteger(0)

    /** Когда автоматический скан запускался в последний раз (для «остывания»). */
    @Volatile
    private var lastAutoGeminiScanAt = 0L

    /** Последняя причина, почему не удалось определить страну (для отчёта и логов). */
    @Volatile
    private var lastProbeError: String? = null

    /**
     * Проверка Gemini-совместимости узлов.
     *
     * [force] = true — ручная команда из UI: без «остывания».
     * [sweepAll] = true — полный проход «ПРОВЕРИТЬ GEMINI»: проверяем каждый живой узел
     * и оставляем метки ✅/🚫 в списке серверов, а не останавливаемся на первом рабочем.
     *
     * Автоматически запускается после смены узла и фоновой перепроверкой страницы,
     * поэтому галочек в интерфейсе больше нет.
     */
    private fun verifyGeminiAsync(force: Boolean, sweepAll: Boolean = false) {
        if (!isRunning) {
            if (force) toast("Сначала запустите туннель")
            // Кнопка «Проверить Gemini» из старого уведомления/списка после выключения VPN.
            stopSelf()
            return
        }
        if (geminiScanActive) {
            if (force) toast("Проверка уже идёт")
            return
        }
        val now = System.currentTimeMillis()
        // Иначе после каждого автопереключения мы бы заново перебирали весь список.
        if (!force && now - lastAutoGeminiScanAt < GEMINI_AUTO_RESCAN_MS) return
        lastAutoGeminiScanAt = now
        geminiScanActive = true
        // Живой прогресс для ярлыка Gemini: карточка показывает «Проверяю Gemini: 3/12».
        TunnelState.scanStarted()
        // Токен поколения: скан, отменённый кнопкой, не погасит прогресс следующего.
        val scanToken = scanGeneration.incrementAndGet()
        // Слот scanThread: stopTunnel() прерывает скан, чтобы после выключения VPN
        // не осталось ни сетевых проб, ни строк «Проверяю Gemini...» в шторке.
        workers.start(WORKER_SCAN) {
            try {
                runGeminiScan(sweepAll)
            } catch (e: Exception) {
                AppLog.w(TAG, "Не удалось проверить регионы Gemini", e)
            } finally {
                if (scanGeneration.get() == scanToken) {
                    geminiScanActive = false
                    TunnelState.scanFinished()
                }
            }
        }
    }

    /**
     * «Стоп скан»: прерываем только поток проверки, туннель продолжает работать.
     *
     * Скан спрашивает отмену через [WorkCancellation] (поток прерван), поэтому после
     * возврата из метода новые пробы не начинаются, а прогресс в UI сразу гаснет
     * ([TunnelState.scanFinished]) — не нужно ждать, пока поток выйдет из сети.
     */
    private fun cancelGeminiScan() {
        if (!isRunning) {
            // «Стоп скан» из старого уведомления после выключения VPN: сервис не держим.
            stopSelf()
            return
        }
        if (!geminiScanActive) {
            toast("Проверка Gemini не запущена")
            return
        }
        // Новое поколение: поток старого скана при выходе из finally не должен
        // погасить прогресс только что запущенного скана.
        scanGeneration.incrementAndGet()
        workers.cancel(WORKER_SCAN)
        geminiScanActive = false
        TunnelState.scanFinished()
        if (isRunning) {
            notifications.update(nodeStatusText("Проверка Gemini остановлена"))
        }
        toast("Проверка Gemini остановлена")
    }

    /**
     * Поиск узла, с которого работает Gemini:
     *  1) уже проверенный узел из кэша — берём сразу, без запросов;
     *  2) мёртвые узлы отсеиваем параллельными «пингами» через Clash API —
     *     иначе туннель переключался бы на каждый нерабочий сервер и всё висло;
     *  3) у живых узлов по очереди спрашиваем реальную страну выхода
     *     (selector один, поэтому последовательно, но с общим лимитом времени).
     */
    private fun runGeminiScan(sweepAll: Boolean = false) {
        if (isCancelled()) return
        val startedAt = System.currentTimeMillis()
        val deadlineMs = startedAt +
            (if (sweepAll) GEMINI_SWEEP_BUDGET_MS else GEMINI_SCAN_BUDGET_MS)
        val proxies = clashApi.fetchProxies() ?: return
        val cache = loadCountryCache()
        val now = System.currentTimeMillis()
        val blacklisted = getBlacklistedNodes()

        // Доверенный узел: пользователь уже подтвердил, что Gemini здесь работает.
        // В полном проходе не выходим сразу — надо проверить и остальные серверы.
        // Скрытый узел не считаем «хорошим выбором», даже если он доверенный.
        val currentNode = clashApi.currentSelectedNode()
        if (!sweepAll && currentNode != null && currentNode !in blacklisted &&
            NodeCountryCache.isTrusted(cache[currentNode], now)
        ) {
            showNodeStatus(currentNode, cache[currentNode]?.country, 0, GeminiRegions.Status.OK, pageVerified = true)
            return
        }

        // Узлы из чёрного списка не проверяем и не выбираем: пользователь их скрыл.
        val candidates = buildCandidates(proxies, cache, now).filter { it.name !in blacklisted }
        if (candidates.isEmpty()) {
            notifications.update(
                nodeStatusText(
                    if (blacklisted.isEmpty()) "⚠️ Gemini: список серверов пуст"
                    else "⚠️ Gemini: все серверы в чёрном списке (🙈)"
                )
            )
            return
        }

        val ordered = GeminiRegionPicker.order(candidates)

        // Уже проверенный подходящий узел — самый быстрый из известных (кроме полного прохода).
        if (!sweepAll) {
            ordered.firstOrNull { it.status == GeminiRegions.Status.OK }
                ?.let { known ->
                    val entry = cache[known.name]
                    if (!known.current) selectNodeInternal(known.name)
                    finishGeminiPick(
                        node = known.name,
                        country = entry?.country,
                        delay = known.delay,
                        pageVerified = entry?.pageOk == true || entry?.trusted == true
                    )
                    return
                }
        }

        // Обычный скан проверяет только неизвестные узлы; полный проход — все,
        // чтобы у каждого сервера в списке появилась метка ✅/🚫.
        val toScan = if (sweepAll) ordered else ordered.filter { it.status == GeminiRegions.Status.UNKNOWN }
        if (toScan.isEmpty()) {
            // Все узлы уже помечены закрытыми — перебирать нечего.
            reportGeminiFailure(0, 0, emptySet(), probeBlocked = false, nothingToCheck = true)
            return
        }

        notifications.update(
            if (sweepAll) "Проверяю Gemini на всех серверах..." else "Проверяю регион для Gemini..."
        )
        // Пинги входят в общий бюджет скана: иначе до 90 секунд уходило только на них.
        val delayBudgetMs = ((deadlineMs - System.currentTimeMillis()) / 2).coerceIn(5_000L, 90_000L)
        val delays = clashApi.measureDelays(
            toScan.take(MAX_DELAY_CHECKS).map { it.name },
            timeoutMs = DELAY_TIMEOUT_MS,
            maxWaitMs = delayBudgetMs,
            parallelism = DELAY_CHECK_PARALLELISM,
            isCancelled = ::isCancelled
        )
        val alive = toScan
            .mapNotNull { candidate ->
                val measured = delays[candidate.name] ?: -1
                if (measured > 0) candidate to measured else null
            }
            .sortedBy { it.second }
        // Если API задержек не ответил ни по одному узлу (бывает на старых сборках
        // libbox), не сдаёмся: проверяем несколько узлов напрямую, как раньше.
        val toCheck = if (alive.isNotEmpty()) {
            alive
        } else {
            AppLog.w(TAG, "Clash API не измерил задержки — проверяем узлы напрямую")
            toScan.take(MAX_GEMINI_PROBES).map { it to it.delay }
        }
        if (toCheck.isEmpty()) {
            reportGeminiFailure(0, 0, emptySet(), probeBlocked = false, nothingToCheck = false)
            return
        }

        val probeLimit = if (sweepAll) MAX_GEMINI_SWEEP else MAX_GEMINI_PROBES
        // Реальный лимит проверок: от него считается прогресс в карточке ярлыка Gemini.
        // Раньше тоталом был весь список, и при лимите 20 из 60 узлов счётчик замирал.
        val scanTotal = minOf(toCheck.size, probeLimit)
        TunnelState.scanStarted(scanTotal)
        val closedCountries = linkedSetOf<String>()
        var probeFailures = 0
        var checked = 0
        var okCount = 0
        var blockedCount = 0
        var unknownCount = 0
        // Лучший рабочий узел: первый ✅ по возрастанию пинга (список уже отсортирован).
        var bestOk: Triple<String, String?, Int>? = null
        // Подтверждён ли лучший узел реальной страницей Gemini (а не только гео-IP).
        var bestOkPageVerified = false

        for ((candidate, delay) in toCheck) {
            if (isCancelled()) return
            if (checked >= probeLimit) break
            if (!ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())) break

            // Рабочий селектор `proxy` во время скана не переключаем: проба сама
            // направит http-in через probe (см. selectProbeNodeInternal в probeNodeState).
            checked++
            val state = probeNodeState(candidate.name, deadlineMs)
            if (isCancelled()) return
            if (!state.determined) {
                probeFailures++
                unknownCount++
                AppLog.w(TAG, "Узел ${candidate.name}: ни страну, ни страницу Gemini определить не удалось")
                // Проверка не работает сразу у нескольких живых узлов — дальше бессмысленно.
                if (probeFailures >= MAX_PROBE_FAILURES) break
                TunnelState.scanProgress(checked, scanTotal, okCount)
                if (sweepAll) notifySweepProgress(checked, scanTotal, okCount, blockedCount, unknownCount)
                continue
            }
            probeFailures = 0
            when (state.status) {
                GeminiRegions.Status.OK -> {
                    okCount++
                    if (bestOk == null) {
                        bestOk = Triple(candidate.name, state.country, delay)
                        bestOkPageVerified = state.pageVerified
                    }
                    if (!sweepAll) {
                        // Узел найден — только теперь переключаем рабочий селектор.
                        if (clashApi.currentSelectedNode() != candidate.name) {
                            selectNodeInternal(candidate.name)
                        }
                        finishGeminiPick(candidate.name, state.country, delay, state.pageVerified)
                        return
                    }
                }
                GeminiRegions.Status.UNSUPPORTED -> {
                    blockedCount++
                    closedCountries.add(state.country ?: "?")
                    AppLog.i(TAG, "Узел ${candidate.name} не подходит для Gemini: ${state.country ?: "регион закрыт"}")
                }
                GeminiRegions.Status.UNKNOWN -> unknownCount++
            }
            TunnelState.scanProgress(checked, scanTotal, okCount)
            if (sweepAll) notifySweepProgress(checked, scanTotal, okCount, blockedCount, unknownCount)
        }

        // Нашли рабочие узлы — оставляем лучший из них (в полном проходе тоже).
        // Перед этим: VPN могли выключить, пока шла последняя проба — тосты не нужны.
        if (isCancelled()) return
        val best = bestOk
        if (best != null) {
            if (clashApi.currentSelectedNode() != best.first) selectNodeInternal(best.first)
            finishGeminiPick(best.first, best.second, best.third, pageVerified = bestOkPageVerified)
            if (sweepAll) {
                val message = "✅ Gemini работает: $okCount из $checked · 🚫 $blockedCount · ❔ $unknownCount"
                notifications.update(nodeStatusText(message))
                toast(message)
            }
            return
        }

        // Ничего не подошло: не переключаемся на заведомо закрытый регион —
        // текущее (возможно, рабочее) соединение важнее.
        reportGeminiFailure(
            aliveCount = toCheck.size,
            checked = checked,
            closedCountries = closedCountries,
            // Все попытки не дали результата — виновата проверка, а не узлы.
            probeBlocked = probeFailures >= MAX_PROBE_FAILURES || (checked > 0 && probeFailures == checked),
            nothingToCheck = false
        )
    }

    /** Прогресс полного прохода в шторке: видно, сколько серверов уже проверено. */
    private fun notifySweepProgress(checked: Int, total: Int, ok: Int, blocked: Int, unknown: Int) {
        // Остановленный VPN не должен получать строки «Проверяю Gemini: 3/40».
        if (isCancelled()) return
        notifications.update(
            "Проверяю Gemini: $checked/$total · ✅ $ok · 🚫 $blocked · ❔ $unknown"
        )
    }

    /** Запоминает выбранный узел и показывает страну в шторке. */
    private fun finishGeminiPick(node: String, country: String?, delay: Int, pageVerified: Boolean) {
        ignoredNodes.clear()
        // Рабочий узел найден — прежняя ошибка скана больше не актуальна.
        TunnelState.failure(null)
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(NodeSelection.KEY_LAST_NODE, node)
            .apply()
        showNodeStatus(node, country, delay, GeminiRegions.Status.OK, pageVerified)
        AppLog.i(TAG, "Выбран узел для Gemini: $node (${country ?: "?"}, страница: $pageVerified)")
        notifications.refreshPickerIfVisible()
    }

    /**
     * Понятный отчёт вместо бесконечного «ищу»: видно, что именно не так —
     * нет живых узлов, все в закрытых регионах или не работает сама проверка страны.
     */
    private fun reportGeminiFailure(
        aliveCount: Int,
        checked: Int,
        closedCountries: Set<String>,
        probeBlocked: Boolean,
        nothingToCheck: Boolean
    ) {
        val message = when {
            aliveCount == 0 && nothingToCheck -> {
                val known = GeminiRegions.UNSUPPORTED.joinToString(", ")
                "⚠️ Gemini: узлы только из закрытых регионов ($known) — нужна другая подписка"
            }
            aliveCount == 0 -> "⚠️ Gemini: нет живых узлов — проверьте подписку"
            probeBlocked -> {
                val reason = lastProbeError?.let { ": $it" } ?: ""
                "⚠️ Gemini: не удалось определить страну$reason. Если Gemini открывается — нажмите «GEMINI ЗДЕСЬ РАБОТАЕТ»"
            }
            closedCountries.isNotEmpty() -> {
                val list = closedCountries.take(4).joinToString(", ")
                "⚠️ Gemini: проверено $checked из $aliveCount — закрытые регионы: $list"
            }
            else -> "⚠️ Gemini: подходящий регион не найден (проверено $checked из $aliveCount)"
        }
        if (isRunning) notifications.update(nodeStatusText(message))
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
        AppLog.w(TAG, message)
        // Причина остаётся в снимке: ярлык Gemini показывает её в карточке, а не молчит.
        TunnelState.failure(message)
        notifications.refreshPickerIfVisible()
    }

    private fun formatNodeLabel(nodeTag: String, delay: Int): String {
        val code = GeminiRegions.codeOfTag(nodeTag)
        val country = if (code.isEmpty()) "🌍 $nodeTag" else GeminiRegions.label(code)
        val pingStr = if (delay > 0) " (${delay} ms)" else ""
        return "$country$pingStr"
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
    }

    private fun refreshCacheInBackground(cacheFile: File) {
        // Запоминаем подписки на момент старта докачки: если пользователь изменил их,
        // старая загрузка не должна перетереть только что сохранённый список.
        val urlsSnapshot = Prefs.getSubscriptionUrls(this)
        Thread {
            try {
                val result = SubscriptionParser.fetchAndBuildConfig(
                    urlsSnapshot.joinToString("\n"),
                    Prefs.FALLBACK_SUB_URLS,
                    clashSecret = Prefs.getClashSecret(this),
                    // Пароль локального прокси — отдельный, не секрет Clash API.
                    httpProxyPassword = Prefs.getLocalProxyPassword(this),
                    adBlockDns = isAdBlockDnsEnabled()
                )
                // VPN выключили или подписки поменяли, пока шла докачка — файл не трогаем.
                if (!isRunning || Prefs.getSubscriptionUrls(this) != urlsSnapshot) {
                    AppLog.i(TAG, "Фоновое обновление базы отменено: подписки или VPN изменились")
                    return@Thread
                }
                writeCacheAtomically(cacheFile, result.configJson)
                Prefs.setLastFetchTime(this, System.currentTimeMillis())
                Prefs.setLastNodeCount(this, result.nodeCount)
                // Стабильные теги: проверки оставшихся в подписке узлов не теряем.
                pruneCountryCacheKeepTrusted(result.nodeTags)
                AppLog.i(TAG, "Фоновое обновление базы успешно: ${result.nodeCount} узлов")
            } catch (e: Exception) {
                AppLog.w(TAG, "Фоновое обновление базы не удалось", e)
            }
        }.start()
    }

    /**
     * Пароль локального прокси (отдельный от секрета Clash API). Кэшируем: иначе
     * SharedPreferences читались бы на каждый запрос пробы (см. [fetchThroughLocalProxy]).
     */
    @Volatile
    private var localProxyPassword: String = ""

    /**
     * Включает Basic-авторизацию локального прокси.
     *
     * Глобальный `Authenticator` — только подстраховка: он один на процесс, срабатывает
     * после ответа 407 и его может перетереть другой код. Поэтому основной путь —
     * заголовок `Proxy-Authorization` на каждом запросе ([LocalProxyAuth]).
     */
    private fun installLocalProxyAuth() {
        localProxyPassword = Prefs.getLocalProxyPassword(this)
        try {
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    if (requestorType != Authenticator.RequestorType.PROXY) return null
                    return PasswordAuthentication(
                        SubscriptionParser.LOCAL_PROXY_USER,
                        localProxyPasswordValue().toCharArray()
                    )
                }
            })
        } catch (e: Exception) {
            AppLog.w(TAG, "Не удалось включить авторизацию локального прокси", e)
        }
    }

    /** Пароль для `Proxy-Authorization`; если кэш пуст — читаем prefs на месте. */
    private fun localProxyPasswordValue(): String {
        val cached = localProxyPassword
        if (cached.isNotEmpty()) return cached
        val fresh = Prefs.getLocalProxyPassword(this)
        localProxyPassword = fresh
        return fresh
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
        Thread {
            try {
                val node = nodeName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: clashApi.currentSelectedNode()
                if (node == null || node.isEmpty()) {
                    toast("Не удалось определить узел для чёрного списка")
                    return@Thread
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
        }.start()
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
        // уже выключенного туннеля и погасить прогресс будущего скана.
        scanGeneration.incrementAndGet()
        geminiScanActive = false
        // Снимок сбрасываем сразу: плитка, виджет и ярлык Gemini не должны показывать
        // страну и пинг уже выключенного туннеля.
        TunnelState.stopped()
        // Прерываем фоновые потоки до всех проверок: скан (scanThread), переключение сервера
        // (switchThread) и синхронизацию страны (countrySyncThread). Иначе после выключения VPN
        // они продолжали сетевые пробы, переключали узлы и показывали тосты «Проверяю регион».
        workers.cancelAll()
        if (!isRunning && boxService == null && !platformAdapter.hasTun()) {
            startedByMonitor = false
            requestTileAndWidget()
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
        isRunning = false
        startedByMonitor = false
        isReady = false
        unregisterSystemWatchers()
        platformAdapter.stopDefaultInterfaceMonitor()
        stopProMonitor()
        stopGeminiHealthWatch()
        if (!restart) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        requestTileAndWidget()

        // Забираем ресурсы под тем же замком, под которым их публикует запуск:
        // либо здесь уже лежит готовый boxService, либо запуск увидит, что устарел.
        val serviceToClose: BoxService?
        val tunToClose: ParcelFileDescriptor?
        synchronized(resourceLock) {
            serviceToClose = boxService
            boxService = null
            tunToClose = platformAdapter.detachTunLocked()
        }

        // Закрытие идёт в отдельном последовательном потоке: следующий запуск
        // дождётся его через lastCloseFuture и не займёт порты 9090/2080 дважды.
        submitCloseTask {
            try {
                serviceToClose?.close()
            } catch (e: Exception) {
                AppLog.e(TAG, "Ошибка остановки boxService", e)
            }
            try {
                tunToClose?.close()
            } catch (e: Exception) {
                AppLog.e(TAG, "Ошибка закрытия TUN", e)
            }
            if (lifecycle.isCurrent(stopToken)) {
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
            } else {
                // Туннель запустили заново: очередь перезапуска больше не актуальна,
                // иначе следующий ACTION_RESTART проигнорировался бы как «уже в очереди».
                restartPending = false
                AppLog.i(TAG, "Туннель запустили заново — сервис не останавливаем")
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
        Thread {
            try {
                val proxies = clashApi.fetchProxies() ?: run {
                    AppLog.w(TAG, "Избранное: Clash API недоступен")
                    return@Thread
                }
                val current = ClashApiClient.currentProxyNode(proxies)
                if (current.isEmpty()) {
                    AppLog.w(TAG, "Избранное: текущий узел не определён")
                    return@Thread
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
        }.start()
    }

    @Volatile private var proMonitorActive = false
    private var proMonitorThread: Thread? = null

    private fun isAdBlockDnsEnabled(): Boolean =
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_ADBLOCK_DNS, false)

    /** Split Tunneling: exclude — весь телефон, кроме отмеченных приложений. */
    private fun isExcludeSplitMode(): Boolean = SplitMode.isExclude(Prefs.getSplitMode(this))

    /**
     * Подменяет DNS-сервер в готовом конфиге, не изменяя файл кэша:
     * иначе фоновая докачка конфига возвращала бы обычный DNS и AdGuard «отключался» сам.
     *
     * Разбор идёт через [ConfigDnsPatcher]: строковая замена адреса попадала в любые
     * совпадения (`remark`, `sni`, `path`) и делала конфиг невалидным — sing-box
     * отвергал его целиком, и VPN не запускался.
     */
    private fun patchDnsForAdBlock(configJson: String): String =
        ConfigDnsPatcher.patch(
            configJson = configJson,
            defaultDns = SubscriptionParser.DEFAULT_DNS_ADDRESS,
            adBlockDns = SubscriptionParser.ADGUARD_DNS_ADDRESS,
            adBlock = isAdBlockDnsEnabled()
        )

    @Volatile
    private var geminiHealthActive = false
    private var geminiHealthThread: Thread? = null

    /**
     * Фоновая перепроверка активного узла: раз в 10 минут открываем страницу Gemini через
     * туннель. Если Google начал отдавать заглушку «регион недоступен» (сервер деградировал
     * или сменил выходной IP), запускаем поиск другого узла — пользователь не увидит эту
     * надпись в самом Gemini.
     */
    private fun startGeminiHealthWatch() {
        stopGeminiHealthWatch()
        geminiHealthActive = true
        geminiHealthThread = Thread {
            while (geminiHealthActive && isRunning) {
                var waited = 0L
                while (geminiHealthActive && isRunning && waited < GEMINI_HEALTH_INTERVAL_MS) {
                    try {
                        Thread.sleep(HEALTH_TICK_MS)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                    waited += HEALTH_TICK_MS
                }
                if (!geminiHealthActive || !isRunning) break
                // Полный проход и так проверяет всё — не мешаем ему.
                // Закреплённый узел тоже не трогаем: его выбрал пользователь.
                if (geminiScanActive || isPinMode()) continue
                val node = clashApi.currentSelectedNode() ?: continue
                if (NodeCountryCache.isTrusted(loadCountryCache()[node], System.currentTimeMillis())) continue
                // Health-watch спрашивает страницу через probe-селектор: рабочий узел не трогаем.
                selectProbeNodeInternal(node)
                if (fetchGeminiVerdict(GeminiProbe.PAGE_URL) != GeminiProbe.Verdict.BLOCKED) continue
                AppLog.w(TAG, "Страница Gemini перестала открываться через $node — ищем другой сервер")
                rememberNodeState(node, null, GeminiProbe.Verdict.BLOCKED, GeminiRegions.Status.UNSUPPORTED)
                verifyGeminiAsync(force = true)
            }
        }
        geminiHealthThread?.start()
    }

    private fun stopGeminiHealthWatch() {
        geminiHealthActive = false
        geminiHealthThread?.interrupt()
        geminiHealthThread = null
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
            var failCount = 0
            var tick = 0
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

                // В простое пинг реже: не будим радиомодуль каждые 15 секунд.
                val hasTraffic = lastRxRate > 0L || lastTxRate > 0L
                val pingEveryTicks = if (hasTraffic) 5 else 20
                tick++
                // Во время скана Gemini узел переключается сам: пинг через «proxy»
                // давал бы ложные провалы и лишние автопереключения.
                if (geminiScanActive) {
                    failCount = 0
                } else if (tick % pingEveryTicks == 0 && screenOn) {
                    val delay = clashApi.measureDelay("proxy", timeoutMs = 3_000)
                    if (delay > 0) {
                        lastPingMs = delay
                        failCount = 0
                    } else {
                        failCount++
                    }

                    if (failCount >= 2) {
                        failCount = 0
                        lastPingMs = -1
                        if (platformAdapter.hasPhysicalInternet()) {
                            // Переключение — на Main Thread: так оно не гоняется
                            // с ACTION_SWITCH_SERVER из шторки и виджета.
                            mainHandler.post { switchToNextServer(manual = false) }
                        } else {
                            // Сеть только что переключилась (Wi-Fi ↔ 4G): сервер не виноват,
                            // после восстановления связи пинги сами пойдут снова.
                            AppLog.i(
                                TAG,
                                "Нет активной физической сети — переключение сервера пропущено"
                            )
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


