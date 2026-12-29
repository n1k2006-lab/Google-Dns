package com.example.googleautotunnel

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager

/**
 * Включает per-app VPN при открытии целевого приложения и выключает его после ухода.
 *
 * Раньше здесь был жёсткий список клавиатур (`com.google.android.inputmethod.latin`,
 * `com.touchtype.swiftkey`): любая другая клавиатура или системный диалог выглядели как
 * «пользователь ушёл из приложения», и туннель обрывался при переключении окон. Теперь
 * пакеты включённых клавиатур читаются из [InputMethodManager] и обновляются периодически,
 * а решение принимает чистый [MonitorDecision] (покрыт JVM-тестами).
 */
class AppMonitorService : AccessibilityService() {

    companion object {
        private const val TAG = "AppMonitorService"

        /** Как часто перечитываем список включённых клавиатур. */
        private const val KEYBOARD_REFRESH_MS = 60_000L

        /**
         * Системные окна, которые не означают «пользователь ушёл из приложения»:
         * шторка/навигация, запросы разрешений, выбор файлов, интенты, диалог
         * подтверждения VPN и окно выбора Google-аккаунта поверх Gemini.
         *
         * Своего пакета здесь нет: он добавляется динамически по [packageName] при
         * построении [ignoredPackages], иначе имя приложения пришлось бы хардкодить.
         */
        private val SYSTEM_WINDOWS = setOf(
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.intentresolver",
            // Диалог «Разрешить подключение VPN?» поверх любого приложения.
            "com.android.vpndialogs",
            // Выбор Google-аккаунта (Google Play services) поверх Gemini.
            "com.google.android.gms",
            "android"
        )
    }

    private val handler = Handler(Looper.getMainLooper())

    /** Системные окна + сам VPN + пакеты включённых клавиатур (см. [refreshIgnoredPackages]). */
    @Volatile
    private var ignoredPackages: Set<String> = SYSTEM_WINDOWS

    /**
     * Кэш настроек: `TYPE_WINDOW_STATE_CHANGED` приходит на каждое окно, а разбор
     * `target_packages` (строка с переводами строк) на каждое событие — лишняя работа.
     * Обновляется в [onServiceConnected] и по [prefsListener].
     */
    @Volatile
    private var targetPackages: Set<String> = emptySet()

    @Volatile
    private var splitMode: String = SplitMode.DEFAULT

    @Volatile
    private var autoMonitorEnabled: Boolean = true

    private var prefsListenerRegistered = false

