package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM-тесты watchdog связности: когда сервер меняем, а когда нет.
 *
 * Главное — не рвать рабочий туннель: моргнувшая сеть, закреплённый сервер и скан
 * Gemini не должны приводить к автопереключению, а «шторм» сбоев не должен гонять
 * узлы чаще cooldown'а.
 */
class ConnectivityWatchdogTest {

    private val t0 = 1_700_000_000_000L

    private fun probe(
        watchdog: ConnectivityWatchdog,
        success: Boolean,
        nowMs: Long = t0,
        hasPhysicalInternet: Boolean = true,
        pinMode: Boolean = false,
        scanActive: Boolean = false
    ) = watchdog.onProbeResult(
        success = success,
        hasPhysicalInternet = hasPhysicalInternet,
        pinMode = pinMode,
        scanActive = scanActive,
        nowMs = nowMs
    )

    @Test
    fun singleAndDoubleFailureKeepNode() {
        val watchdog = ConnectivityWatchdog()

        assertEquals(
            "первый сбой — случайность, узел не меняем",
            ConnectivityWatchdog.Decision.KEEP,
            probe(watchdog, success = false, nowMs = t0)
        )
        assertEquals(
            ConnectivityWatchdog.Decision.KEEP,
            probe(watchdog, success = false, nowMs = t0 + 25_000L)
        )
        assertEquals(2, watchdog.consecutiveFailures)
    }

    @Test
    fun thirdFailureWithInternetSwitchesNode() {
        val watchdog = ConnectivityWatchdog()

        probe(watchdog, success = false, nowMs = t0)
        probe(watchdog, success = false, nowMs = t0 + 25_000L)
        assertEquals(
            "три сбоя подряд при живом интернете — узел мёртв, меняем сервер",
            ConnectivityWatchdog.Decision.SWITCH_NODE,
            probe(watchdog, success = false, nowMs = t0 + 50_000L)
        )
        // После переключения счётчик начинается с нуля, время переключения запомнено.
        assertEquals(0, watchdog.consecutiveFailures)
        assertEquals(t0 + 50_000L, watchdog.lastSwitchAt)
    }

    @Test
    fun failuresWithoutPhysicalInternetDoNotAccumulate() {
        val watchdog = ConnectivityWatchdog()

        // Wi-Fi ↔ 4G или полный обрыв: узел не виноват, сколько бы проб ни провалилось.
        for (step in 0 until 6) {
            assertEquals(
                ConnectivityWatchdog.Decision.KEEP,
                probe(
                    watchdog,
                    success = false,
                    nowMs = t0 + step * 25_000L,
                    hasPhysicalInternet = false
                )
            )
        }
        assertEquals("сбои без интернета не накапливаются", 0, watchdog.consecutiveFailures)
        assertEquals("и не вызывают переключений", 0L, watchdog.lastSwitchAt)

        // Интернет вернулся, а узел всё равно не отвечает — только теперь считаем сбои.
        probe(watchdog, success = false, nowMs = t0 + 200_000L)
        probe(watchdog, success = false, nowMs = t0 + 225_000L)
        assertEquals(
            ConnectivityWatchdog.Decision.SWITCH_NODE,
            probe(watchdog, success = false, nowMs = t0 + 250_000L)
        )
    }

    @Test
    fun noInternetKeepsExistingFailuresWithoutGrowing() {
        val watchdog = ConnectivityWatchdog()

        probe(watchdog, success = false, nowMs = t0)
        probe(watchdog, success = false, nowMs = t0 + 25_000L)
        probe(watchdog, success = false, nowMs = t0 + 50_000L, hasPhysicalInternet = false)
        assertEquals("сбой без интернета не увеличивает счётчик", 2, watchdog.consecutiveFailures)
        assertEquals(
            ConnectivityWatchdog.Decision.SWITCH_NODE,
            probe(watchdog, success = false, nowMs = t0 + 75_000L)
        )
    }

