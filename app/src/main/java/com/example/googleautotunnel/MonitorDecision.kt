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
 *    ([Action.RELEASE]), и автостоп по таймеру уже не срабатывает;
 *  - в режиме Split Tunneling [SplitMode.EXCLUDE] список приложений — это исключения,
 *    а не триггер включения, поэтому монитор не трогает туннель вовсе.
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
     * @param splitMode режим Split Tunneling ([SplitMode]). В [SplitMode.EXCLUDE]
     *   [targetPackages] описывает исключения, а не приложения с VPN.
     * @param autoMonitorEnabled «Автозапуск при открытии приложений» ([Prefs]). Если
     *   пользователь его выключил, Спецвозможности ему не нужны: монитор ведёт себя
     *   как в exclude — отпускает свой туннель и больше его не трогает.
     */
    fun decide(
        eventPackage: String?,
        targetPackages: Set<String>,
        ignoredPackages: Set<String>,
        monitorActive: Boolean,
        tunnelRunning: Boolean,
        startedByMonitor: Boolean,
        splitMode: String = SplitMode.INCLUDE,
        autoMonitorEnabled: Boolean = true
    ): Action {
        // Автозапуск по приложениям выключен в настройках: окна не анализируем вовсе.
        // Работающий «свой» туннель отпускаем, чтобы таймер автостопа его не погасил.
        if (!autoMonitorEnabled) {
            return if (monitorActive) Action.RELEASE else Action.IGNORE
        }
        // В режиме exclude targetPackages — это исключения (весь телефон идёт через VPN).
        // Автоматически включать/выключать туннель по списку исключений нельзя.
        if (SplitMode.isExclude(splitMode)) {
            return if (monitorActive) Action.RELEASE else Action.IGNORE
        }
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
