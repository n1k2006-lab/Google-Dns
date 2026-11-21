package com.example.googleautotunnel

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy as NetProxy
import java.net.URL

class TunnelVpnService : VpnService() {

    companion object {
        const val TAG = "TunnelVpnService"
        const val ACTION_START = "com.example.googleautotunnel.START"
        const val ACTION_STOP = "com.example.googleautotunnel.STOP"
        const val ACTION_SWITCH_SERVER = "com.example.googleautotunnel.SWITCH_SERVER"
        private const val CHANNEL_ID = "tunnel_channel"
        private const val NOTIFICATION_ID = 1001
        private const val CACHE_FILE_NAME = "singbox_config_v10.json"
        private const val REFRESH_INTERVAL_MS = 30 * 60 * 1000L
        private const val WATCHER_START_DELAY_MS = 5000L
        private const val WATCHER_POLL_MS = 5000L
        private const val OUTSIDE_TIMEOUT_MS = 60_000L
        private const val SCREEN_OFF_TIMEOUT_MS = 60_000L
        private const val CLASH_API_BASE = "http://127.0.0.1:9090"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isReady: Boolean = false
            private set
    }

    private val baseIgnoredPackages = setOf(
        "com.android.systemui",
        "com.example.googleautotunnel"
    )

    private val countryLabels = mapOf(
        "PL" to "🇵🇱 Польша",
        "DE" to "🇩🇪 Германия",
        "NL" to "🇳🇱 Нидерланды",
        "FI" to "🇫🇮 Финляндия",
        "LT" to "🇱🇹 Литва",
        "SE" to "🇸🇪 Швеция",
        "FR" to "🇫🇷 Франция",
        "GB" to "🇬🇧 Великобритания",
        "US" to "🇺🇸 США"
    )

    private var ignoredPackages: Set<String> = baseIgnoredPackages
    private var boxService: BoxService? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastForegroundPkg: String? = null
    private var outsideSinceMs = 0L

    private var screenReceiverRegistered = false
    private var networkCallbackRegistered = false
    private var lastNetworkId: String? = null

    private val screenOffRunnable = Runnable {
        if (isRunning) {
            Log.i(TAG, "Экран выключен более 60 сек, останавливаем VPN")
            stopTunnel()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    mainHandler.removeCallbacks(screenOffRunnable)
                    mainHandler.postDelayed(screenOffRunnable, SCREEN_OFF_TIMEOUT_MS)
                }
                Intent.ACTION_SCREEN_ON -> {
                    mainHandler.removeCallbacks(screenOffRunnable)
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val netId = network.toString()
            if (lastNetworkId != null && lastNetworkId != netId && isRunning) {
                Log.i(TAG, "Смена сети ($lastNetworkId -> $netId), сбрасываем соединения")
                Thread { clashDelete("/connections") }.start()
            }
            lastNetworkId = netId
        }
    }

