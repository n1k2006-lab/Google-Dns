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
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    const val CLASH_API = "http://127.0.0.1:9090"

    /** Метка узла, который не ответил на пинг: он всё равно не подключится. */
    const val DEAD_BADGE = "⛔ не отвечает"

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
        val appContext = context.applicationContext
        val secret = Prefs.getClashSecret(appContext)
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val loaded = mutableListOf<ServerPickerModel.Server>()
            var current = ""
            var error: String? = null
            try {
                // Proxy.NO_PROXY: системный прокси не должен перехватывать 127.0.0.1:9090.
                val conn = (java.net.URL("$CLASH_API/proxies")
                    .openConnection(java.net.Proxy.NO_PROXY)
                    as java.net.HttpURLConnection).apply {
                    connectTimeout = 2500
                    readTimeout = 2500
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $secret")
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val proxies = org.json.JSONObject(body).optJSONObject("proxies")
                    val group = proxies?.optJSONObject("proxy")
                    val all = group?.optJSONArray("all")
                    if (group != null && all != null) {
                        current = group.optString("now", "")
                        if (current == "auto") {
                            current = proxies?.optJSONObject("auto")?.optString("now", "") ?: ""
                        }
                        for (index in 0 until all.length()) {
                            val name = all.optString(index, "")
                            if (name.isEmpty() || name == "auto") continue
                            val nodeObj = proxies?.optJSONObject(name)
                            val delay = nodeObj?.optJSONArray("history")?.let { history ->
                                if (history.length() == 0) -1
                                else history.optJSONObject(history.length() - 1)
                                    ?.optInt("delay", 0) ?: 0
                            } ?: -1
                            loaded.add(
                                ServerPickerModel.Server(name, nodeLabel(name), delay)
                            )
                        }
                    }
                } else {
                    error = "Clash API ответил ${conn.responseCode}"
                }
                conn.disconnect()
            } catch (e: Exception) {
                error = e.message ?: e::class.java.simpleName
            }
            handler.post { onResult(loaded, current, error) }
        }.start()
    }

    /**
     * Параллельно (по 5) спрашивает `/proxies/{name}/delay` у Clash API:
     * значения из истории urltest могут быть трёхминутной давности.
     */
    fun pingAllNodes(context: Context, names: List<String>): Map<String, Int> {
        val delays = ConcurrentHashMap<String, Int>()
        if (names.isEmpty() || Thread.currentThread().isInterrupted) return delays
        val pool = Executors.newFixedThreadPool(5)
        try {
            for (name in names) {
                pool.execute {
                    // Отменённая корутина (уход с экрана / остановка туннеля) не должна
                    // держать по три секунды таймаута на каждый оставшийся узел.
                    if (!Thread.currentThread().isInterrupted) {
                        delays[name] = pingNode(context, name)
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(45, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            pool.shutdownNow()
            Thread.currentThread().interrupt()
        } finally {
            if (!pool.isTerminated) pool.shutdownNow()
        }
        return delays
    }

    /** Задержка узла через Clash API; -1, если узел не ответил. */
    fun pingNode(context: Context, name: String): Int {
        return try {
            val encoded = ClashApiPath.encodeSegment(name)
            // Proxy.NO_PROXY: системный прокси не должен перехватывать локальный Clash API.
            val conn = (java.net.URL(
                "$CLASH_API/proxies/$encoded/delay?timeout=2000" +
                    "&url=http://www.gstatic.com/generate_204"
            ).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
                setRequestProperty(
                    "Authorization",
                    "Bearer " + Prefs.getClashSecret(context.applicationContext)
                )
            }
            val code = conn.responseCode
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
            conn.disconnect()
            if (body.isNullOrEmpty()) -1 else org.json.JSONObject(body).optInt("delay", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /**
     * «Обновить базу»: удаляет кэш конфига и сбрасывает `last_node`.
     *
     * Теги узлов стабильны (`<CODE>-<hash8>` из отпечатка сервера, см. [NodeId]),
     * поэтому избранное, чёрный список и проверенные страны переживают обновление
     * подписки: номер узла больше не «съезжает» на чужой сервер.
     */
    fun refreshNodeBase(context: Context) {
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
            "Кэш серверов очищен. Избранное и 🙈 сохранены. Перезапустите VPN.",
            Toast.LENGTH_SHORT
        ).show()
        if (TunnelVpnService.isRunning) {
            sendServiceAction(context, TunnelVpnService.ACTION_STOP)
        }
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