    /** Настройки меняются на экранах приложения: слушаем prefs, а не перечитываем их. */
    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshSettingsCache() }

    /** Монитор сам поднял туннель и пока считает его своим. */
    private var isTunnelActive = false

    private val stopRunnable = Runnable {
        if (!isTunnelActive) return@Runnable
        // Флаги снимаем до сброса isTunnelActive: в режиме v2rayNG «живость» туннеля
        // определяется именно этим флагом (своего isRunning у внешнего приложения нет).
        val tunnelRunning = vpnRunningForDecision()
        val startedByMonitor = vpnStartedByMonitorForDecision()
        isTunnelActive = false
        // Пока таймер тикал, пользователь мог сам переключить сервер или запустить VPN:
        // такой туннель не наш, выключать его нельзя.
        if (MonitorDecision.shouldStopOnTimeout(tunnelRunning, startedByMonitor)) {
            setTunnelState(enable = false)
        }
    }

    private val keyboardRefreshRunnable = object : Runnable {
        override fun run() {
            refreshIgnoredPackages()
            handler.postDelayed(this, KEYBOARD_REFRESH_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Клавиатура могла быть включена/обновлена до старта сервиса.
        refreshIgnoredPackages()
        refreshSettingsCache()
        registerPrefsListener()
        handler.removeCallbacks(keyboardRefreshRunnable)
        handler.postDelayed(keyboardRefreshRunnable, KEYBOARD_REFRESH_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()

        val action = MonitorDecision.decide(
            eventPackage = pkg,
            // Значения из кэша: prefs не разбираются на каждое событие доступности.
            targetPackages = targetPackages,
            ignoredPackages = ignoredPackages,
            monitorActive = isTunnelActive,
            tunnelRunning = vpnRunningForDecision(),
            startedByMonitor = vpnStartedByMonitorForDecision(),
            // В режиме EXCLUDE список приложений — исключения, а не триггер:
            // монитор не должен включать/выключать туннель при входе в них.
            splitMode = splitMode,
            // «Автозапуск при открытии приложений» можно выключить: тогда Спецвозможности
            // не нужны, а VPN поднимают вручную / плиткой / ярлыком Gemini.
            autoMonitorEnabled = autoMonitorEnabled
        )

        when (action) {
            MonitorDecision.Action.IGNORE -> Unit
            MonitorDecision.Action.ENABLE -> {
                handler.removeCallbacks(stopRunnable)
                isTunnelActive = true
                setTunnelState(enable = true, fromMonitor = true)
            }
            MonitorDecision.Action.KEEP -> handler.removeCallbacks(stopRunnable)
            MonitorDecision.Action.SCHEDULE_STOP -> {
                // Задержка из настроек: 5/15/30/60 секунд вместо жёстких 1.5 сек.
                handler.removeCallbacks(stopRunnable)
                handler.postDelayed(stopRunnable, Prefs.getMonitorStopDelayMs(this))
            }
            MonitorDecision.Action.RELEASE -> {
                handler.removeCallbacks(stopRunnable)
                isTunnelActive = false
            }
        }
    }

    /**
     * Обновляет кэш игнорируемых пакетов: системные окна + собственный пакет + все
     * включённые клавиатуры. Вызывается при старте сервиса и раз в минуту; при ошибке
     * остаётся прежний кэш, поэтому туннель не начнёт рваться из-за сбоя InputMethodManager.
     */
    private fun refreshIgnoredPackages() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val keyboards = try {
            imm?.enabledInputMethodList.orEmpty().mapNotNull { it.packageName }
        } catch (e: Exception) {
            AppLog.w(TAG, "Не удалось прочитать список клавиатур", e)
            return
        }
        // Свой UI исключается всегда: открытие настроек/списка серверов не означает
        // «пользователь ушёл из Gemini». Пакет берём динамически, без хардкода.
        ignoredPackages = SYSTEM_WINDOWS + packageName + keyboards
    }

    /** Перечитывает настройки в кэш: старт сервиса и любое изменение prefs. */
    private fun refreshSettingsCache() {
        targetPackages = Prefs.getTargetPackages(this)
        splitMode = Prefs.getSplitMode(this)
        autoMonitorEnabled = Prefs.isAutoMonitorEnabled(this)
    }

    private fun registerPrefsListener() {
        if (prefsListenerRegistered) return
        Prefs.sharedPreferences(this).registerOnSharedPreferenceChangeListener(prefsListener)
        prefsListenerRegistered = true
    }

    private fun unregisterPrefsListener() {
        if (!prefsListenerRegistered) return
        Prefs.sharedPreferences(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        prefsListenerRegistered = false
    }

    /**
     * Режим v2rayNG управляется широковещательными командами: у него нет ни
     * `TunnelVpnService.isRunning`, ни `startedByMonitor`. Пока монитор считает внешний
     * VPN своим (`isTunnelActive`), для решений он «запущен монитором».
     */
    private fun vpnRunningForDecision(): Boolean =
        if (Prefs.getMode(this) == Prefs.MODE_V2RAYNG) isTunnelActive else TunnelVpnService.isRunning

    private fun vpnStartedByMonitorForDecision(): Boolean =
        if (Prefs.getMode(this) == Prefs.MODE_V2RAYNG) isTunnelActive
        else TunnelVpnService.startedByMonitor

    private fun setTunnelState(enable: Boolean, fromMonitor: Boolean = false) {
        val mode = Prefs.getMode(this)
        AppLog.i(TAG, "Переключение туннеля: enable=$enable, mode=$mode, fromMonitor=$fromMonitor")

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
                AppLog.e(TAG, "Не удалось отправить команду v2rayNG", e)
            }
        } else {
            val intent = Intent(this, TunnelVpnService::class.java).apply {
                action = if (enable) TunnelVpnService.ACTION_START else TunnelVpnService.ACTION_STOP
                // Автозапуск помечаем, чтобы TunnelVpnService знал: этот туннель можно
                // выключить при уходе из приложения (ручной не трогаем).
                if (enable && fromMonitor) {
                    putExtra(TunnelVpnService.EXTRA_STARTED_BY_MONITOR, true)
                }
            }
            try {
                if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (e: Exception) {
                AppLog.e(TAG, "Не удалось переключить TunnelVpnService", e)
            }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(stopRunnable)
        val wasActive = isTunnelActive
        val tunnelRunning = vpnRunningForDecision()
        val startedByMonitor = vpnStartedByMonitorForDecision()
        isTunnelActive = false
        if (wasActive && MonitorDecision.shouldStopOnTimeout(tunnelRunning, startedByMonitor)) {
            setTunnelState(enable = false)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopRunnable)
        handler.removeCallbacks(keyboardRefreshRunnable)
        unregisterPrefsListener()
        super.onDestroy()
    }
}