    @Test
    fun pinModeNeverSwitchesNode() {
        val watchdog = ConnectivityWatchdog()

        for (step in 0 until 10) {
            assertEquals(
                "закреплённый сервер не трогаем",
                ConnectivityWatchdog.Decision.KEEP,
                probe(watchdog, success = false, nowMs = t0 + step * 25_000L, pinMode = true)
            )
        }
        assertEquals(0, watchdog.consecutiveFailures)
        assertEquals(0L, watchdog.lastSwitchAt)
    }

    @Test
    fun activeGeminiScanNeverSwitchesNode() {
        val watchdog = ConnectivityWatchdog()

        for (step in 0 until 10) {
            assertEquals(
                "во время скана узлы меняет сам сканер",
                ConnectivityWatchdog.Decision.KEEP,
                probe(watchdog, success = false, nowMs = t0 + step * 25_000L, scanActive = true)
            )
        }
        assertEquals(0, watchdog.consecutiveFailures)
        assertEquals(0L, watchdog.lastSwitchAt)
    }

    @Test
    fun cooldownBlocksRepeatedSwitch() {
        val watchdog = ConnectivityWatchdog()

        // Первое переключение на третьем сбое.
        probe(watchdog, success = false, nowMs = t0)
        probe(watchdog, success = false, nowMs = t0 + 1_000L)
        assertEquals(
            ConnectivityWatchdog.Decision.SWITCH_NODE,
            probe(watchdog, success = false, nowMs = t0 + 2_000L)
        )
        val switchedAt = watchdog.lastSwitchAt

        // Новый узел мог ещё не прогреться: в пределах cooldown не переключаем,
        // даже если сбоев уже больше порога.
        var now = switchedAt
        repeat(3) {
            now += 10_000L
            assertEquals(
                "повторное переключение раньше cooldown запрещено",
                ConnectivityWatchdog.Decision.KEEP,
                probe(watchdog, success = false, nowMs = now)
            )
        }
        assertEquals(ConnectivityWatchdog.FAILURE_THRESHOLD, watchdog.consecutiveFailures)

        // Cooldown истёк — узел по-прежнему мёртв, переключаемся снова.
        assertEquals(
            ConnectivityWatchdog.Decision.SWITCH_NODE,
            probe(
                watchdog,
                success = false,
                nowMs = switchedAt + ConnectivityWatchdog.SWITCH_COOLDOWN_MS
            )
        )
        assertEquals(switchedAt + ConnectivityWatchdog.SWITCH_COOLDOWN_MS, watchdog.lastSwitchAt)
    }

    @Test
    fun successResetsFailureCounter() {
        val watchdog = ConnectivityWatchdog()

        probe(watchdog, success = false, nowMs = t0)
        probe(watchdog, success = false, nowMs = t0 + 25_000L)
        assertEquals(
            ConnectivityWatchdog.Decision.KEEP,
            probe(watchdog, success = true, nowMs = t0 + 50_000L)
        )
        assertEquals("успешная проба обнуляет сбои", 0, watchdog.consecutiveFailures)

        // Порог считается заново: два сбоя после успеха ничего не переключают.
        probe(watchdog, success = false, nowMs = t0 + 75_000L)
        assertEquals(
            ConnectivityWatchdog.Decision.KEEP,
            probe(watchdog, success = false, nowMs = t0 + 100_000L)
        )
    }

    @Test
    fun resetClearsFailuresAndCooldown() {
        val watchdog = ConnectivityWatchdog()

        probe(watchdog, success = false, nowMs = t0)
        probe(watchdog, success = false, nowMs = t0 + 1_000L)
        probe(watchdog, success = false, nowMs = t0 + 2_000L)
        assertEquals(t0 + 2_000L, watchdog.lastSwitchAt)

        // Ручная смена узла / смена сети / остановка туннеля.
        watchdog.reset()
        assertEquals(0, watchdog.consecutiveFailures)
        assertEquals("cooldown снят: новый узел получает полный шанс", 0L, watchdog.lastSwitchAt)

        // Даже два сбоя подряд после reset не переключают узел.
        probe(watchdog, success = false, nowMs = t0 + 3_000L)
        assertEquals(
            ConnectivityWatchdog.Decision.KEEP,
            probe(watchdog, success = false, nowMs = t0 + 4_000L)
        )
        assertEquals(2, watchdog.consecutiveFailures)
    }
}