    private val usageWatcher = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (hasUsageStatsPermission()) {
                val currentPkg = queryTopPackage()
                if (currentPkg != null) {
                    lastForegroundPkg = currentPkg
                }

                val pkg = lastForegroundPkg
                if (pkg != null && pkg !in ignoredPackages) {
                    val targets = Prefs.getTargetPackages(this@TunnelVpnService)
                    if (pkg in targets) {
                        outsideSinceMs = 0L
                    } else {
                        val now = System.currentTimeMillis()
                        if (outsideSinceMs == 0L) {
                            outsideSinceMs = now
                        } else if (now - outsideSinceMs >= OUTSIDE_TIMEOUT_MS) {
                            Log.i(TAG, "Вне целевого приложения более 60 сек ($pkg), останавливаем VPN")
                            stopTunnel()
                            return
                        }
                    }
                }
            }
            mainHandler.postDelayed(this, WATCHER_POLL_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTunnel()
            ACTION_STOP -> stopTunnel()
            ACTION_SWITCH_SERVER -> switchToNextServer()
        }
        return START_NOT_STICKY
    }

    private fun refreshIgnoredPackages() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val imePackages = try {
            imm?.enabledInputMethodList?.map { it.packageName } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        ignoredPackages = baseIgnoredPackages + imePackages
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

        if (!networkCallbackRegistered) {
            try {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
                val req = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                cm?.registerNetworkCallback(req, networkCallback)
                networkCallbackRegistered = true
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось подписаться на смену сети", e)
            }
        }
    }

    private fun unregisterSystemWatchers() {
        mainHandler.removeCallbacks(screenOffRunnable)
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            screenReceiverRegistered = false
        }
        if (networkCallbackRegistered) {
            try {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {}
            networkCallbackRegistered = false
        }
        lastNetworkId = null
    }

    private fun startTunnel() {
        if (isRunning) return
        isRunning = true
        isReady = false
        lastForegroundPkg = null
        outsideSinceMs = 0L
        refreshIgnoredPackages()
        registerSystemWatchers()
        startForegroundNotification("Запуск туннеля...")

        Thread {
            try {
                val cacheFile = File(filesDir, CACHE_FILE_NAME)
                val forceRefresh = Prefs.consumeForceRefresh(this)
                val lastFetch = Prefs.getLastFetchTime(this)
                val now = System.currentTimeMillis()
                val isStale = (now - lastFetch) > REFRESH_INTERVAL_MS

                val configJson: String
                val nodeCount: Int

                if (!forceRefresh && cacheFile.exists() && cacheFile.length() > 100) {
                    configJson = cacheFile.readText()
                    nodeCount = Prefs.getLastNodeCount(this)
                    if (isStale) {
                        refreshCacheInBackground(cacheFile)
                    }
                } else {
                    val result = SubscriptionParser.fetchAndBuildConfig(
                        Prefs.getProxyUri(this),
                        Prefs.FALLBACK_SUB_URLS
                    )
                    writeCacheAtomically(cacheFile, result.configJson)
                    Prefs.setLastFetchTime(this, now)
                    Prefs.setLastNodeCount(this, result.nodeCount)
                    configJson = result.configJson
                    nodeCount = result.nodeCount
                }

                val setupOptions = SetupOptions().apply {
                    basePath = filesDir.path
                    workingPath = filesDir.path
                    tempPath = cacheDir.path
                }
                Libbox.setup(setupOptions)

                val platformInterface = createPlatformProxy()
                boxService = Libbox.newService(configJson, platformInterface)
                boxService?.start()

                isReady = true
                startForegroundNotification("Туннель активен ($nodeCount узлов · EU/US)")
                mainHandler.removeCallbacks(usageWatcher)
                mainHandler.postDelayed(usageWatcher, WATCHER_START_DELAY_MS)
                updateCountryNotificationAsync()
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка запуска libbox", e)
                mainHandler.post {
                    Toast.makeText(applicationContext, "Ошибка туннеля: ${e.message}", Toast.LENGTH_LONG).show()
                }
                stopTunnel()
            }
        }.start()
    }

    private fun switchToNextServer() {
        if (!isRunning) return
        startForegroundNotification("Переключение сервера...")

        Thread {
            try {
                val proxiesJson = clashGet("/proxies") ?: return@Thread
                val proxies = JSONObject(proxiesJson).optJSONObject("proxies") ?: return@Thread
                val proxyGroup = proxies.optJSONObject("proxy") ?: return@Thread
                val allArr = proxyGroup.optJSONArray("all") ?: return@Thread

                val allNodes = mutableListOf<String>()
                for (i in 0 until allArr.length()) {
                    val name = allArr.optString(i, "")
                    if (name.isNotEmpty() && name != "auto") allNodes.add(name)
                }
                if (allNodes.isEmpty()) return@Thread

                val aliveNodes = allNodes
                    .map { it to getLastDelay(proxies.optJSONObject(it)) }
                    .filter { it.second > 0 }
                    .sortedBy { it.second }
                    .map { it.first }

                val candidates = if (aliveNodes.isNotEmpty()) aliveNodes else allNodes

                var current = proxyGroup.optString("now", "")
                if (current == "auto") {
                    current = proxies.optJSONObject("auto")?.optString("now", "") ?: ""
                }

                val currentIdx = candidates.indexOf(current)
                val nextNode = candidates[(currentIdx + 1) % candidates.size]

                clashPut("/proxies/proxy", """{"name":"$nextNode"}""")
                clashDelete("/connections")
                getSharedPreferences("tunnel_prefs", MODE_PRIVATE)
                    .edit()
                    .putString("last_node", nextNode)
                    .apply()

                val delay = getLastDelay(proxies.optJSONObject(nextNode))
                val label = formatNodeLabel(nextNode, delay)
                if (isRunning) {
                    startForegroundNotification("Активен · $label")
                    resolveRealCountryAsync(delay)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Ошибка переключения сервера", e)
            }
        }.start()
    }

    private fun updateCountryNotificationAsync() {
        Thread {
            try {
                Thread.sleep(3000)
                if (!isRunning) return@Thread
                val proxiesJson = clashGet("/proxies") ?: return@Thread
                val proxies = JSONObject(proxiesJson).optJSONObject("proxies") ?: return@Thread

                val savedNode = getSharedPreferences("tunnel_prefs", MODE_PRIVATE)
                    .getString("last_node", null)

                var nodeTag = ""
                if (!savedNode.isNullOrEmpty() && proxies.has(savedNode)) {
                    val savedDelay = getLastDelay(proxies.optJSONObject(savedNode))
                    if (savedDelay > 0) {
                        clashPut("/proxies/proxy", """{"name":"$savedNode"}""")
                        clashDelete("/connections")
                        nodeTag = savedNode
                    }
                }

                if (nodeTag.isEmpty()) {
                    nodeTag = proxies.optJSONObject("proxy")?.optString("now", "") ?: ""
                    if (nodeTag == "auto") {
                        nodeTag = proxies.optJSONObject("auto")?.optString("now", "") ?: ""
                    }
                }
                if (nodeTag.isEmpty()) return@Thread

                val delay = getLastDelay(proxies.optJSONObject(nodeTag))
                val label = formatNodeLabel(nodeTag, delay)
                if (isRunning) {
                    startForegroundNotification("Активен · $label")
                    resolveRealCountryAsync(delay)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось обновить страну в шторке", e)
            }
        }.start()
    }

    private fun resolveRealCountryAsync(delay: Int) {
        Thread {
            try {
                val proxy = NetProxy(NetProxy.Type.HTTP, InetSocketAddress("127.0.0.1", 2080))
                val conn = (URL("https://api.country.is/").openConnection(proxy) as HttpURLConnection).apply {
                    connectTimeout = 3500
                    readTimeout = 3500
                    requestMethod = "GET"
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val code = JSONObject(body).optString("country", "").uppercase()
                    if (code.length == 2 && isRunning) {
                        val country = countryLabels[code] ?: "${isoToFlag(code)} $code"
                        val pingStr = if (delay > 0) " (${delay} ms)" else ""
                        startForegroundNotification("Активен · $country$pingStr")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось определить реальную страну: ${e.message}")
            }
        }.start()
    }

    private fun isoToFlag(code: String): String {
        if (code.length != 2) return "🌍"
        val first = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
        val second = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    private fun formatNodeLabel(nodeTag: String, delay: Int): String {
        val code = nodeTag.substringBefore("-").uppercase()
        val country = countryLabels[code] ?: "🌍 $code"
        val pingStr = if (delay > 0) " (${delay} ms)" else ""
        return "$country$pingStr"
    }

    private fun getLastDelay(nodeObj: JSONObject?): Int {
        val history = nodeObj?.optJSONArray("history") ?: return -1
        if (history.length() == 0) return -1
        return history.optJSONObject(history.length() - 1)?.optInt("delay", 0) ?: 0
    }

    private fun clashGet(path: String): String? {
        return try {
            val conn = (URL("$CLASH_API_BASE$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
                requestMethod = "GET"
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (e: Exception) {
            null
        }
    }

    private fun clashPut(path: String, body: String) {
        try {
            val conn = (URL("$CLASH_API_BASE$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            conn.responseCode
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка Clash API PUT", e)
        }
    }

    private fun clashDelete(path: String) {
        try {
            val conn = (URL("$CLASH_API_BASE$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
                requestMethod = "DELETE"
            }
            conn.responseCode
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка Clash API DELETE", e)
        }
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun queryTopPackage(): String? {
        val usm = getSystemService(USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val endTime = System.currentTimeMillis()
        val startTime = endTime - 15_000L
        val events = usm.queryEvents(startTime, endTime) ?: return null
        val event = UsageEvents.Event()
        var topPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            @Suppress("DEPRECATION")
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                topPkg = event.packageName
            }
        }
        return topPkg
    }

    private fun writeCacheAtomically(cacheFile: File, content: String) {
        val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
        tmpFile.writeText(content)
        if (!tmpFile.renameTo(cacheFile)) {
            cacheFile.writeText(content)
            tmpFile.delete()
        }
    }

    private fun refreshCacheInBackground(cacheFile: File) {
        Thread {
            try {
                val result = SubscriptionParser.fetchAndBuildConfig(
                    Prefs.getProxyUri(this),
                    Prefs.FALLBACK_SUB_URLS
                )
                writeCacheAtomically(cacheFile, result.configJson)
                Prefs.setLastFetchTime(this, System.currentTimeMillis())
                Prefs.setLastNodeCount(this, result.nodeCount)
                Log.i(TAG, "Фоновое обновление базы успешно: ${result.nodeCount} узлов")
            } catch (e: Exception) {
                Log.w(TAG, "Фоновое обновление базы не удалось", e)
            }
        }.start()
    }

    private fun createPlatformProxy(): PlatformInterface {
        return Proxy.newProxyInstance(
            PlatformInterface::class.java.classLoader,
            arrayOf(PlatformInterface::class.java)
        ) { _, method, args ->
            when (method.name) {
                "autoDetectInterfaceControl" -> {
                    val fd = (args?.get(0) as? Number)?.toInt() ?: -1
                    if (fd >= 0) protect(fd)
                    null
                }
                "openTun" -> openTunInterface()
                "usePlatformAutoDetectInterfaceControl" -> true
                "usePlatformDefaultInterfaceMonitor" -> true
                "useProcFS" -> false
                "underNetworkExtension" -> false
                "includeAllNetworks" -> false
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as PlatformInterface
    }

    private fun openTunInterface(): Int {
        val builder = Builder()
            .setSession("GoogleAutoTunnel")
            .setMtu(1500)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")

        val targetPackages = Prefs.getTargetPackages(this)
        for (pkg in targetPackages) {
            try {
                builder.addAllowedApplication(pkg)
            } catch (e: Exception) {
                Log.w(TAG, "Пакет не найден: $pkg")
            }
        }

        tunInterface = builder.establish() ?: throw IllegalStateException("Нет VPN-разрешения")
        return tunInterface!!.fd
    }

    private fun stopTunnel() {
        if (!isRunning && boxService == null && tunInterface == null) return
        isRunning = false
        isReady = false
        mainHandler.removeCallbacks(usageWatcher)
        unregisterSystemWatchers()
        stopForeground(STOP_FOREGROUND_REMOVE)

        val serviceToClose = boxService
        val tunToClose = tunInterface
        boxService = null
        tunInterface = null

        Thread {
            try {
                serviceToClose?.close()
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка остановки boxService", e)
            }
            try {
                tunToClose?.close()
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка закрытия TUN", e)
            }
            stopSelf()
            Thread.sleep(200)
            Process.killProcess(Process.myPid())
        }.start()
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun startForegroundNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Google Auto-Tunnel",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, TunnelVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val switchIntent = Intent(this, TunnelVpnService::class.java).apply {
            action = ACTION_SWITCH_SERVER
        }
        val switchPendingIntent = PendingIntent.getService(
            this,
            1,
            switchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setContentTitle("Google Auto-Tunnel")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Сменить сервер", switchPendingIntent).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Остановить", stopPendingIntent).build()
            )
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }
}
