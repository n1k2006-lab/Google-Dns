package com.example.googleautotunnel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Единое «живое» состояние туннеля: один снимок вместо слепых поллингов.
 *
 * Раньше плитка быстрых настроек, виджет и ярлык Gemini знали только два флага
 * ([TunnelVpnService.isRunning] / [TunnelVpnService.isReady]) и поэтому показывали «ON/OFF»
 * без деталей, а ярлык Gemini каждые 150 мс опрашивал `isReady` в цикле — при неудачном
 * запуске пользователь 7 секунд смотрел на пустой экран.
 *
 * Теперь [TunnelVpnService] публикует сюда всё, что важно интерфейсу: фазу запуска,
 * текущий узел, страну, вердикт Gemini, пинг, скорость и прогресс скана. UI подписывается
 * на [state] и перерисовывается событием, а не таймером.
 *
 * Пишет только сервис (один писатель — гонок нет), читают плитка, виджет и Activity.
 * Класс не зависит от Android API, поэтому его проверяют JVM-тесты ([TunnelStateTest]).
 */
object TunnelState {

    /** Фаза туннеля. Совпадает по смыслу с [TunnelLifecycle.State]. */
    enum class Phase { STOPPED, STARTING, RUNNING }

    /**
     * Полный снимок состояния. Значения по умолчанию описывают «туннель выключен»:
     * пинг и скорости отрицательные — «измерения ещё не было», а не «ноль байт».
     */
    data class Snapshot(
        val state: Phase = Phase.STOPPED,
        val isReady: Boolean = false,
        /** Тег текущего узла Clash API (например, `DE-1a2b3c4d`). */
        val currentNode: String = "",
        /** ISO-код реальной страны выхода; null — ещё не проверена. */
        val countryCode: String? = null,
        /** Готовая подпись страны: «🇩🇪 Германия». */
        val countryLabel: String = "",
        val geminiStatus: GeminiRegions.Status = GeminiRegions.Status.UNKNOWN,
        /** Вердикт получен от самой страницы gemini.google.com, а не от гео-IP. */
        val pageVerified: Boolean = false,
        /** Пинг узла, мс; -1 — не измерен. */
        val pingMs: Int = -1,
        /** Скорость приёма, байт/с; -1 — Clash API недоступен. */
        val rxBytesPerSec: Long = -1L,
        /** Скорость отдачи, байт/с; -1 — Clash API недоступен. */
        val txBytesPerSec: Long = -1L,
        val nodeCount: Int = 0,
        val scanActive: Boolean = false,
        val scanChecked: Int = 0,
        val scanTotal: Int = 0,
        val scanOk: Int = 0,
        /** Последняя ошибка запуска/проверки — её показывает ярлык Gemini. */
        val lastError: String? = null,
        /**
         * Включён режим «Только Smart DNS»: `currentNode` — адрес DNS
         * (`https://xbox-dns.ru/dns-query`), а не тег узла вида `DE-1a2b3c4d`.
         */
        val smartDnsMode: Boolean = false,
        /** Имя выбранного Smart DNS для плитки, виджета и шторки («Xbox DNS (DoH)»). */
        val currentNodeLabel: String = ""
    )

    private val live = MutableStateFlow(Snapshot())

    /** Поток снимков для подписки из UI (плитка, виджет, ярлык Gemini). */
    val state: StateFlow<Snapshot> = live.asStateFlow()

    /**
     * Версия кэша стран — отдельный поток, а не поле [Snapshot]: экран серверов
     * перерисовывается по событию записи кэша, а главная и ярлык Gemini не получают
     * лишних обновлений (и равенство снимков в [TunnelStateTest] не ломается).
     */
    private val cacheVersionFlow = MutableStateFlow(0L)

    /** Счётчик обновлений кэша стран: на него подписан только [ServersFragment]. */
    val cacheVersion: StateFlow<Long> = cacheVersionFlow.asStateFlow()

    /** Кэш стран записан сервисом: экран серверов перечитает его без опроса по таймеру. */
    fun notifyCacheUpdated() {
        cacheVersionFlow.update { it + 1L }
    }

    /** Текущий снимок без подписки (плитка и виджет спрашивают его при перерисовке). */
    fun snapshot(): Snapshot = live.value

    /**
     * Атомарное изменение снимка: несколько потоков сервиса (скан, монитор, смена узла)
     * не теряют чужие поля — каждый правит только свои.
     */
    fun update(block: (Snapshot) -> Snapshot) {
        live.update(block)
    }

