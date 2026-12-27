package com.example.googleautotunnel

/**
 * Watchdog связности текущего узла: решает, менять ли сервер после провала пробы.
 *
 * Одна неудачная проба ничего не значит (мобильная сеть моргнула, узел ответил
 * позже таймаута), поэтому переключение происходит только после
 * [FAILURE_THRESHOLD] сбоев подряд и не чаще, чем раз в [SWITCH_COOLDOWN_MS].
 * Отдельно защищаемся от «ложных» переключений:
 *  - без физического интернета (мобильная сеть пропала, идёт переключение
 *    Wi-Fi ↔ 4G) узел не виноват — счётчик не растёт;
 *  - закреплённый сервер ([TunnelVpnService.KEY_PIN_NODE]) не трогаем;
 *  - во время скана Gemini узлы переключает сам сканер — не мешаем.
 *
 * Класс без Android API: время приходит параметром `nowMs`, поэтому поведение
 * полностью покрыто JVM-тестами ([ConnectivityWatchdogTest]).
 */
class ConnectivityWatchdog {

    /** Что делать с текущим узлом после очередной пробы. */
    enum class Decision {
        /** Узел оставляем: либо он жив, либо для переключения нет оснований. */
        KEEP,

        /** Узел стабильно не отвечает — выбрать следующий рабочий сервер. */
        SWITCH_NODE
    }

    companion object {
        /** Сколько проб подряд должно провалиться, чтобы считать узел мёртвым. */
        const val FAILURE_THRESHOLD = 3

        /** Пауза между автопереключениями: чаще сервер не меняем (шторм сбоев). */
        const val SWITCH_COOLDOWN_MS = 45_000L
    }

    /** Сколько проб подряд уже провалилось (при живом физическом интернете). */
    @Volatile
    var consecutiveFailures: Int = 0
        private set

    /** Когда последний раз автоматически переключали узел (0 — ещё не переключали). */
    @Volatile
    var lastSwitchAt: Long = 0L
        private set

    /**
     * Результат одной пробы текущего узла (`clashApi.measureDelay("proxy")`).
     *
     * @param success проба дошла до сервера за таймаут.
     * @param hasPhysicalInternet есть активная физическая сеть (Wi-Fi/мобильная).
     * @param pinMode сервер закреплён пользователем — автопереключение запрещено.
     * @param scanActive идёт скан Gemini: он сам меняет узлы через probe-селектор.
     * @param nowMs текущее время в миллисекундах (монотонное — для cooldown хватает).
     */
    fun onProbeResult(
        success: Boolean,
        hasPhysicalInternet: Boolean,
        pinMode: Boolean,
        scanActive: Boolean,
        nowMs: Long
    ): Decision {
        if (success) {
            // Узел ответил: любые прежние сбои были случайными.
            consecutiveFailures = 0
            return Decision.KEEP
        }
        // Пропал интернет или идёт переключение сетей: узел не виноват, счётчик не трогаем.
        if (!hasPhysicalInternet) return Decision.KEEP
        // Закреплённый сервер не трогаем, во время скана не мешаем.
        if (pinMode || scanActive) return Decision.KEEP

        consecutiveFailures++
        if (consecutiveFailures < FAILURE_THRESHOLD) return Decision.KEEP
        // Узел «мёртв», но недавно уже переключались: ждём, пока новый узел прогреется.
        if (lastSwitchAt > 0L && nowMs - lastSwitchAt < SWITCH_COOLDOWN_MS) return Decision.KEEP

        consecutiveFailures = 0
        lastSwitchAt = nowMs
        return Decision.SWITCH_NODE
    }

    /**
     * Ручная смена узла, смена физической сети и остановка туннеля: счётчик сбоев и
     * cooldown начинаются с нуля — новому узлу/сети нужно дать шанс.
     */
    fun reset() {
        consecutiveFailures = 0
        lastSwitchAt = 0L
    }
}
