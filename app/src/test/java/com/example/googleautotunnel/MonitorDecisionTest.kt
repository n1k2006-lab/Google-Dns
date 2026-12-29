package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Поведение монитора приложений: когда включать VPN, когда игнорировать окно и когда
 * планировать автостоп.
 *
 * Сам `AppMonitorService` (AccessibilityService) на JVM не поднять, поэтому вся логика
 * решения вынесена в [MonitorDecision]. Здесь проверяются сценарии переключения окон,
 * динамических клавиатур и ручного запуска туннеля — именно они раньше рвали VPN.
 */
class MonitorDecisionTest {

    private val targets = setOf("com.google.android.apps.bard")
    private val ignore = setOf("com.android.systemui", "com.example.googleautotunnel")

    private fun decide(
        eventPackage: String?,
        monitorActive: Boolean = false,
        tunnelRunning: Boolean = false,
        startedByMonitor: Boolean = false,
        ignoredPackages: Set<String> = ignore,
        splitMode: String = SplitMode.INCLUDE,
        autoMonitorEnabled: Boolean = true
    ) = MonitorDecision.decide(
        eventPackage = eventPackage,
        targetPackages = targets,
        ignoredPackages = ignoredPackages,
        monitorActive = monitorActive,
        tunnelRunning = tunnelRunning,
        startedByMonitor = startedByMonitor,
        splitMode = splitMode,
        autoMonitorEnabled = autoMonitorEnabled
    )

    @Test
    fun targetAppEnablesTunnelWhenNothingRuns() {
        assertEquals(
            MonitorDecision.Action.ENABLE,
            decide("com.google.android.apps.bard")
        )
    }

    @Test
    fun targetAppDoesNotRestartTunnelStartedByUser() {
        assertEquals(
            "ручной туннель при открытии Gemini не перезапускаем и не присваиваем",
            MonitorDecision.Action.IGNORE,
            decide("com.google.android.apps.bard", tunnelRunning = true, startedByMonitor = false)
        )
    }

    @Test
    fun targetAppKeepsTunnelAlreadyStartedByMonitor() {
        assertEquals(
            MonitorDecision.Action.KEEP,
            decide(
                "com.google.android.apps.bard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true
            )
        )
    }

    @Test
    fun leavingTargetSchedulesStopForMonitorTunnel() {
        assertEquals(
            MonitorDecision.Action.SCHEDULE_STOP,
            decide(
                "com.android.chrome",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true
            )
        )
    }

    @Test
    fun leavingTargetReleasesTunnelThatUserTookOver() {
        // Пользователь вручную переключил сервер: сервис сбросил startedByMonitor.
        assertEquals(
            "туннель, переключённый вручную, автостопом не гасим",
            MonitorDecision.Action.RELEASE,
            decide(
                "com.android.chrome",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = false
            )
        )
    }

    @Test
    fun leavingTargetReleasesTunnelStoppedByUser() {
        // VPN выключили из плитки/уведомления: запланированный автостоп уже не нужен.
        assertEquals(
            MonitorDecision.Action.RELEASE,
            decide("com.android.chrome", monitorActive = true, tunnelRunning = false)
        )
    }

