package com.example.googleautotunnel

import android.content.Context

import org.json.JSONObject
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Слот пробы: свой `probe`-селектор и свой локальный HTTP-порт.
 *
 * sing-box держит [SubscriptionParser.PROBE_SLOT_COUNT] независимых пар
 * «selector + `http`-вход», поэтому пробы на разных слотах не мешают друг другу:
 * переключение узла в одном селекторе не сбивает запрос, уже ушедший через другой.
 */
data class ProbeSlot(val outboundTag: String, val proxyPort: Int)

/**
 * Слот `0`: `probe` + `http-in` на [SubscriptionParser.LOCAL_PROXY_PORT].
 *
 * Им пользуются одиночные операции ([GeminiScanner.afterNodeChangeAsync],
 * [GeminiScanner.trustNodeAsync], health-watch) и докачка подписок: этих портов
 * и тегов хватало и до появления параллельного скана.
 */
val DEFAULT_PROBE_SLOT = ProbeSlot(
    SubscriptionParser.PROBE_OUTBOUND_TAG,
    SubscriptionParser.LOCAL_PROXY_PORT
)

/**
 * Проверка доступности Gemini через отдельный `probe`-селектор и локальный HTTP-прокси
 * (`127.0.0.1:2080`), кэш стран узлов и фоновый health-watch активного узла.
 *
 * Рабочий селектор `proxy` во время скана не трогается — трафик пользователя не рвётся.
 * Чистая логика разбора кандидатов, сводки и текстов ошибок вынесена в companion object
 * и покрыта JVM-тестами ([GeminiScannerTest]).
 */