    /** Туннель начал подниматься: прежние пинг/скорости/страна больше не актуальны. */
    fun starting(nodeCount: Int = 0) = update { previous ->
        Snapshot(
            state = Phase.STARTING,
            nodeCount = if (nodeCount > 0) nodeCount else previous.nodeCount
        )
    }

    /** libbox поднят, TUN создан: туннель реально работает. */
    fun ready() = update { it.copy(state = Phase.RUNNING, isReady = true, lastError = null) }

    /** Туннель выключен: снимок возвращается к значениям по умолчанию. */
    fun stopped() = update { Snapshot() }

    /**
     * Сменился узел (или обновился его вердикт).
     *
     * [delayMs] <= 0 — пинг неизвестен: при смене узла прежнее значение сбрасывается,
     * иначе плитка показывала бы пинг старого сервера рядом с новым флагом.
     *
     * В режиме «Только Smart DNS» [node] — адрес DNS-сервера, [smartDnsMode] поднимает
     * нейтральный маркер вместо флага страны, а [nodeLabel] даёт человеческое имя
     * («Xbox DNS (DoH)»): разбирать `https://xbox-dns.ru/...` как тег узла нельзя.
     */
    fun nodeChanged(
        node: String,
        country: String? = null,
        geminiStatus: GeminiRegions.Status = GeminiRegions.Status.UNKNOWN,
        pageVerified: Boolean = false,
        delayMs: Int = -1,
        smartDnsMode: Boolean = false,
        nodeLabel: String = ""
    ) = update { previous ->
        previous.copy(
            currentNode = node,
            countryCode = country,
            countryLabel = if (country != null) GeminiRegions.label(country) else "",
            geminiStatus = geminiStatus,
            pageVerified = pageVerified,
            smartDnsMode = smartDnsMode,
            currentNodeLabel = nodeLabel,
            pingMs = when {
                delayMs > 0 -> delayMs
                node != previous.currentNode -> -1
                else -> previous.pingMs
            }
        )
    }

    /** Пинг активного узла из тика [TunnelVpnService.startProMonitor]. */
    fun ping(delayMs: Int) = update { it.copy(pingMs = delayMs) }

    /** Скорости из тика [TunnelVpnService.startProMonitor]. */
    fun traffic(rxBytesPerSec: Long, txBytesPerSec: Long) = update {
        it.copy(rxBytesPerSec = rxBytesPerSec, txBytesPerSec = txBytesPerSec)
    }

    /** Проверка Gemini началась (полный проход или обычный скан). */
    fun scanStarted(total: Int = 0) = update {
        it.copy(scanActive = true, scanChecked = 0, scanTotal = total, scanOk = 0)
    }

    /** Прогресс скана: сколько серверов проверено и сколько из них подошло. */
    fun scanProgress(checked: Int, total: Int, ok: Int) = update {
        it.copy(scanActive = true, scanChecked = checked, scanTotal = total, scanOk = ok)
    }

    /** Проверка закончилась (в том числе отменой по остановке VPN). */
    fun scanFinished() = update { it.copy(scanActive = false) }

    /** Ошибка запуска или проверки: её видно в ярлыке Gemini и в логах. */
    fun failure(message: String?) = update { it.copy(lastError = message) }

    /** Количество узлов в подписке (для подписи уведомления и диалога). */
    fun nodeCount(count: Int) = update { it.copy(nodeCount = count) }

    /**
     * Реальная фаза с учётом флагов сервиса.
     *
     * Снимок живёт в памяти процесса: если сервис поднялся до создания снимка (или процесс
     * UI проснулся позже), флаги сервиса — более достоверный источник, чем пустой снимок.
     */
    fun effectivePhase(
        snapshot: Snapshot,
        serviceRunning: Boolean,
        serviceReady: Boolean = false
    ): Phase = when {
        serviceReady || snapshot.isReady || snapshot.state == Phase.RUNNING -> Phase.RUNNING
        serviceRunning || snapshot.state == Phase.STARTING -> Phase.STARTING
        else -> Phase.STOPPED
    }

    /** Нейтральный маркер режима «Только Smart DNS»: страны выхода у DNS-сервера нет. */
    const val SMART_DNS_FLAG = "🌐"

    /**
     * Флаг страны для плитки и виджета: «🇩🇪»; неизвестная страна — «🌍».
     *
     * В режиме «Только Smart DNS» возвращается нейтральный [SMART_DNS_FLAG]:
     * `currentNode` там — адрес вида `https://xbox-dns.ru/dns-query`, и разбор его
     * как ISO-кода страны дал бы битую пару региональных индикаторов.
     */
    fun flag(snapshot: Snapshot): String {
        if (snapshot.smartDnsMode) return SMART_DNS_FLAG
        val code = snapshot.countryCode
        return if (code != null) GeminiRegions.flagOf(code) else "🌍"
    }

