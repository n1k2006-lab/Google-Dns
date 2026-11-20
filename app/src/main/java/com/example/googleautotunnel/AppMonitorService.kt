package com.example.googleautotunnel

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent

class AppMonitorService : AccessibilityService() {

    companion object {
        private const val TAG = "AppMonitorService"
        private const val STOP_DELAY_MS = 1500L
    }

    private val ignoredPackages = setOf(
        "com.android.systemui",
        "com.google.android.inputmethod.latin",
        "com.hihonor.android.launcher",
        "com.huawei.android.launcher",
        "com.touchtype.swiftkey",
        "com.example.googleautotunnel"
    )

    private val handler = Handler(Looper.getMainLooper())
    private var isTunnelActive = false

    private val stopRunnable = Runnable {
        if (isTunnelActive) {
            setTunnelState(enable = false)
            isTunnelActive = false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        if (pkg in ignoredPackages) return

        val targets = Prefs.getTargetPackages(this)
        val shouldEnable = pkg in targets

        if (shouldEnable) {
            handler.removeCallbacks(stopRunnable)
            if (!isTunnelActive) {
                setTunnelState(enable = true)
                isTunnelActive = true
            }
        } else if (isTunnelActive) {
            // Задержка 1.5 сек, чтобы случайные системные окна не дёргали туннель
            handler.removeCallbacks(stopRunnable)
            handler.postDelayed(stopRunnable, STOP_DELAY_MS)
        }
    }

    private fun setTunnelState(enable: Boolean) {
        val mode = Prefs.getMode(this)
        Log.i(TAG, "Переключение туннеля: enable=$enable, mode=$mode")

        if (mode == Prefs.MODE_V2RAYNG) {
            val action = if (enable) {
                "com.v2ray.ang.action.START_SERVICE"
            } else {
                "com.v2ray.ang.action.STOP_SERVICE"
            }
            val intent = Intent(action).apply {
                setPackage("com.v2ray.ang")
            }
            try {
                sendBroadcast(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось отправить команду v2rayNG", e)
            }
        } else {
            val intent = Intent(this, TunnelVpnService::class.java).apply {
                action = if (enable) TunnelVpnService.ACTION_START else TunnelVpnService.ACTION_STOP
            }
            try {
                if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось переключить TunnelVpnService", e)
            }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(stopRunnable)
        if (isTunnelActive) {
            setTunnelState(enable = false)
            isTunnelActive = false
        }
    }
}
