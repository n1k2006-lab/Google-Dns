package com.example.googleautotunnel

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID
import kotlin.math.abs

object Prefs {
    private const val PREF_NAME = "auto_tunnel_prefs"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "target_packages"
    /**
     * Режим Split Tunneling: `include` — через VPN только выбранные приложения
     * (по умолчанию), `exclude` — весь телефон, кроме выбранных (см. [SplitMode]).
     */
    const val KEY_SPLIT_MODE = "split_mode"

    /**
     * Обход локальных доменов (`.ru`, `.by`, `.su`, `.xn--p1ai`) в режиме `exclude`:
     * по умолчанию включён — локальные банки и госсервисы не должны тормозить через VPN.
     */
    const val KEY_BYPASS_LOCAL_DOMAINS = "bypass_local_domains"

    /**
     * Выключенные источники подписок (JSON-массив строк, см. [SubscriptionSourcesState]).
     * Хранятся отдельно от списка ссылок: выключение не удаляет ссылку, её можно
     * вернуть тумблером, а новые ссылки сразу активны.
     */
    const val KEY_DISABLED_SOURCES = "disabled_sources"
    private const val KEY_PROXY_URI = "proxy_uri"
    private const val KEY_FORCE_REFRESH = "force_refresh"
    private const val KEY_LAST_FETCH = "last_fetch_time"
    private const val KEY_NODE_COUNT = "last_node_count"
    private const val KEY_CLASH_SECRET = "clash_secret"
    private const val KEY_PROXY_PASSWORD = "local_proxy_password"
    private const val KEY_BATTERY_PROMPT_DONE = "battery_prompt_done"
    private const val KEY_MONITOR_STOP_DELAY_SEC = "monitor_stop_delay_sec"

    /**
     * Время последнего автообновления подписок по «выгоранию» (см.
     * [SubscriptionHealthPolicy]): не чаще раза в 6 часов.
     */
    const val KEY_LAST_AUTO_REFRESH = "last_auto_refresh_time"

    /**
     * «Автозапуск при открытии приложений» ([AppMonitorService]): включает/выключает
     * туннель при входе/выходе из выбранных приложений через Спецвозможности.
     * По умолчанию включён — существующие пользователи не теряют поведение.
     */
    const val KEY_AUTO_MONITOR_ENABLED = "auto_monitor_enabled"
    /**
     * Стиль постоянного уведомления VPN: `minimal` / `compact` (по умолчанию) / `detailed`
     * (см. [NotificationStyle]).
     */
    const val KEY_NOTIFICATION_STYLE = "notification_style"

    /** Тема приложения: `system` (по умолчанию) / `light` / `dark` (см. [AppThemeMode]). */
    const val KEY_THEME_MODE = "theme_mode"

    /** Динамические цвета Material You: по умолчанию выключены (см. [isDynamicColorsEnabled]). */
    const val KEY_DYNAMIC_COLORS = "dynamic_colors"

    /**
     * Стиль прозрачности «Стекло»: `off` / `gradient` / `wallpaper` (см. [GlassMode]).
     * Применяется в `MainActivity.onCreate` до `setContentView`, поэтому смена режима
     * пересоздаёт Activity.
     */
    const val KEY_GLASS_MODE = "glass_mode"

    /**
     * Матовость обоев для режима `GlassMode.WALLPAPER`, проценты `0..100`
     * (см. [GlassFxMath.clampWallpaperFrost]). Меняется ползунком в настройках.
     */
    const val KEY_WALLPAPER_FROST = "glass_wallpaper_frost"

    /** Пресеты задержки автоотключения VPN после ухода из целевого приложения. */
    val MONITOR_STOP_DELAY_SEC_PRESETS = intArrayOf(5, 15, 30, 60)

    /** Задержка по умолчанию: полминуты хватает, чтобы переключиться между окнами. */
    const val DEFAULT_MONITOR_STOP_DELAY_SEC = 30

    const val MODE_V2RAYNG = "v2rayng"
    const val MODE_BUILTIN = "builtin"

    /**
     * Режим «Только Smart DNS»: без единого узла подписки. Весь DNS уходит в выбранный
     * сервер (Xbox DNS, Malw.link и подобные), трафик идёт напрямую (см.
     * [SmartDnsConfigBuilder]). Отдельный режим, а не настройка: он не требует подписки.
     */
    const val MODE_SMART_DNS = "smart_dns"

    /** Каталог серверов Smart DNS (JSON, см. [SmartDnsCatalog]). */
    const val KEY_SMART_DNS_ENTRIES = "smart_dns_entries"

