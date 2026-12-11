package com.example.googleautotunnel

/**
 * Чистое решение AppMonitorService: что делать с туннелем при смене активного окна.
 *
 * Логика вынесена из [AppMonitorService], потому что сам AccessibilityService на JVM не
 * поднять. Здесь нет Android API — только входные флаги, поэтому поведение покрыто
 * unit-тестами ([MonitorDecisionTest]).
 *
 * Главная задача — не рвать туннель:
 *  - системные окна и клавиатуры не считаются «ушли из приложения»;
 *  - туннель, запущенный вручную, монитор не выключает никогда;
 *  - если пользователь вручную переключил сервер, туннель перестаёт быть «своим»
 *    ([Action.RELEASE]), и автостоп по таймеру уже не срабатывает.
 */
object MonitorDecision {

    enum class Action {
        /** Не наше окно: ничего не меняем (в т.ч. не сбрасываем таймер автостопа). */
        IGNORE,

        /** Целевое приложение открыто, туннель ещё не запущен — поднять из монитора. */
        ENABLE,

        /** Целевое приложение открыто — оставить туннель и отменить автостоп. */
        KEEP,

        /** Ушли из целевого приложения — запланировать автостоп через задержку. */
        SCHEDULE_STOP,

        /** Туннель больше не принадлежит монитору — забыть его, ничего не выключая. */
        RELEASE
    }

    /**
     * @param eventPackage пакет окна из AccessibilityEvent (может быть null).
     * @param targetPackages приложения из настроек, для которых нужен VPN.
     * @param ignoredPackages системные окна + включённые клавиатуры.
     * @param monitorActive монитор уже поднял туннель и считает его своим.
     * @param tunnelRunning `TunnelVpnService.isRunning`.
     * @param startedByMonitor `TunnelVpnService.startedByMonitor`.
     */
    fun decide(
        eventPackage: String?,
        targetPackages: Set<String>,
        ignoredPackages: Set<String>,
        monitorActive: Boolean,
        tunnelRunning: Boolean,
        startedByMonitor: Boolean
    ): Action {
        if (eventPackage.isNullOrBlank()) return Action.IGNORE
        if (eventPackage in ignoredPackages) return Action.IGNORE

        if (eventPackage in targetPackages) {
            return when {
                // Пользователь запустил/переключил туннель сам: не перезапускаем его.
                // Если монитор успел поднять свой туннель — снимаем с него «свой» статус.
                tunnelRunning && !startedByMonitor ->
                    if (monitorActive) Action.RELEASE else Action.IGNORE
                // Монитор уже поднял этот туннель — просто продлеваем его жизнь.
                tunnelRunning && startedByMonitor -> Action.KEEP
                // Туннеля нет (в т.ч. упал, пока мы считали его своим) — запускаем заново.
                else -> Action.ENABLE
            }
        }

        // Пользователь ушёл из целевого приложения.
        if (!monitorActive) return Action.IGNORE
        // Туннель уже не наш: его выключили вручную или переключили сервер.
        if (!tunnelRunning || !startedByMonitor) return Action.RELEASE
        return Action.SCHEDULE_STOP
    }

    /** Сработал таймер автостопа: гасим только туннель, который поднял сам монитор. */
    fun shouldStopOnTimeout(tunnelRunning: Boolean, startedByMonitor: Boolean): Boolean =
        tunnelRunning && startedByMonitor
}