class GeminiScanner(
    private val context: Context,
    private val clashApi: ClashApiClient,
    private val workers: BackgroundWorkers,
    private val isRunning: () -> Boolean,
    private val isCancelled: () -> Boolean,
    private val isPinMode: () -> Boolean,
    private val nodeStatusText: (String) -> String,
    private val formatNodeLabel: (nodeTag: String, delay: Int) -> String,
    private val loadBlacklisted: () -> Set<String>,
    /** Переключение рабочего селектора; `false` — Clash API узел не принял. */
    private val selectNode: (String) -> Boolean,
    private val clearIgnoredNodes: () -> Unit,
    private val saveLastNode: (String) -> Unit,
    private val updateNotification: (String) -> Unit,
    /** Установившийся статус узла: без пинга и без служебного префикса (см. showNodeStatus). */
    private val onNodeStatusUpdated: (String) -> Unit,
    private val refreshPickerIfVisible: () -> Unit,
    private val requestTileAndWidget: () -> Unit,
    private val toast: (String) -> Unit,
    private val delayTimeoutMs: Int,
    private val delayParallelism: Int
) {

    /**
     * Результат проверки узла.
     *
     * @param error причина, по которой страну/страницу определить не удалось. Поле
     *   локальное для конкретной пробы: общий `lastProbeError` на весь сканер давал
     *   гонку — фоновый health-watch и `afterNodeThread` перезаписывали ошибку ручного
     *   скана, и в отчёте оказывалась причина от совсем другого узла.
     */
    data class NodeState(
        val country: String?,
        val status: GeminiRegions.Status,
        val pageVerified: Boolean,
        val trusted: Boolean,
        val determined: Boolean,
        val error: String? = null
    )

    /** Ответ локального прокси: тело либо причина отказа. */
    private data class ProxyFetch(val body: String?, val error: String?)

    /** Вердикт страницы и причина, по которой его не удалось получить. */
    private data class PageProbe(val verdict: GeminiProbe.Verdict, val error: String?)

    /** Страна выхода и причина, по которой её не удалось определить. */
    private data class CountryProbe(val country: String?, val error: String?)

    /**
     * Лучший найденный узел.
     *
     * @param index позиция в списке проверяемых узлов: список отсортирован по задержке,
     *   поэтому минимальный индекс — самый быстрый рабочий сервер. В параллельном скане
     *   так сравниваются результаты разных воркеров.
     */
    private data class BestNode(
        val index: Int,
        val name: String,
        val country: String?,
        val delay: Int,
        val pageVerified: Boolean
    )

    companion object {
        private const val TAG = "GeminiScanner"
        private const val WORKER_SCAN = "scanThread"
        private const val WORKER_AFTER_NODE = "afterNodeThread"
        private const val WORKER_TRUST = "trustNodeThread"
        private const val WORKER_HEALTH = "geminiHealthThread"

        private const val MAX_GEMINI_PROBES = 20
        private const val GEMINI_SCAN_BUDGET_MS = 90_000L
        private const val GEMINI_AUTO_RESCAN_MS = 2 * 60 * 1000L
        private const val GEMINI_SWEEP_BUDGET_MS = 180_000L
        private const val MAX_GEMINI_SWEEP = 40
        private const val GEMINI_HEALTH_INTERVAL_MS = 10 * 60 * 1000L
        private const val HEALTH_TICK_MS = 5_000L

        /**
         * Сколько подряд идущих неудачных проб допустимо в обычном скане до первого
         * рабочего узла. 8, а не 3: в бесплатных подписках первые узлы часто мёртвые,
         * и скан обрывался, не дойдя до живых. Полный проход (`sweepAll`) этот порог
         * не использует вовсе — он ограничен бюджетом и лимитом серверов.
         */
        private const val MAX_PROBE_FAILURES = 8
        private const val SINGLE_PROBE_BUDGET_MS = 20_000L
        private const val COUNTRY_PROBE_TIMEOUT_MS = 6_000
        private const val PAGE_PROBE_TIMEOUT_MS = 7_000
        private const val PROBE_RETRY_DELAY_MS = 800L

        /** Даём sing-box время применить `selectProxy`, прежде чем идти в сеть. */
        private const val PROBE_WARMUP_DELAY_MS = 80L
        private const val MAX_DELAY_CHECKS = 40
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"

        /** Имя потоков параллельного скана: видно в трейсах и логах. */
        private const val PROBE_POOL_THREAD_NAME = "gemini-probe"

        /** Шаг ожидания пула: между шагами проверяем отмену и бюджет скана. */
        private const val PROBE_POOL_WAIT_STEP_MS = 200L

        /**
         * Сколько ждём остановки пула после `shutdownNow()`: сетевой запрос внутри
         * пробы может висеть до таймаута, но «Стоп скан» не должен ждать его целиком.
         */
        private const val PROBE_POOL_SHUTDOWN_WAIT_MS = 1_500L

        /**
         * Какие `probe`-слоты реально есть в Clash API.
         *
         * Проверка по тегам, а не по числу из константы: если VPN поднят со старым
         * кэшем конфига, в нём живёт только один `probe` и один `http-in`. Список из
         * одного слота не даёт сканеру стучаться в закрытые порты `2081..2083`.
         * Пустой список — в конфиге probe-групп нет вовсе (например, Smart DNS).
         */
        fun availableProbeSlots(proxies: JSONObject): List<ProbeSlot> {
            val slots = ArrayList<ProbeSlot>(SubscriptionParser.PROBE_SLOT_COUNT)
            for (index in 0 until SubscriptionParser.PROBE_SLOT_COUNT) {
                val tag = SubscriptionParser.probeOutboundTag(index)
                if (proxies.has(tag)) {
                    slots.add(ProbeSlot(tag, SubscriptionParser.probeProxyPort(index)))
                }
            }
            return slots
        }

        /** Узлы из Clash API вместе с известной (кэш) страной выхода. */
        fun buildCandidates(
            proxies: JSONObject,
            cache: Map<String, NodeCountryCache.Entry>,
            now: Long
        ): List<GeminiRegionPicker.Candidate> {
            val group = proxies.optJSONObject("proxy") ?: return emptyList()
            val all = group.optJSONArray("all") ?: return emptyList()
            val current = ClashApiClient.currentProxyNode(proxies)
            val result = ArrayList<GeminiRegionPicker.Candidate>(all.length())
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

        /** Короткая сводка проверок для строки уведомления: «✅ 5/40 · 🚫 3». */
        fun formatVerificationSummary(
            cache: Map<String, NodeCountryCache.Entry>,
            now: Long
        ): String {
            if (cache.isEmpty()) return ""
            var ok = 0
            var blocked = 0
            for (entry in cache.values) {
                when (NodeCountryCache.status(entry, now)) {
                    GeminiRegions.Status.OK -> ok++
                    GeminiRegions.Status.UNSUPPORTED -> blocked++
                    GeminiRegions.Status.UNKNOWN -> Unit
                }
            }
            val parts = mutableListOf("✅ $ok/${cache.size}")
            if (blocked > 0) parts.add("🚫 $blocked")
            return parts.joinToString(" · ")
        }

        /** Человеческая причина сетевой ошибки при пробе страны. */
        fun describeProbeError(e: Exception, url: String): String {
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

        /** Текст отчёта, когда скан не нашёл подходящий сервер. */
        fun formatFailureMessage(
            aliveCount: Int,
            checked: Int,
            closedCountries: Set<String>,
            probeBlocked: Boolean,
            nothingToCheck: Boolean,
            lastProbeError: String?
        ): String = when {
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
    }

    private val countryCacheLock = Any()
    private val scanGeneration = AtomicInteger(0)
    private val healthGeneration = AtomicInteger(0)

    @Volatile
    private var geminiScanActive = false

    @Volatile
    private var lastAutoGeminiScanAt = 0L

    @Volatile
    private var localProxyPassword: String = ""

    val isScanActive: Boolean
        get() = geminiScanActive

    /** Вызывается при остановке туннеля: сбрасывает поколения скана и health-watch. */
    fun onTunnelStopped() {
        scanGeneration.incrementAndGet()
        geminiScanActive = false
        stopHealthWatch()
    }

    /**
     * Кэширует пароль локального прокси (`http-in`).
     *
     * Глобальный `Authenticator.setDefault` больше не нужен: все запросы к
     * `127.0.0.1:2080` идут через [LocalProxyHttpClient], который ставит
     * `Proxy-Authorization` в первом же пакете. Глобальный `Authenticator` лишь
     * подменял поведение чужих `HttpURLConnection` во всём процессе.
     */
    fun installLocalProxyAuth() {
        localProxyPassword = Prefs.getLocalProxyPassword(context)
    }

    /**
     * Страховка: проба не должна уйти в сеть без пароля `http-in` (иначе гарантированный
     * `HTTP 407`). Сервис вызывает [installLocalProxyAuth] до первых проб, здесь — только
     * дешёвая проверка, что пароль уже прочитан.
     */
    private fun ensureLocalProxyAuth() {
        if (localProxyPassword.isEmpty()) installLocalProxyAuth()
    }

    fun loadCountryCache(): MutableMap<String, NodeCountryCache.Entry> =
        NodeCountryCache.parse(
            context.getSharedPreferences(TunnelVpnService.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
        )

    /** После пересборки конфига оставляем проверки оставшихся в подписке узлов и доверенные. */
    fun pruneCountryCacheKeepTrusted(nodeTags: Collection<String>? = null) {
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

    /** Проверка текущего узла после переключения; при блокировке — автопоиск рабочего. */
    fun afterNodeChangeAsync(delayHint: Int = 0) {
        if (isCancelled()) return
        ensureLocalProxyAuth()
        workers.start(WORKER_AFTER_NODE) {
            val node = clashApi.currentSelectedNode() ?: return@start
            val deadline = System.currentTimeMillis() + SINGLE_PROBE_BUDGET_MS
            val state = probeNodeState(node, deadline)
            if (isCancelled()) return@start
            showNodeStatus(node, state.country, delayHint, state.status, state.pageVerified)
            if (!isPinMode() && !state.trusted && state.status == GeminiRegions.Status.UNSUPPORTED) {
                verifyGeminiAsync(force = false)
            }
        }
    }

    /** «✅ Gemini здесь работает»: узел помечается доверенным на 30 дней. */
    fun trustNodeAsync(nodeName: String?) {
        workers.start(WORKER_TRUST) {
            val requested = nodeName?.takeIf { it.isNotEmpty() }
            val node = requested ?: clashApi.currentSelectedNode()
            if (node == null) {
                toast("Не удалось определить текущий узел")
                return@start
            }
            if (requested != null) {
                if (!selectNode(requested)) {
                    // Clash API узел не принял: «доверять» несуществующий выбор нельзя.
                    AppLog.w(TAG, "Не удалось выбрать узел $requested для доверия")
                    toast("Не удалось переключиться на выбранный узел")
                    return@start
                }
                if (isCancelled()) return@start
            }
            selectProbeNodeInternal(node)
            if (isCancelled()) return@start
            val country = probeExitCountry(System.currentTimeMillis() + SINGLE_PROBE_BUDGET_MS).country
            if (isCancelled()) return@start
            synchronized(countryCacheLock) {
                val entries = loadCountryCache()
                NodeCountryCache.markTrusted(entries, node, country, System.currentTimeMillis())
                saveCountryCache(entries)
            }
            saveLastNode(node)
            showNodeStatus(node, country, 0, GeminiRegions.Status.OK, pageVerified = true)
            AppLog.i(TAG, "Узел помечен доверенным: $node (${country ?: "?"})")
            toast("Сервер доверенный: Gemini здесь работает (30 дней)")
        }
    }

    fun verifyGeminiAsync(force: Boolean, sweepAll: Boolean = false) {
        if (geminiScanActive) {
            if (force) toast("Проверка уже идёт")
            return
        }
        ensureLocalProxyAuth()
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoGeminiScanAt < GEMINI_AUTO_RESCAN_MS) return
        lastAutoGeminiScanAt = now
        val scanToken = scanGeneration.incrementAndGet()
        geminiScanActive = true
        TunnelState.scanStarted()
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

    fun cancelGeminiScan() {
        if (!geminiScanActive) {
            toast("Проверка Gemini не запущена")
            return
        }
        scanGeneration.incrementAndGet()
        workers.cancel(WORKER_SCAN)
        geminiScanActive = false
        TunnelState.scanFinished()
        if (isRunning()) {
            updateNotification(nodeStatusText("Проверка Gemini остановлена"))
        }
        toast("Проверка Gemini остановлена")
    }

    /** Фоновая перепроверка активного узла раз в 10 минут через `probe`-селектор. */
    fun startHealthWatch() {
        ensureLocalProxyAuth()
        val token = healthGeneration.incrementAndGet()
        workers.start(WORKER_HEALTH) {
            while (healthGeneration.get() == token && !isCancelled()) {
                var waited = 0L
                while (healthGeneration.get() == token && !isCancelled() &&
                    waited < GEMINI_HEALTH_INTERVAL_MS
                ) {
                    try {
                        Thread.sleep(HEALTH_TICK_MS)
                    } catch (_: InterruptedException) {
                        return@start
                    }
                    waited += HEALTH_TICK_MS
                }
                if (healthGeneration.get() != token || isCancelled()) break
                if (geminiScanActive || isPinMode()) continue
                val node = clashApi.currentSelectedNode() ?: continue
                if (NodeCountryCache.isTrusted(loadCountryCache()[node], System.currentTimeMillis())) {
                    continue
                }
                selectProbeNodeInternal(node)
                if (healthGeneration.get() != token || isCancelled()) break
                val page = fetchGeminiVerdict(GeminiProbe.PAGE_URL)
                if (page.verdict != GeminiProbe.Verdict.BLOCKED) continue
                AppLog.w(TAG, "Страница Gemini перестала открываться через $node — ищем другой сервер")
                rememberNodeState(node, null, GeminiProbe.Verdict.BLOCKED, GeminiRegions.Status.UNSUPPORTED)
                verifyGeminiAsync(force = true)
            }
        }
    }

    fun stopHealthWatch() {
        healthGeneration.incrementAndGet()
        workers.cancel(WORKER_HEALTH)
    }

    // --- Внутренняя логика проб, скана и кэша ---

    private fun saveCountryCache(entries: Map<String, NodeCountryCache.Entry>) {
        context.getSharedPreferences(TunnelVpnService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(
                TunnelVpnService.KEY_NODE_COUNTRY_CACHE,
                NodeCountryCache.serialize(entries, System.currentTimeMillis())
            )
            .apply()
        TunnelState.notifyCacheUpdated()
    }

    private fun localProxyPasswordValue(): String {
        val cached = localProxyPassword
        if (cached.isNotEmpty()) return cached
        val fresh = Prefs.getLocalProxyPassword(context)
        localProxyPassword = fresh
        return fresh
    }

    /**
     * Переключает узел в `probe`-селекторе слота [slot].
     *
     * Слот приходит снаружи: параллельный скан держит за каждым воркером свой селектор,
     * одиночные операции пользуются [DEFAULT_PROBE_SLOT].
     */
    private fun selectProbeNodeInternal(node: String, slot: ProbeSlot = DEFAULT_PROBE_SLOT) {
        if (isCancelled()) return
        clashApi.selectProxy(slot.outboundTag, node)
        try {
            Thread.sleep(PROBE_WARMUP_DELAY_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun fetchThroughLocalProxy(
        url: String,
        timeoutMs: Int = COUNTRY_PROBE_TIMEOUT_MS,
        slot: ProbeSlot = DEFAULT_PROBE_SLOT
    ): ProxyFetch {
        return try {
            val response = LocalProxyHttpClient.get(
                url = url,
                proxyPort = slot.proxyPort,
                proxyPassword = localProxyPasswordValue(),
                timeoutMs = timeoutMs,
                headers = mapOf("User-Agent" to "GoogleAutoTunnel"),
                followRedirects = true
            )
            when (response.statusCode) {
                in 200..299 -> ProxyFetch(response.body, null)
                else -> {
                    val error = when (response.statusCode) {
                        407 -> "локальный прокси требует авторизацию (HTTP 407)"
                        else -> "HTTP ${response.statusCode} ($url)"
                    }
                    AppLog.w(TAG, "Запрос через $url: $error")
                    ProxyFetch(null, error)
                }
            }
        } catch (e: Exception) {
            val error = describeProxyError(e, url)
            AppLog.w(TAG, "Запрос через $url не удался: $error")
            ProxyFetch(null, error)
        }
    }

    /**
     * @param fastOnly один быстрый запрос к основному API. Обычный скан уже получил
     *   `OK` от страницы Gemini: перебирать шесть гео-URL ради подписи страны
     *   бессмысленно, пользователь ждёт рабочий узел.
     * @return страна выхода и причина, по которой её не удалось определить
     */
    private fun probeExitCountry(
        deadlineMs: Long = 0L,
        fastOnly: Boolean = false,
        slot: ProbeSlot = DEFAULT_PROBE_SLOT
    ): CountryProbe {
        val urls = if (fastOnly) {
            listOf(GeminiRegions.COUNTRY_API_URL)
        } else {
            listOf(GeminiRegions.COUNTRY_API_URL) + GeminiRegions.FALLBACK_PROBE_URLS
        }
        var error: String? = null
        for ((index, url) in urls.withIndex()) {
            if (isCancelled()) return CountryProbe(null, error)
            val now = System.currentTimeMillis()
            if (!ProbeBudget.canProbe(deadlineMs, now)) {
                error = "закончилось время проверки региона"
                break
            }
            if (index >= ProbeBudget.maxUrls(deadlineMs, now, urls.size)) break
            val attempts = if (fastOnly) 1 else ProbeBudget.attempts(deadlineMs, now)
            for (attempt in 1..attempts) {
                if (isCancelled()) return CountryProbe(null, error)
                val fetched = fetchThroughLocalProxy(url, slot = slot)
                if (fetched.error != null) error = fetched.error
                val body = fetched.body
                if (body != null) {
                    val code = GeminiRegions.parseProbeResponse(url, body)
                    if (code != null) return CountryProbe(code, null)
                    error = "непонятный ответ $url"
                }
                if (attempt < attempts) {
                    try {
                        Thread.sleep(PROBE_RETRY_DELAY_MS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return CountryProbe(null, error)
                    }
                }
            }
        }
        return CountryProbe(null, error)
    }

    /**
     * @param fastReturnOnPageOk обычный скан: страница Gemini уже открылась, поэтому
     *   страну берём из кэша/тега или одним быстрым гео-запросом — иначе пользователь
     *   ждал бы до 6 секунд перебора шести гео-URL, уже имея рабочий узел
     */
    private fun probeNodeState(
        node: String,
        deadlineMs: Long = 0L,
        fastReturnOnPageOk: Boolean = false,
        slot: ProbeSlot = DEFAULT_PROBE_SLOT
    ): NodeState {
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

        selectProbeNodeInternal(node, slot)
        if (isCancelled()) return cancelledNodeState()

        // Ошибка хранится локально: общий `lastProbeError` перезаписывался фоновыми
        // пробами и подменял причину в отчёте о ручном скане.
        var error: String? = null
        var verdict = GeminiProbe.Verdict.UNKNOWN
        if (ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())) {
            val page = fetchGeminiVerdict(GeminiProbe.PAGE_URL, slot)
            verdict = page.verdict
            error = page.error
            if (verdict == GeminiProbe.Verdict.UNKNOWN &&
                ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())
            ) {
                for (url in GeminiProbe.SECONDARY_URLS) {
                    if (isCancelled()) return cancelledNodeState()
                    val secondary = fetchGeminiVerdict(url, slot)
                    verdict = secondary.verdict
                    if (secondary.error != null) error = secondary.error
                    if (verdict != GeminiProbe.Verdict.UNKNOWN) break
                }
            }
        }

        if (isCancelled()) return cancelledNodeState()

        val countryProbe = when {
            verdict == GeminiProbe.Verdict.BLOCKED -> CountryProbe(null, null)
            fastReturnOnPageOk && verdict == GeminiProbe.Verdict.OK -> {
                // Страна из кэша или из тега узла — без сети; иначе один быстрый запрос.
                val known = cached?.country ?: GeminiRegions.codeOfTag(node).ifEmpty { null }
                if (known != null) {
                    CountryProbe(known, null)
                } else {
                    probeExitCountry(deadlineMs, fastOnly = true, slot = slot)
                }
            }
            ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis()) ->
                probeExitCountry(deadlineMs, slot = slot)
            else -> CountryProbe(null, null)
        }
        if (isCancelled()) return cancelledNodeState()
        val country = countryProbe.country
        // Ошибку страницы показываем первой: она объясняет вердикт, гео — лишь резерв.
        if (error == null) error = countryProbe.error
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
            determined = country != null || verdict != GeminiProbe.Verdict.UNKNOWN,
            error = error
        )
    }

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
                pageBlocked = verdict == GeminiProbe.Verdict.BLOCKED
            )
            saveCountryCache(entries)
        }
        AppLog.i(TAG, "Узел $node: страна=${country ?: "?"}, страница=$verdict, статус=$status")
    }

    private fun fetchGeminiVerdict(url: String, slot: ProbeSlot = DEFAULT_PROBE_SLOT): PageProbe {
        return try {
            val response = LocalProxyHttpClient.get(
                url = url,
                proxyPort = slot.proxyPort,
                proxyPassword = localProxyPasswordValue(),
                timeoutMs = PAGE_PROBE_TIMEOUT_MS,
                headers = mapOf(
                    "User-Agent" to BROWSER_USER_AGENT,
                    "Accept-Language" to "en-US,en;q=0.9",
                    "Accept" to "text/html,application/xhtml+xml"
                ),
                // Редирект региона должен дойти до GeminiProbe.verdict целиком.
                followRedirects = false
            )
            val code = response.statusCode
            val location = response.location
            val body = if (code in 200..299) response.body else ""
            val verdict = GeminiProbe.verdict(code, location, body)
            val redirect = if (location.isNullOrBlank()) "" else " → $location"
            if (code in 200..399) {
                AppLog.i(TAG, "Gemini-страница $url: HTTP $code$redirect = $verdict")
                PageProbe(verdict, null)
            } else {
                // 403/429/5xx раньше терялись: узел оставался «непроверенным» без причины.
                val error = "Gemini HTTP $code"
                AppLog.w(TAG, "Gemini-страница $url: HTTP $code$redirect = $verdict ($error)")
                PageProbe(verdict, error)
            }
        } catch (e: Exception) {
            val error = describeProxyError(e, url)
            AppLog.w(TAG, "Проверка Gemini через $url не удалась: $error")
            PageProbe(GeminiProbe.Verdict.UNKNOWN, error)
        }
    }

    /**
     * Причина ошибки пробы через локальный прокси: `407` называется прямо, чтобы в
     * отчёте не было «unexpected end of stream» вместо понятной подсказки про пароль.
     */
    private fun describeProxyError(e: Exception, url: String): String {
        val message = e.message.orEmpty()
        if (message.contains("407")) return "HTTP 407 (прокси-авторизация)"
        return describeProbeError(e, url)
    }

    private fun showNodeStatus(
        node: String,
        country: String?,
        delay: Int,
        status: GeminiRegions.Status,
        pageVerified: Boolean = false
    ) {
        if (!isRunning()) return
        // Пинг уходит в TunnelState.nodeChanged и печатается ровно один раз —
        // в строке уведомления его больше не дублируем (раньше было «(64 мс)» и «64 мс»).
        TunnelState.nodeChanged(
            node = node,
            country = country,
            geminiStatus = status,
            pageVerified = pageVerified,
            delayMs = delay
        )
        requestTileAndWidget()
        val label = if (country != null) GeminiRegions.label(country) else formatNodeLabel(node, 0)
        val summary = formatVerificationSummary(loadCountryCache(), System.currentTimeMillis())
        val suffix = if (summary.isEmpty()) "" else " · $summary"
        val text = when (status) {
            GeminiRegions.Status.OK -> "✅ Gemini · $label$suffix"
            GeminiRegions.Status.UNSUPPORTED -> "🚫 Gemini недоступен · $label$suffix"
            GeminiRegions.Status.UNKNOWN -> "❔ Регион не проверен · $label$suffix"
        }
        onNodeStatusUpdated(nodeStatusText(text))
    }

    private fun runGeminiScan(sweepAll: Boolean) {
        if (isCancelled()) return
        val startedAt = System.currentTimeMillis()
        val deadlineMs = startedAt +
            (if (sweepAll) GEMINI_SWEEP_BUDGET_MS else GEMINI_SCAN_BUDGET_MS)
        val proxies = clashApi.fetchProxies() ?: return
        val cache = loadCountryCache()
        val now = System.currentTimeMillis()
        val blacklisted = loadBlacklisted()

        val currentNode = clashApi.currentSelectedNode()
        if (!sweepAll && currentNode != null && currentNode !in blacklisted &&
            NodeCountryCache.isTrusted(cache[currentNode], now)
        ) {
            showNodeStatus(
                currentNode,
                cache[currentNode]?.country,
                0,
                GeminiRegions.Status.OK,
                pageVerified = true
            )
            return
        }

        val candidates = buildCandidates(proxies, cache, now).filter { it.name !in blacklisted }
        if (candidates.isEmpty()) {
            updateNotification(
                nodeStatusText(
                    if (blacklisted.isEmpty()) "⚠️ Gemini: список серверов пуст"
                    else "⚠️ Gemini: все серверы в чёрном списке (🙈)"
                )
            )
            return
        }

        val ordered = GeminiRegionPicker.order(candidates)
        if (!sweepAll) {
            ordered.firstOrNull { it.status == GeminiRegions.Status.OK }
                ?.let { known ->
                    val entry = cache[known.name]
                    if (known.current || selectNode(known.name)) {
                        finishGeminiPick(
                            node = known.name,
                            country = entry?.country,
                            delay = known.delay,
                            pageVerified = entry?.pageOk == true || entry?.trusted == true
                        )
                        return
                    }
                    // Clash API узел не принял: не выдаём его за выбранный, проверяем дальше.
                    AppLog.w(TAG, "Не удалось выбрать узел ${known.name} из кэша — продолжаем скан")
                }
        }

        val toScan = if (sweepAll) {
            ordered
        } else {
            ordered.filter { it.status == GeminiRegions.Status.UNKNOWN }
        }
        if (toScan.isEmpty()) {
            reportGeminiFailure(0, 0, emptySet(), probeBlocked = false, nothingToCheck = true)
            return
        }

        updateNotification(
            if (sweepAll) "Проверяю Gemini на всех серверах..." else "Проверяю регион для Gemini..."
        )
        val delayBudgetMs = ((deadlineMs - System.currentTimeMillis()) / 2).coerceIn(5_000L, 90_000L)
        val delays = clashApi.measureDelays(
            nodes = toScan.take(MAX_DELAY_CHECKS).map { it.name },
            timeoutMs = delayTimeoutMs,
            maxWaitMs = delayBudgetMs,
            parallelism = delayParallelism,
            isCancelled = isCancelled
        )
        val alive = toScan
            .mapNotNull { candidate ->
                val measured = delays[candidate.name] ?: -1
                if (measured > 0) candidate to measured else null
            }
            .sortedBy { it.second }
        // «Выгоревшая» бесплатная подписка: в большом списке почти нет живых узлов.
        // Проверяем до скана (это дешевле) и обновляем базу в фоне через работающий
        // туннель. Известные ✅ узлы тоже считаем живыми, чтобы не обновлять зря.
        if (alive.isNotEmpty()) {
            val aliveNames = candidates
                .filter { it.status == GeminiRegions.Status.OK }
                .mapTo(HashSet()) { it.name }
            for ((candidate, _) in alive) aliveNames.add(candidate.name)
            SubscriptionAutoRefresh.maybeRefresh(context, candidates.size, aliveNames.size, toast)
        }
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
        val scanTotal = minOf(toCheck.size, probeLimit)
        TunnelState.scanStarted(scanTotal)

        // Обычный скан не должен «сдаться» после нескольких мёртвых узлов подряд.
        // Полный проход (`sweepAll`) не обрывается вовсе: его ограничивают бюджет
        // GEMINI_SWEEP_BUDGET_MS и лимит MAX_GEMINI_SWEEP, иначе часть живых серверов
        // осталась бы непроверенной.
        val failureLimit = if (sweepAll) Int.MAX_VALUE else MAX_PROBE_FAILURES

        // Слоты берём из живого Clash API: старый конфиг с одним `probe` даёт один слот,
        // и скан не будет стучаться в закрытые порты 2081..2083.
        val slots = availableProbeSlots(proxies).ifEmpty { listOf(DEFAULT_PROBE_SLOT) }
        if (slots.size > 1 && scanTotal > 1) {
            // Несколько узлов проверяются одновременно, каждый через свой probe-селектор.
            scanNodesInParallel(
                workItems = toCheck.take(scanTotal),
                scanTotal = scanTotal,
                probeLimit = probeLimit,
                deadlineMs = deadlineMs,
                sweepAll = sweepAll,
                failureLimit = failureLimit,
                slots = slots
            )
            return
        }

        // Один доступный слот (старый кэш конфига) или один узел: пул не нужен.
        val slot = slots.first()
        val closedCountries = linkedSetOf<String>()
        var probeFailures = 0
        var checked = 0
        var okCount = 0
        var blockedCount = 0
        var unknownCount = 0
        var best: BestNode? = null
        // Причина последней неудачи — локальная переменная скана: общий lastProbeError
        // перезаписывался health-watch и подменял текст отчёта.
        var lastError: String? = null

        for ((itemIndex, item) in toCheck.withIndex()) {
            val (candidate, delay) = item
            if (isCancelled()) return
            if (checked >= probeLimit) break
            if (!ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())) break

            checked++
            // Обычный скан: страница уже открылась — не тратим время на перебор гео-URL.
            val state = probeNodeState(
                candidate.name,
                deadlineMs,
                fastReturnOnPageOk = !sweepAll,
                slot = slot
            )
            if (isCancelled()) return
            if (!state.determined) {
                probeFailures++
                unknownCount++
                lastError = state.error ?: lastError
                AppLog.w(
                    TAG,
                    "Узел ${candidate.name}: ни страну, ни страницу Gemini определить не удалось" +
                        (state.error?.let { " ($it)" } ?: "")
                )
                if (probeFailures >= failureLimit) break
                TunnelState.scanProgress(checked, scanTotal, okCount)
                if (sweepAll) notifySweepProgress(checked, scanTotal, okCount, blockedCount, unknownCount)
                continue
            }
            probeFailures = 0
            when (state.status) {
                GeminiRegions.Status.OK -> {
                    okCount++
                    if (best == null) {
                        best = BestNode(
                            index = itemIndex,
                            name = candidate.name,
                            country = state.country,
                            delay = delay,
                            pageVerified = state.pageVerified
                        )
                    }
                    if (!sweepAll) {
                        if (clashApi.currentSelectedNode() != candidate.name &&
                            !selectNode(candidate.name)
                        ) {
                            // Clash API не принял узел: успешный выбор не показываем,
                            // last_node не трогаем и продолжаем искать дальше.
                            AppLog.w(
                                TAG,
                                "Не удалось переключиться на ${candidate.name} — пробуем следующий"
                            )
                            TunnelState.scanProgress(checked, scanTotal, okCount)
                            continue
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

        concludeGeminiScan(
            sweepAll = sweepAll,
            scanTotal = scanTotal,
            checked = checked,
            okCount = okCount,
            blockedCount = blockedCount,
            unknownCount = unknownCount,
            probeFailures = probeFailures,
            closedCountries = closedCountries,
            lastError = lastError,
            best = best
        )
    }

    /**
     * Итог прохода: переключение рабочего селектора на лучший узел (`selectNode`
     * проверяется по `Boolean`!) или отчёт о неудаче. Вызывается один раз в потоке
     * `WORKER_SCAN` — после завершения или остановки проб.
     */
    private fun concludeGeminiScan(
        sweepAll: Boolean,
        scanTotal: Int,
        checked: Int,
        okCount: Int,
        blockedCount: Int,
        unknownCount: Int,
        probeFailures: Int,
        closedCountries: Set<String>,
        lastError: String?,
        best: BestNode?
    ) {
        if (isCancelled()) return
        if (best != null) {
            val switched = clashApi.currentSelectedNode() == best.name || selectNode(best.name)
            if (switched) {
                finishGeminiPick(
                    best.name,
                    best.country,
                    best.delay,
                    pageVerified = best.pageVerified
                )
            } else {
                // Узел рабочий, но Clash API его не принял: last_node не пишем и успех
                // не показываем — иначе шторка и следующий запуск указывали бы на него.
                AppLog.w(TAG, "Не удалось выбрать узел ${best.name}: Clash API отказал")
            }
            if (sweepAll) {
                val message =
                    "✅ Gemini работает: $okCount из $checked · 🚫 $blockedCount · ❔ $unknownCount"
                updateNotification(nodeStatusText(message))
                toast(message)
            }
            return
        }

        reportGeminiFailure(
            aliveCount = scanTotal,
            checked = checked,
            closedCountries = closedCountries,
            probeBlocked = probeFailures >= MAX_PROBE_FAILURES ||
                (checked > 0 && probeFailures == checked),
            nothingToCheck = false,
            probeError = lastError
        )
    }

    /**
     * Параллельный проход по узлам: каждый воркер закреплён за своим [ProbeSlot].
     *
     * [workItems] уже отсортирован по задержке, поэтому минимальный индекс = самый
     * быстрый рабочий узел. В обычном скане (`!sweepAll`) первый `OK` поднимает
     * `winnerFound`, и остальные воркеры больше не берут новые узлы; серия неудач
     * подряд ограничена [failureLimit]. Рабочий селектор `proxy` переключается один
     * раз — после завершения или остановки пула, в потоке `WORKER_SCAN`.
     */
    private fun scanNodesInParallel(
        workItems: List<Pair<GeminiRegionPicker.Candidate, Int>>,
        scanTotal: Int,
        probeLimit: Int,
        deadlineMs: Long,
        sweepAll: Boolean,
        failureLimit: Int,
        slots: List<ProbeSlot>
    ) {
        val nextIndex = AtomicInteger(0)
        val checked = AtomicInteger(0)
        val okCount = AtomicInteger(0)
        val blockedCount = AtomicInteger(0)
        val unknownCount = AtomicInteger(0)
        val consecutiveFailures = AtomicInteger(0)
        val closedCountries: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val lastError = AtomicReference<String?>(null)
        // Обычный скан: первый рабочий узел останавливает остальные слоты.
        val winnerFound = AtomicBoolean(false)
        val bestLock = Any()
        var best: BestNode? = null

        // Локальная функция, а не лямбда: пробы выходят из цикла обычным `return`.
        fun probeWorker(slot: ProbeSlot) {
            while (true) {
                if (isCancelled() || winnerFound.get()) return
                if (consecutiveFailures.get() >= failureLimit) return
                if (!ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())) return
                val index = nextIndex.getAndIncrement()
                if (index >= workItems.size) return
                val done = checked.incrementAndGet()
                if (done > probeLimit) return
                val (candidate, delay) = workItems[index]
                // Обычный скан: страница уже открылась — перебор гео-URL не нужен.
                val state = probeNodeState(
                    candidate.name,
                    deadlineMs,
                    fastReturnOnPageOk = !sweepAll,
                    slot = slot
                )
                if (isCancelled()) return
                if (!state.determined) {
                    consecutiveFailures.incrementAndGet()
                    unknownCount.incrementAndGet()
                    if (state.error != null) lastError.set(state.error)
                    AppLog.w(
                        TAG,
                        "Узел ${candidate.name}: ни страну, ни страницу Gemini определить " +
                            "не удалось" + (state.error?.let { " ($it)" } ?: "")
                    )
                    TunnelState.scanProgress(done, scanTotal, okCount.get())
                    if (sweepAll) {
                        notifySweepProgress(
                            done,
                            scanTotal,
                            okCount.get(),
                            blockedCount.get(),
                            unknownCount.get()
                        )
                    }
                    continue
                }
                consecutiveFailures.set(0)
                when (state.status) {
                    GeminiRegions.Status.OK -> {
                        okCount.incrementAndGet()
                        synchronized(bestLock) {
                            val current = best
                            if (current == null || index < current.index) {
                                best = BestNode(
                                    index = index,
                                    name = candidate.name,
                                    country = state.country,
                                    delay = delay,
                                    pageVerified = state.pageVerified
                                )
                            }
                        }
                        if (!sweepAll) winnerFound.set(true)
                    }
                    GeminiRegions.Status.UNSUPPORTED -> {
                        blockedCount.incrementAndGet()
                        closedCountries.add(state.country ?: "?")
                        AppLog.i(
                            TAG,
                            "Узел ${candidate.name} не подходит для Gemini: " +
                                (state.country ?: "регион закрыт")
                        )
                    }
                    GeminiRegions.Status.UNKNOWN -> unknownCount.incrementAndGet()
                }
                TunnelState.scanProgress(done, scanTotal, okCount.get())
                if (sweepAll) {
                    notifySweepProgress(
                        done,
                        scanTotal,
                        okCount.get(),
                        blockedCount.get(),
                        unknownCount.get()
                    )
                }
            }
        }

        // Воркеров ровно столько, сколько слотов: два потока никогда не переключают
        // один и тот же probe-селектор.
        val workerCount = minOf(slots.size, scanTotal)
        val pool = Executors.newFixedThreadPool(workerCount) { runnable ->
            Thread(runnable, PROBE_POOL_THREAD_NAME).apply { isDaemon = true }
        }
        for (workerIndex in 0 until workerCount) {
            val slot = slots[workerIndex]
            pool.execute { probeWorker(slot) }
        }
        // Новые задачи не добавляем, поэтому пул сразу закрывается для приёма задач:
        // работающие воркеры продолжают свой цикл, а awaitTermination честно вернёт
        // true, когда все они выйдут (у живого пула он ждал бы до конца бюджета).
        pool.shutdown()

        // Ждём короткими шагами: «Стоп скан» и остановка VPN должны обрывать все слоты.
        var interrupted = false
        while (true) {
            try {
                if (pool.awaitTermination(PROBE_POOL_WAIT_STEP_MS, TimeUnit.MILLISECONDS)) break
            } catch (_: InterruptedException) {
                interrupted = true
                break
            }
            if (isCancelled() || !ProbeBudget.canProbe(deadlineMs, System.currentTimeMillis())) break
        }
        pool.shutdownNow()
        try {
            pool.awaitTermination(PROBE_POOL_SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            interrupted = true
        }
        // Прерывание не теряем: сервис по флагу потока понимает, что работу оборвали.
        if (interrupted) Thread.currentThread().interrupt()

        if (isCancelled()) return
        val winner = synchronized(bestLock) { best }
        concludeGeminiScan(
            sweepAll = sweepAll,
            scanTotal = scanTotal,
            checked = checked.get(),
            okCount = okCount.get(),
            blockedCount = blockedCount.get(),
            unknownCount = unknownCount.get(),
            probeFailures = consecutiveFailures.get(),
            closedCountries = closedCountries,
            lastError = lastError.get(),
            best = winner
        )
    }

    private fun notifySweepProgress(checked: Int, total: Int, ok: Int, blocked: Int, unknown: Int) {
        if (isCancelled()) return
        updateNotification("Проверяю Gemini: $checked/$total · ✅ $ok · 🚫 $blocked · ❔ $unknown")
    }

    private fun finishGeminiPick(node: String, country: String?, delay: Int, pageVerified: Boolean) {
        clearIgnoredNodes()
        TunnelState.failure(null)
        saveLastNode(node)
        showNodeStatus(node, country, delay, GeminiRegions.Status.OK, pageVerified)
        AppLog.i(TAG, "Выбран узел для Gemini: $node (${country ?: "?"}, страница: $pageVerified)")
        refreshPickerIfVisible()
    }

    private fun reportGeminiFailure(
        aliveCount: Int,
        checked: Int,
        closedCountries: Set<String>,
        probeBlocked: Boolean,
        nothingToCheck: Boolean,
        probeError: String? = null
    ) {
        val message = formatFailureMessage(
            aliveCount = aliveCount,
            checked = checked,
            closedCountries = closedCountries,
            probeBlocked = probeBlocked,
            nothingToCheck = nothingToCheck,
            lastProbeError = probeError
        )
        if (isRunning()) updateNotification(nodeStatusText(message))
        toast(message)
        AppLog.w(TAG, message)
        TunnelState.failure(message)
        refreshPickerIfVisible()
    }
}

