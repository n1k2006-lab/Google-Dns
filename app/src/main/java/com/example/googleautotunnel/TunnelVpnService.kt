package com.example.googleautotunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.widget.Toast
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import java.io.File
import java.lang.reflect.Proxy

class TunnelVpnService : VpnService() {

    companion object {
        const val TAG = "TunnelVpnService"
        const val ACTION_START = "com.example.googleautotunnel.START"
        const val ACTION_STOP = "com.example.googleautotunnel.STOP"
        private const val CHANNEL_ID = "tunnel_channel"
        private const val NOTIFICATION_ID = 1001
        private const val CACHE_FILE_NAME = "singbox_config.json"
        private const val REFRESH_INTERVAL_MS = 30 * 60 * 1000L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isReady: Boolean = false
            private set
    }

    private var boxService: BoxService? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTunnel()
            ACTION_STOP -> stopTunnel()
        }
        return START_NOT_STICKY
    }

    private fun startTunnel() {
        if (isRunning) return
        isRunning = true
        isReady = false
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
                    cacheFile.writeText(result.configJson)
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
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка запуска libbox", e)
                mainHandler.post {
                    Toast.makeText(applicationContext, "Ошибка туннеля: ${e.message}", Toast.LENGTH_LONG).show()
                }
                stopTunnel()
            }
        }.start()
    }

    private fun refreshCacheInBackground(cacheFile: File) {
        Thread {
            try {
                val result = SubscriptionParser.fetchAndBuildConfig(
                    Prefs.getProxyUri(this),
                    Prefs.FALLBACK_SUB_URLS
                )
                cacheFile.writeText(result.configJson)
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
        isRunning = false
        isReady = false
        try {
            boxService?.close()
            boxService = null
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка остановки boxService", e)
        }
        try {
            tunInterface?.close()
            tunInterface = null
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка закрытия TUN", e)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }
}
