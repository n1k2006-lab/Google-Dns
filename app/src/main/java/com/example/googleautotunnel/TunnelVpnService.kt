package com.example.googleautotunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log

class TunnelVpnService : VpnService() {

    companion object {
        const val TAG = "TunnelVpnService"
        const val ACTION_START = "com.example.googleautotunnel.START"
        const val ACTION_STOP = "com.example.googleautotunnel.STOP"
        private const val CHANNEL_ID = "tunnel_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var tunInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTunnel()
            ACTION_STOP -> stopTunnel()
        }
        return START_NOT_STICKY
    }

    private fun startTunnel() {
        if (isRunning) return

        startForegroundNotification()

        try {
            val builder = Builder()
                .setSession("GoogleAutoTunnel")
                .setMtu(1500)
                .addAddress("172.19.0.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")

            // Жёстко ограничиваем туннель только целевыми пакетами (Google / Gemini).
            // Binance, банки и остальные приложения идут напрямую.
            val targetPackages = Prefs.getTargetPackages(this)
            for (pkg in targetPackages) {
                try {
                    builder.addAllowedApplication(pkg)
                } catch (e: Exception) {
                    Log.w(TAG, "Пакет не установлен: $pkg")
                }
            }

            tunInterface = builder.establish()
            if (tunInterface == null) {
                Log.e(TAG, "VPN разрешение не выдано")
                stopTunnel()
                return
            }

            isRunning = true
            val proxyUri = Prefs.getProxyUri(this)
            Log.i(TAG, "TUN интерфейс поднят (fd=${tunInterface?.fd}), proxyUri задан: ${proxyUri.isNotEmpty()}")

            // При подключении libbox.aar сюда передаётся tunInterface!!.fd и JSON-конфиг sing-box.
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка запуска туннеля", e)
            stopTunnel()
        }
    }

    private fun stopTunnel() {
        isRunning = false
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

    private fun startForegroundNotification() {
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
            .setContentTitle("Google Auto-Tunnel активен")
            .setContentText("Туннель работает только для выбранных приложений")
            .setSmallIcon(R.drawable.ic_tunnel)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }
}