    @Test
    fun unknownWindowIgnoredWhenMonitorIdle() {
        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide("com.android.chrome", tunnelRunning = false)
        )
    }

    @Test
    fun systemWindowsNeverTriggerStop() {
        for (pkg in SYSTEM_WINDOWS) {
            assertEquals(
                "системное окно $pkg не должно считаться уходом из приложения",
                MonitorDecision.Action.IGNORE,
                decide(
                    pkg,
                    monitorActive = true,
                    tunnelRunning = true,
                    startedByMonitor = true,
                    ignoredPackages = SYSTEM_WINDOWS
                )
            )
        }
    }

    @Test
    fun keyboardPackagesFromInputMethodManagerAreIgnored() {
        // Клавиатура подгружается динамически: в кэш попадает любой включённый IME.
        val withKeyboard = SYSTEM_WINDOWS + "com.samsung.android.honeyboard"

        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide(
                "com.samsung.android.honeyboard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                ignoredPackages = withKeyboard
            )
        )
        // А без кэша это обычное окно и оно планирует автостоп.
        assertEquals(
            MonitorDecision.Action.SCHEDULE_STOP,
            decide(
                "com.samsung.android.honeyboard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                ignoredPackages = SYSTEM_WINDOWS
            )
        )
    }

    @Test
    fun nullOrEmptyWindowIsIgnored() {
        assertEquals(MonitorDecision.Action.IGNORE, decide(null))
        assertEquals(MonitorDecision.Action.IGNORE, decide(""))
        assertEquals(MonitorDecision.Action.IGNORE, decide("   "))
    }

    @Test
    fun timeoutStopsOnlyTunnelStartedByMonitor() {
        assertTrue(MonitorDecision.shouldStopOnTimeout(tunnelRunning = true, startedByMonitor = true))
        assertFalse(
            "туннель, запущенный вручную, по таймеру не выключаем",
            MonitorDecision.shouldStopOnTimeout(tunnelRunning = true, startedByMonitor = false)
        )
        assertFalse(
            "если туннель уже остановлен, повторный STOP не нужен",
            MonitorDecision.shouldStopOnTimeout(tunnelRunning = false, startedByMonitor = true)
        )
    }

    @Test
    fun manualTunnelSurvivesFullVisitToTargetApp() {
        // Открыли Gemini: туннель уже поднят пользователем — ничего не делаем.
        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide("com.google.android.apps.bard", tunnelRunning = true, startedByMonitor = false)
        )
        // Вернулись в другое приложение: монитор ничего не запускал, значит и не гасит.
        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide("com.android.chrome", tunnelRunning = true, startedByMonitor = false)
        )
    }

    @Test
    fun monitorTunnelSurvivesSystemKeyboardAndBackToTarget() {
        // Монитор поднял VPN в Gemini.
        assertEquals(MonitorDecision.Action.ENABLE, decide("com.google.android.apps.bard"))
        // Клавиатура открылась — таймер не запускается.
        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide(
                "com.google.android.inputmethod.latin",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                ignoredPackages = SYSTEM_WINDOWS + "com.google.android.inputmethod.latin"
            )
        )
        // Вернулись в Gemini — таймер отменяется.
        assertEquals(
            MonitorDecision.Action.KEEP,
            decide(
                "com.google.android.apps.bard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true
            )
        )
    }

    @Test
    fun targetRestartsTunnelThatDiedWhileMonitorWasActive() {
        // VPN выключили извне, пока монитор считал туннель своим: при возврате в Gemini
        // его нужно поднять снова, а не «оставить как есть».
        assertEquals(
            MonitorDecision.Action.ENABLE,
            decide("com.google.android.apps.bard", monitorActive = true, tunnelRunning = false)
        )
    }

    @Test
    fun targetReleasesStaleMonitorFlagWhenUserTookOverTunnel() {
        assertEquals(
            MonitorDecision.Action.RELEASE,
            decide(
                "com.google.android.apps.bard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = false
            )
        )
    }

    /**
     * Режим EXCLUDE: в target_packages лежат ИСКЛЮЧЁННЫЕ приложения (весь телефон,
     * кроме выбранных, идёт через VPN). Раньше монитор принимал их за триггер и
     * включал туннель при входе в исключённое приложение — и выключал при выходе.
     */
    @Test
    fun excludeModeIgnoresExcludedPackageInsteadOfEnabling() {
        assertEquals(
            "в exclude-режиме вход в исключённое приложение не поднимает VPN",
            MonitorDecision.Action.IGNORE,
            decide("com.google.android.apps.bard", splitMode = SplitMode.EXCLUDE)
        )
    }

    @Test
    fun excludeModeReleasesMonitorTunnelOnWindowChange() {
        // Режим переключили на EXCLUDE, пока монитор считал туннель своим:
        // при смене окна он отпускает туннель и не ставит таймер остановки.
        assertEquals(
            "в exclude-режиме монитор отпускает туннель, а не планирует автостоп",
            MonitorDecision.Action.RELEASE,
            decide(
                "com.android.chrome",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                splitMode = SplitMode.EXCLUDE
            )
        )
        // Даже переход в само исключённое приложение ничего не меняет.
        assertEquals(
            MonitorDecision.Action.RELEASE,
            decide(
                "com.google.android.apps.bard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                splitMode = SplitMode.EXCLUDE
            )
        )
    }

    /**
     * «Автозапуск при открытии приложений» выключен: Спецвозможности пользователю не
     * нужны, VPN он поднимает вручную / плиткой / ярлыком Gemini. Монитор не должен
     * ни включать туннель, ни ставить таймер автостопа.
     */
    @Test
    fun disabledAutoMonitorIgnoresTargetApp() {
        assertEquals(
            "при выключенном автозапуске вход в Gemini VPN не поднимает",
            MonitorDecision.Action.IGNORE,
            decide("com.google.android.apps.bard", autoMonitorEnabled = false)
        )
        assertEquals(
            MonitorDecision.Action.IGNORE,
            decide(
                "com.google.android.apps.bard",
                tunnelRunning = true,
                startedByMonitor = true,
                autoMonitorEnabled = false
            )
        )
    }

    @Test
    fun disabledAutoMonitorReleasesMonitorTunnel() {
        // Пользователь выключил автозапуск, пока монитор считал туннель своим:
        // при смене окна он отпускает туннель, а не планирует автостоп.
        assertEquals(
            MonitorDecision.Action.RELEASE,
            decide(
                "com.android.chrome",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                autoMonitorEnabled = false
            )
        )
        assertEquals(
            MonitorDecision.Action.RELEASE,
            decide(
                "com.google.android.apps.bard",
                monitorActive = true,
                tunnelRunning = true,
                startedByMonitor = true,
                autoMonitorEnabled = false
            )
        )
    }

    private companion object {
        /** Системные окна, которые не считаются уходом из приложения. */
        val SYSTEM_WINDOWS = setOf(
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.intentresolver",
            // Диалог подтверждения VPN и окно выбора Google-аккаунта поверх Gemini.
            "com.android.vpndialogs",
            "com.google.android.gms",
            "android",
            // Свой UI монитор добавляет динамически по packageName.
            "com.example.googleautotunnel"
        )
    }
}
