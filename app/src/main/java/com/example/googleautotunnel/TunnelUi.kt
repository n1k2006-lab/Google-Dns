package com.example.googleautotunnel

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Общие действия экранов приложения (главная, серверы, настройки).
 *
 * Раньше всё это жило в одной `MainActivity`: чтение избранного и чёрного списка,
 * запрос к Clash API, пинги узлов, сброс базы серверов. Теперь экраны — отдельные
 * фрагменты, а общая логика собрана здесь, чтобы не копировать её трижды.
 *
 * Ключи и действия берутся из [TunnelVpnService] и [NodeSelection]: строковые
 * литералы уже расходились с сервисом и ломали импорт режима автоотключения.
 */
object TunnelUi {

    /** Локальный Clash API, который поднимает sing-box внутри туннеля. */
    const val CLASH_API = ClashApiClient.DEFAULT_BASE_URL

    /** Метка узла, который не ответил на пинг: он всё равно не подключится. */
    const val DEAD_BADGE = "⛔ не отвечает"

    /**
     * Лёгкий тактильный отклик при переключении тумблеров, избранного и выборе строки.
     * CLOCK_TICK — короткий «тик» без вибрации мотора на всю мощность.
     */
    fun hapticTap(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Более выраженный отклик для подтверждения основного действия
     * (включение/выключение VPN, «Доверять серверу»).
     *
     * CONFIRM появился в Android 11; на старых версиях остаётся KEYBOARD_TAP,
     * который есть с API 1 и тоже заметен.
     */
    fun hapticConfirm(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(code)
    }

    /** Настройки туннеля (`tunnel_prefs`): избранное, чёрный список, режимы. */
    fun tunnelPrefs(context: Context) =
        context.getSharedPreferences(TunnelVpnService.PREFS_NAME, Context.MODE_PRIVATE)

    /** Включены ли Спецвозможности (AppMonitorService) у этого приложения. */
    fun isAccessibilityEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
            as? AccessibilityManager ?: return false
        val enabled =
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == context.packageName }
    }

    /** Выдано ли разрешение VPN (системный запрос уже не нужен). */
    fun isVpnPermissionGranted(context: Context): Boolean = VpnService.prepare(context) == null

    /** Отключена ли оптимизация батареи для приложения. */
    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Отправляет действие [TunnelVpnService] (старт — как foreground-сервис).
     * [extras] — пары «ключ → значение» для `putExtra`.
     */
    fun sendServiceAction(
        context: Context,
        action: String,
        vararg extras: Pair<String, Any>
    ) {
        val intent = Intent(context, TunnelVpnService::class.java).apply {
            this.action = action
            for ((key, value) in extras) {
                when (value) {
                    is String -> putExtra(key, value)
                    is Boolean -> putExtra(key, value)
                    is Int -> putExtra(key, value)
                }
            }
        }
        // ACTION_RESTART тоже может запускать сервис (если VPN уже выключили, а в
        // настройках нажали «Применить»), поэтому идём тем же foreground-путём.
        val startsService = action == TunnelVpnService.ACTION_START ||
            action == TunnelVpnService.ACTION_RESTART
        if (startsService && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.startService(intent)
        }
    }

    /**
     * Избранные узлы из prefs с обратной миграцией старого одиночного `favorite_node`.
     * Миграция сразу пишется в набор [TunnelVpnService.KEY_FAVORITE_NODES], поэтому
     * старые версии приложения и бэкапы продолжают работать.
     */
    fun loadFavoriteNodes(context: Context): Set<String> {
        val prefs = tunnelPrefs(context)
        val saved = prefs.getString(TunnelVpnService.KEY_FAVORITE_NODES, null)
        val legacy = prefs.getString(TunnelVpnService.KEY_FAVORITE_NODE, null)
        val favorites = NodeSelection.merge(saved, legacy)
        if (!legacy.isNullOrBlank() || saved != NodeSelection.serializeSet(favorites)) {
            prefs.edit()
                .putString(TunnelVpnService.KEY_FAVORITE_NODES, NodeSelection.serializeSet(favorites))
                .remove(TunnelVpnService.KEY_FAVORITE_NODE)
                .apply()
        }
        return favorites
    }

    fun saveFavoriteNodes(context: Context, nodes: Set<String>) {
        tunnelPrefs(context).edit()
            .putString(TunnelVpnService.KEY_FAVORITE_NODES, NodeSelection.serializeSet(nodes))
            .remove(TunnelVpnService.KEY_FAVORITE_NODE)
            .apply()
    }

    fun loadBlacklistedNodes(context: Context): Set<String> = NodeSelection.parseSet(
        tunnelPrefs(context).getString(TunnelVpnService.KEY_BLACKLISTED_NODES, null)
    )

    fun saveBlacklistedNodes(context: Context, nodes: Set<String>) {
        tunnelPrefs(context).edit()
            .putString(TunnelVpnService.KEY_BLACKLISTED_NODES, NodeSelection.serializeSet(nodes))
            .apply()
    }

    /**
     * Значение `stop_mode` из бэкапа: неизвестная строка не должна оставлять пользователя
     * без режима — трактуем её как «останавливать при выключении экрана».
     */
    fun normalizeStopMode(raw: String): String = when (raw) {
        TunnelVpnService.MODE_IDLE -> TunnelVpnService.MODE_IDLE
        TunnelVpnService.MODE_MANUAL -> TunnelVpnService.MODE_MANUAL
        else -> TunnelVpnService.MODE_SCREEN_OFF
    }

    /** Метка строки: мёртвый узел важнее любого вердикта Gemini. */
    fun badgeOf(status: NodeStatusView.State, dead: Boolean): String =
        if (dead) DEAD_BADGE else NodeStatusView.badge(status)

    /** Флаг страны из тега узла; неизвестная страна — «🌍». */
    fun flagOfTag(nodeTag: String): String {
        val code = GeminiRegions.codeOfTag(nodeTag)
        return if (code.isEmpty() || code == "EU") "🌍" else GeminiRegions.flagOf(code)
    }

    /**
     * Название страны без флага: «Германия». Флаг показывает отдельный TextView,
     * поэтому подпись вида «🇩🇪 Германия» дала бы два флага подряд.
     */
    fun countryNameOfTag(nodeTag: String): String {
        val code = GeminiRegions.codeOfTag(nodeTag)
        if (code.isEmpty()) return ""
        return GeminiRegions.label(code).substringAfter(' ').trim()
    }

    /** Подпись узла для тостов: «🇩🇪 Германия · DE-a1b2c3d4». */
    fun nodeLabel(nodeTag: String): String {
        val code = GeminiRegions.codeOfTag(nodeTag)
        val country = if (code.isEmpty()) "🌍 $nodeTag" else GeminiRegions.label(code)
        return "$country · $nodeTag"
    }

    /** Цвет пинга: зелёный <120 мс, жёлтый <250 мс, красный >=250 мс. */
    fun pingColor(delayMs: Int): Int = when {
        delayMs <= 0 -> R.color.state_stopped
        delayMs < 120 -> R.color.ping_fast
        delayMs < 250 -> R.color.ping_medium
        else -> R.color.ping_slow
    }

    /** Включает или выключает туннель — кнопка Вкл/Выкл и пустое состояние списка. */
    fun toggleTunnel(context: Context) {
        val action = if (TunnelVpnService.isRunning) {
            TunnelVpnService.ACTION_STOP
        } else {
            TunnelVpnService.ACTION_START
        }
        sendServiceAction(context, action)
    }

    /**
     * Загружает список узлов из локального Clash API.
     *
     * [onResult] вызывается на главном потоке: `servers` — узлы с пингом из истории
     * urltest, `current` — выбранный узел, `error` — текст ошибки (null при успехе).
     */
    fun loadServers(
        context: Context,
        onResult: (servers: List<ServerPickerModel.Server>, current: String, error: String?) -> Unit
    ) {
        val client = ClashApiClient.forContext(context)
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val result = client.fetchProxiesResult(timeoutMs = 2_500)
            val (loaded, current) = if (result.proxies != null) {
                ClashApiClient.extractServers(result.proxies, ::nodeLabel)
            } else {
                emptyList<ServerPickerModel.Server>() to ""
            }
            handler.post { onResult(loaded, current, result.error) }
        }.start()
    }

    /**
     * Параллельно (по 8) спрашивает `/proxies/{name}/delay` у Clash API:
     * значения из истории urltest могут быть давними (пробы идут раз в 10 минут).
     *
     * Таймаут и параллельность берутся из [ClashApiClient]: на холодном TLS/Reality
     * рукопожатии короткий таймаут помечал живые узлы мёртвыми.
     *
     * [onProgress] отдаёт результат каждого узла сразу (с главного потока его
     * перекидывает вызывающий): список пингов оживает постепенно, батчами.
     */
    fun pingAllNodes(
        context: Context,
        names: List<String>,
        onProgress: ((node: String, delayMs: Int, completed: Int, total: Int) -> Unit)? = null
    ): Map<String, Int> =
        ClashApiClient.forContext(context).measureDelays(
            nodes = names,
            timeoutMs = ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS,
            // 120 узлов по 8 параллельных замеров по 3 секунды — с запасом.
            maxWaitMs = 90_000L,
            parallelism = ClashApiClient.DEFAULT_DELAY_PARALLELISM,
            isCancelled = { Thread.currentThread().isInterrupted },
            onProgress = onProgress
        )

    /** Задержка узла через Clash API; -1, если узел не ответил. */
    fun pingNode(context: Context, name: String): Int =
        ClashApiClient.forContext(context)
            .measureDelay(name, timeoutMs = ClashApiClient.DEFAULT_DELAY_TIMEOUT_MS)

    /**
     * «Обновить базу».
     *
     * При работающем VPN кэш НЕ трогаем: сервис ([TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION])
     * скачивает подписку через активный туннель (локальный прокси как резерв) и только
     * после успеха атомарно меняет кэш и перезапускает туннель. Если скачивание упало,
     * старая база и текущий туннель остаются рабочими.
     *
     * Когда VPN выключен, чистим кэш сразу: следующий старт скачает свежую базу.
     * Теги узлов стабильны (`<CODE>-<hash8>` из отпечатка сервера, см. [NodeId]),
     * поэтому избранное, чёрный список и проверенные страны переживают обновление
     * подписки: номер узла больше не «съезжает» на чужой сервер.
     *
     * @return true — обновление запущено в фоне сервисом (список не нужно стирать).
     */
    fun refreshNodeBase(context: Context): Boolean {
        if (TunnelVpnService.isRunning) {
            Toast.makeText(context, "Обновляю подписки…", Toast.LENGTH_SHORT).show()
            sendServiceAction(context, TunnelVpnService.ACTION_REFRESH_SUBSCRIPTION)
            return true
        }
        File(context.filesDir, TunnelVpnService.CACHE_FILE_NAME).delete()
        val prefs = tunnelPrefs(context)
        val editor = prefs.edit()
        for (key in NodeSelection.keysToResetOnRefresh()) {
            editor.remove(key)
        }
        // Кэш стран чистим по TTL: serialize() выбрасывает просроченные записи,
        // а свежие проверки (и доверенные узлы) остаются.
        val cache = NodeCountryCache.parse(
            prefs.getString(TunnelVpnService.KEY_NODE_COUNTRY_CACHE, null)
        )
        editor.putString(
            TunnelVpnService.KEY_NODE_COUNTRY_CACHE,
            NodeCountryCache.serialize(cache, System.currentTimeMillis())
        ).apply()
        Toast.makeText(
            context,
            "Кэш серверов очищен. Избранное и 🙈 сохранены. Запустите VPN.",
            Toast.LENGTH_SHORT
        ).show()
        return false
    }

    /** Открывает системную страницу отключения оптимизации батареи. */
    fun openBatteryOptimizationSettings(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            try {
                val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                context.startActivity(details)
            } catch (_: Exception) {
            }
        }
    }
}