    /** «🇩🇪 64 мс» / «🇩🇪» / «🌍 64 мс» — компактная подпись для плитки и виджета. */
    fun locationPing(snapshot: Snapshot): String {
        val flag = flag(snapshot)
        return if (snapshot.pingMs > 0) "$flag ${snapshot.pingMs} мс" else flag
    }

    /** Подпись плитки быстрых настроек (Android 10+): «Выкл» / «Подключение...» / «🇩🇪 64 мс». */
    fun tileSubtitle(
        snapshot: Snapshot,
        phase: Phase = effectivePhase(snapshot, false, false)
    ): String = when (phase) {
        Phase.STOPPED -> "Выкл"
        Phase.STARTING -> "Подключение..."
        Phase.RUNNING -> locationPing(snapshot)
    }

    /** Подпись виджета: «OFF» / «🇩🇪 64 мс» — коротко, чтобы влезло в ячейку 1×1. */
    fun widgetStatus(
        snapshot: Snapshot,
        phase: Phase = effectivePhase(snapshot, false, false)
    ): String = when (phase) {
        Phase.STOPPED -> "OFF"
        Phase.STARTING -> "Подключение..."
        Phase.RUNNING -> locationPing(snapshot)
    }

    /** Вторая строка виджета: вердикт Gemini и скорость приёма. */
    fun widgetDetail(
        snapshot: Snapshot,
        phase: Phase = effectivePhase(snapshot, false, false)
    ): String {
        if (phase != Phase.RUNNING) return "VPN"
        val gemini = if (snapshot.geminiStatus == GeminiRegions.Status.UNKNOWN) "" else geminiMark(snapshot.geminiStatus)
        val speed = if (snapshot.rxBytesPerSec >= 0) "↓ ${formatSpeed(snapshot.rxBytesPerSec)}" else ""
        return listOf(gemini, speed).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "VPN" }
    }

    /** Короткая метка вердикта Gemini: ✅ / 🚫 / ❔. */
    fun geminiMark(status: GeminiRegions.Status): String = when (status) {
        GeminiRegions.Status.OK -> "✅"
        GeminiRegions.Status.UNSUPPORTED -> "🚫"
        GeminiRegions.Status.UNKNOWN -> "❔"
    }

    /**
     * Живой статус карточки ярлыка Gemini: «Подключаю Gemini VPN...» сменяется реальным шагом
     * (скан, готовность, ошибка), а не висит одной строкой все 7 секунд.
     */
    fun launcherStatus(
        snapshot: Snapshot,
        phase: Phase = effectivePhase(snapshot, false, false)
    ): String = when {
        phase == Phase.RUNNING -> {
            val gemini = when (snapshot.geminiStatus) {
                GeminiRegions.Status.OK -> " · Gemini ✅"
                GeminiRegions.Status.UNSUPPORTED -> " · Gemini 🚫"
                GeminiRegions.Status.UNKNOWN -> ""
            }
            if (snapshot.smartDnsMode) {
                // У DNS-сервера нет страны: показываем имя и пинг, без флага.
                val name = snapshot.currentNodeLabel.ifEmpty { snapshot.currentNode }
                    .ifEmpty { "Smart DNS" }
                val ping = if (snapshot.pingMs > 0) " · ${snapshot.pingMs} мс" else ""
                "Готово: $name$ping$gemini"
            } else {
                "Готово: ${locationPing(snapshot)}$gemini"
            }
        }
        snapshot.scanActive && snapshot.scanTotal > 0 ->
            "Проверяю Gemini: ${snapshot.scanChecked}/${snapshot.scanTotal}"
        snapshot.lastError != null -> "Ошибка: ${snapshot.lastError}"
        phase == Phase.STARTING -> "Запускаю туннель..."
        else -> "Ожидаю запуск туннеля..."
    }

    /** Скорость в человеческом виде; отрицательное значение — «измерения нет». */
    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec < 0) return "—"
        val kb = bytesPerSec / 1024.0
        return if (kb >= 1024.0) {
            // Без String.format: в русской локали десятичный разделитель — запятая,
            // а подписи плитки и виджета должны выглядеть одинаково на любом устройстве.
            val tenths = Math.round(kb / 1024.0 * 10.0)
            "${tenths / 10}.${tenths % 10} МБ/с"
        } else {
            "${Math.round(kb)} КБ/с"
        }
    }
}