    /** Нормализованный адрес выбранного Smart DNS (ключ кэша проверок). */
    const val KEY_SMART_DNS_SELECTED = "smart_dns_selected"

    /** Блокировать QUIC, чтобы HTTP/3 не обходил SNI-прокси по UDP/443. */
    const val KEY_SMART_DNS_BLOCK_QUIC = "smart_dns_block_quic"

    /** Кэш проверок Smart DNS (JSON, см. [SmartDnsResultCache]). */
    const val KEY_SMART_DNS_CACHE = "smart_dns_cache"

    const val DEFAULT_SUB_URL =
        "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/vless.txt"

    val FALLBACK_SUB_URLS = listOf(
        "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/Sub1.txt",
        "https://raw.githubusercontent.com/free-nodes/v2rayfree/main/sub"
    )

    val DEFAULT_PACKAGES = listOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard"
    )

    /**
     * Сами prefs: нужны слушателям изменений (например, монитору приложений), чтобы
     * не дублировать имя файла и режим доступа в других классах.
     */
    fun sharedPreferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getMode(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, MODE_BUILTIN) ?: MODE_BUILTIN
    }

    fun setMode(context: Context, mode: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode).apply()
    }

    fun getTargetPackages(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PACKAGES, DEFAULT_PACKAGES.joinToString("\n"))
            ?: DEFAULT_PACKAGES.joinToString("\n")
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun setTargetPackages(context: Context, rawText: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PACKAGES, rawText).apply()
    }

    /** Текущий режим Split Tunneling; неизвестное значение сводится к include. */
    fun getSplitMode(context: Context): String = SplitMode.normalize(
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SPLIT_MODE, SplitMode.DEFAULT)
    )

    fun setSplitMode(context: Context, mode: String) {
        val normalized = SplitMode.normalize(mode)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SPLIT_MODE, null) == normalized) return
        prefs.edit().putString(KEY_SPLIT_MODE, normalized).apply()
    }

    /**
     * Обход локальных доменов (`.ru`, `.by`, `.su`, `.xn--p1ai`) в режиме `exclude`.
     * По умолчанию включён: без него локальные банки и госсервисы идут через VPN.
     */
    fun isBypassLocalDomains(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BYPASS_LOCAL_DOMAINS, true)

    fun setBypassLocalDomains(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BYPASS_LOCAL_DOMAINS, true) == enabled) return
        prefs.edit().putBoolean(KEY_BYPASS_LOCAL_DOMAINS, enabled).apply()
    }

    /**
     * Задержка автоотключения VPN после ухода из целевого приложения, в секундах.
     * Хранится только один из пресетов [MONITOR_STOP_DELAY_SEC_PRESETS]: старое или
     * случайное значение приводится к ближайшему, чтобы туннель не гас мгновенно.
     */
    fun getMonitorStopDelaySec(context: Context): Int =
        normalizeMonitorStopDelaySec(
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_MONITOR_STOP_DELAY_SEC, DEFAULT_MONITOR_STOP_DELAY_SEC)
        )

    fun setMonitorStopDelaySec(context: Context, sec: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_MONITOR_STOP_DELAY_SEC, normalizeMonitorStopDelaySec(sec)).apply()
    }

    /** Та же задержка в миллисекундах — для Handler.postDelayed в AppMonitorService. */
    fun getMonitorStopDelayMs(context: Context): Long = getMonitorStopDelaySec(context) * 1000L

    /**
     * «Автозапуск при открытии приложений»: [AppMonitorService] включает VPN при входе
     * в выбранное приложение и выключает после выхода. По умолчанию включено.
     *
     * Выключение избавляет от необходимости выдавать Спецвозможности: VPN тогда
     * поднимают вручную, ярлыком Gemini или плиткой шторки.
     */
    fun isAutoMonitorEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_MONITOR_ENABLED, true)

    fun setAutoMonitorEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_AUTO_MONITOR_ENABLED, true) == enabled) return
        prefs.edit().putBoolean(KEY_AUTO_MONITOR_ENABLED, enabled).apply()
    }

    /** Время последнего автообновления подписок (0 — автообновлений ещё не было). */
    fun getLastAutoRefreshTime(context: Context): Long =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_REFRESH, 0L)

    fun setLastAutoRefreshTime(context: Context, timeMs: Long) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_AUTO_REFRESH, timeMs).apply()
    }

    /** Стиль уведомления в шторке; по умолчанию — «Минимализм» ([NotificationStyle.COMPACT]). */
    fun getNotificationStyle(context: Context): String = NotificationStyle.normalize(
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_NOTIFICATION_STYLE, NotificationStyle.DEFAULT)
    )

    fun setNotificationStyle(context: Context, style: String) {
        val normalized = NotificationStyle.normalize(style)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_NOTIFICATION_STYLE, null) == normalized) return
        prefs.edit().putString(KEY_NOTIFICATION_STYLE, normalized).apply()
    }

    /** Тема приложения из prefs; неизвестное значение сводится к системной теме. */
    fun getThemeMode(context: Context): String = AppThemeMode.normalize(
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_THEME_MODE, AppThemeMode.DEFAULT)
    )

    fun setThemeMode(context: Context, mode: String) {
        val normalized = AppThemeMode.normalize(mode)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_THEME_MODE, null) == normalized) return
        prefs.edit().putString(KEY_THEME_MODE, normalized).apply()
    }

    /**
     * Динамические цвета Material You. По умолчанию выключены: палитра из обоев
     * меняет весь интерфейс, и включать её без ведома пользователя нельзя.
     */
    fun isDynamicColorsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DYNAMIC_COLORS, false)

    fun setDynamicColorsEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DYNAMIC_COLORS, false) == enabled) return
        prefs.edit().putBoolean(KEY_DYNAMIC_COLORS, enabled).apply()
    }

    /**
     * Стиль прозрачности «Стекло»; неизвестное значение сводится к [GlassMode.DEFAULT]
     * («Выкл»): приложение не должно внезапно «размываться» из-за битого импорта.
     */
    fun getGlassMode(context: Context): String = GlassMode.normalize(
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GLASS_MODE, GlassMode.DEFAULT)
    )

    fun setGlassMode(context: Context, mode: String) {
        val normalized = GlassMode.normalize(mode)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_GLASS_MODE, null) == normalized) return
        prefs.edit().putString(KEY_GLASS_MODE, normalized).apply()
    }

    /**
     * Матовость обоев в процентах; вне диапазона приводится к `0..100`, отсутствие
     * значения — к прежнему балансу [GlassFxMath.DEFAULT_WALLPAPER_FROST].
     */
    fun getWallpaperFrost(context: Context): Int = GlassFxMath.clampWallpaperFrost(
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_WALLPAPER_FROST, GlassFxMath.DEFAULT_WALLPAPER_FROST)
    )

    fun setWallpaperFrost(context: Context, percent: Int) {
        val normalized = GlassFxMath.clampWallpaperFrost(percent)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_WALLPAPER_FROST, GlassFxMath.DEFAULT_WALLPAPER_FROST) == normalized) return
        prefs.edit().putInt(KEY_WALLPAPER_FROST, normalized).apply()
    }

    /** Ближайший допустимый пресет задержки (5/15/30/60 секунд). */
    fun normalizeMonitorStopDelaySec(sec: Int): Int {
        if (sec in MONITOR_STOP_DELAY_SEC_PRESETS) return sec
        return MONITOR_STOP_DELAY_SEC_PRESETS.toList().minByOrNull { abs(it - sec) }
            ?: DEFAULT_MONITOR_STOP_DELAY_SEC
    }

    fun getProxyUri(context: Context): String {
        val saved = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PROXY_URI, null)
        return if (saved.isNullOrBlank()) DEFAULT_SUB_URL else saved
    }

    /** Все подписки из настроек: по одной ссылке в строке (пустые строки игнорируются). */
    fun getAllSubscriptionUrls(context: Context): List<String> {
        val lines = SubscriptionParser.splitSourceUrls(getProxyUri(context))
        return if (lines.isEmpty()) listOf(DEFAULT_SUB_URL) else lines
    }

    /**
     * Выключенные пользователем источники. Набор всегда согласован со списком:
     * удалённые из настроек ссылки из него вычищаются, иначе повторное добавление
     * той же ссылки оставило бы её выключенной.
     */
    fun getDisabledSources(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DISABLED_SOURCES, null)
        return SubscriptionSourcesState.prune(
            getAllSubscriptionUrls(context),
            SubscriptionSourcesState.parseDisabled(raw)
        )
    }

    /**
     * Сохраняет набор выключенных источников.
     *
     * Кэш конфига перезабирается только когда поменялся реально активный набор:
     * переключение тумблера — да, повторное сохранение того же состояния — нет.
     * Уже выставленный [KEY_FORCE_REFRESH] здесь не сбрасывается: его снимет
     * только успешная загрузка ([consumeForceRefresh]).
     */
    fun setDisabledSources(context: Context, disabled: Set<String>) {
        val all = getAllSubscriptionUrls(context)
        val prevDisabled = getDisabledSources(context)
        val nextDisabled = SubscriptionSourcesState.prune(all, disabled)
        val changed = !SubscriptionSourcesState.sameActiveSources(
            all,
            prevDisabled,
            all,
            nextDisabled
        )
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putString(
                KEY_DISABLED_SOURCES,
                SubscriptionSourcesState.serializeDisabled(nextDisabled)
            )
        if (changed) editor.putBoolean(KEY_FORCE_REFRESH, true)
        editor.apply()
    }

    /**
     * Только активные подписки: то, из чего собирается конфиг.
     * Пустой список — все источники выключены (сервис покажет понятную ошибку
     * вместо того, чтобы молча подставить [DEFAULT_SUB_URL]).
     */
    fun getActiveSubscriptionUrls(context: Context): List<String> =
        SubscriptionSourcesState.activeSources(
            getAllSubscriptionUrls(context),
            getDisabledSources(context)
        )

    /**
     * Список активных подписок — прежнее имя [getActiveSubscriptionUrls]:
     * вызывающий код интересует именно то, что реально качается.
     */
    fun getSubscriptionUrls(context: Context): List<String> = getActiveSubscriptionUrls(context)

    /** Активные источники текстом — вход [SubscriptionParser.fetchAndBuildConfig]. */
    fun getActiveProxyUri(context: Context): String =
        getActiveSubscriptionUrls(context).joinToString("\n")

    fun setProxyUri(context: Context, uri: String) {
        // Храним нормализованный список: по одной ссылке в строке, без пустых строк.
        val normalized = SubscriptionParser.splitSourceUrls(uri).joinToString("\n")
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        // Сравниваем с нормализованным текущим значением, а не с сырым из prefs:
        // при первом сохранении дефолтной подписки KEY_PROXY_URI ещё пуст, и раньше
        // это выставляло ложный KEY_FORCE_REFRESH = true (лишний перезабор конфига).
        val previousAll = getAllSubscriptionUrls(context)
        val previousDisabled = getDisabledSources(context)
        val nextAll = allSubscriptionUrlsOf(normalized)
        // Удалённые ссылки уходят из выключенных, новые (из буфера/ACTION_SEND)
        // автоматически активны: их в наборе выключенных просто нет.
        val nextDisabled = SubscriptionSourcesState.prune(nextAll, previousDisabled)
        // Перечитываем подписки только когда реально поменялся активный набор: иначе
        // обычное «Сохранить настройки» (и выбор приложений галочками) сбрасывало кэш
        // конфига, а вместе с ним — результаты проверок регионов.
        val changed = !SubscriptionSourcesState.sameActiveSources(
            previousAll,
            previousDisabled,
            nextAll,
            nextDisabled
        )
        val editor = prefs.edit()
            .putString(KEY_PROXY_URI, normalized)
            .putString(
                KEY_DISABLED_SOURCES,
                SubscriptionSourcesState.serializeDisabled(nextDisabled)
            )
        // Раньше здесь было безусловное .putBoolean(KEY_FORCE_REFRESH, changed): второй
        // setProxyUri подряд (добавление источника) вычисляет changed = false и затирал
        // уже выставленный флаг. Теперь, как и в [setDisabledSources], флаг только
        // выставляется — снимает его успешная загрузка ([consumeForceRefresh]).
        if (changed) editor.putBoolean(KEY_FORCE_REFRESH, true)
        editor.apply()
    }

    /** Источники так, как их увидит [getAllSubscriptionUrls] после сохранения [normalized]. */
    private fun allSubscriptionUrlsOf(normalized: String): List<String> {
        val lines = SubscriptionParser.splitSourceUrls(normalized)
        return if (lines.isEmpty()) listOf(DEFAULT_SUB_URL) else lines
    }

    /**
     * Дописывает подписки/ключи к текущему списку без дублей и сразу сохраняет.
     *
     * Используется кнопкой «Вставить из буфера» и приёмом `ACTION_SEND` / `ACTION_VIEW`
     * из других приложений: в буфере или ссылке обычно лежит «мусор» вокруг URL,
     * поэтому кандидаты вытаскивает [SubscriptionParser.extractSources].
     *
     * @return сколько источников реально добавилось (0 — всё уже было в списке).
     */
    fun addSubscriptionSources(context: Context, raw: String): Int {
        if (raw.isBlank()) return 0
        val previous = getProxyUri(context)
        val added = SubscriptionParser.countNewSources(previous, raw)
        if (added == 0) return 0
        val merged = SubscriptionParser.mergeSourceUrls(previous, raw)
        setProxyUri(context, merged.joinToString("\n"))
        return added
    }

    fun consumeForceRefresh(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val force = prefs.getBoolean(KEY_FORCE_REFRESH, false)
        if (force) prefs.edit().putBoolean(KEY_FORCE_REFRESH, false).apply()
        return force
    }

    fun getLastFetchTime(context: Context): Long {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FETCH, 0L)
    }

    fun setLastFetchTime(context: Context, timeMs: Long) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_FETCH, timeMs).apply()
    }

    fun getLastNodeCount(context: Context): Int {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_NODE_COUNT, 0)
    }

    fun setLastNodeCount(context: Context, count: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_NODE_COUNT, count).apply()
    }

    /**
     * Секрет Clash API (127.0.0.1:9090). Без него любое приложение на устройстве
     * могло бы переключать узлы и читать соединения.
     * Генерируется один раз и сохраняется в настройках.
     */
    fun getClashSecret(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_CLASH_SECRET, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_CLASH_SECRET, generated).apply()
        return generated
    }

    /** Отдельный пароль локального HTTP-прокси (127.0.0.1:2080), не связанный с секретом Clash API. */
    fun getLocalProxyPassword(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_PROXY_PASSWORD, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_PROXY_PASSWORD, generated).apply()
        return generated
    }

    /** Спрашивали ли уже про отключение оптимизации батареи (спрашиваем один раз). */
    fun wasBatteryPromptShown(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BATTERY_PROMPT_DONE, false)
    }

    fun markBatteryPromptShown(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BATTERY_PROMPT_DONE, true).apply()
    }

    // --- Режим «Только Smart DNS» ---

    /** Включён ли режим «Только Smart DNS» (без подписки и без единого узла). */
    fun isSmartDnsMode(context: Context): Boolean = getMode(context) == MODE_SMART_DNS

    /**
     * Каталог серверов Smart DNS. При первом чтении (ключа ещё нет) отдаёт пресеты
     * [SmartDnsCatalog.DEFAULT_ENTRIES]: без сервера режим включить нельзя.
     */
    fun getSmartDnsEntries(context: Context): List<SmartDnsCatalog.SmartDnsEntry> =
        SmartDnsCatalog.parseEntries(
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SMART_DNS_ENTRIES, null)
        )

    fun setSmartDnsEntries(context: Context, entries: List<SmartDnsCatalog.SmartDnsEntry>) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SMART_DNS_ENTRIES, SmartDnsCatalog.serializeEntries(entries))
            .apply()
    }

    /** Нормализованный адрес выбранного Smart DNS; пустая строка — выбор не сделан. */
    fun getSelectedSmartDns(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SMART_DNS_SELECTED, "") ?: ""

    /**
     * Сохраняет выбор в нормализованном виде ([SmartDnsCatalog.parseAddress]):
     * `111.88.96.54:53` и `udp://111.88.96.54` не должны становиться двумя серверами.
     * Невалидный адрес сбрасывает выбор — при старте сработает автовыбор.
     */
    fun setSelectedSmartDns(context: Context, address: String) {
        val normalized = SmartDnsCatalog.parseAddress(address)?.normalizedAddress ?: ""
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SMART_DNS_SELECTED, "") == normalized) return
        prefs.edit().putString(KEY_SMART_DNS_SELECTED, normalized).apply()
    }

    /**
     * Блокировать QUIC. По умолчанию включено: мобильный Gemini и Chrome ходят
     * в Google по HTTP/3 (UDP/443), и без этого правила блокировка возвращалась бы
     * мимо SNI-прокси провайдера.
     */
    fun isSmartDnsBlockQuic(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SMART_DNS_BLOCK_QUIC, true)

    fun setSmartDnsBlockQuic(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SMART_DNS_BLOCK_QUIC, true) == enabled) return
        prefs.edit().putBoolean(KEY_SMART_DNS_BLOCK_QUIC, enabled).apply()
    }

    /** Кэш проверок Smart DNS: вердикт Gemini, задержки и время проверки. */
    fun getSmartDnsCache(context: Context): MutableMap<String, SmartDnsResultCache.Entry> =
        SmartDnsResultCache.parse(
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SMART_DNS_CACHE, null)
        )

    /**
     * Сохраняет кэш проверок. Список серверов перерисовывается по событию
     * [TunnelState.notifyCacheUpdated], а не опросом по таймеру.
     */
    fun saveSmartDnsCache(
        context: Context,
        entries: Map<String, SmartDnsResultCache.Entry>,
        now: Long = System.currentTimeMillis()
    ) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SMART_DNS_CACHE, SmartDnsResultCache.serialize(entries, now))
            .apply()
        TunnelState.notifyCacheUpdated()
    }
}
