package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Запуск/остановка туннеля: двойной старт и «стоп посреди запуска».
 *
 * Сам `TunnelVpnService` на JVM не поднять (Android API + libbox), поэтому переходы
 * состояния вынесены в [TunnelLifecycle] и проверяются здесь.
 */
class TunnelLifecycleTest {

    @Test
    fun secondStartIsIgnored() {
        val lifecycle = TunnelLifecycle()

        val first = lifecycle.beginStart()

        assertNotNull("первый старт должен получить токен", first)
        assertNull("второй ACTION_START не должен поднимать второй boxService", lifecycle.beginStart())
        assertEquals(TunnelLifecycle.State.STARTING, lifecycle.state())
    }

    @Test
    fun runningTunnelIgnoresStart() {
        val lifecycle = TunnelLifecycle()
        val token = lifecycle.beginStart()!!

        assertTrue(lifecycle.markRunning(token))

        assertEquals(TunnelLifecycle.State.RUNNING, lifecycle.state())
        assertNull(lifecycle.beginStart())
    }

    @Test
    fun stopDuringStartMakesStartTokenStale() {
        val lifecycle = TunnelLifecycle()
        val startToken = lifecycle.beginStart()!!

        val stopToken = lifecycle.beginStop()

        assertTrue("запуск после остановки обязан прекратиться", lifecycle.isStale(startToken))
        assertFalse("устаревший запуск не должен публиковать boxService", lifecycle.markRunning(startToken))
        assertEquals(TunnelLifecycle.State.STOPPED, lifecycle.state())
        // Остановка — самая свежая работа: её закрытие ресурсов ещё актуально.
        assertTrue(lifecycle.isCurrent(stopToken))
    }

    @Test
    fun stopThenStartKeepsStopThreadFromKillingNewService() {
        val lifecycle = TunnelLifecycle()
        val startToken = lifecycle.beginStart()!!
        lifecycle.markRunning(startToken)

        val stopToken = lifecycle.beginStop()
        val restartToken = lifecycle.beginStart()!!

        assertFalse(
            "поток остановки не должен вызывать stopSelf() после нового старта",
            lifecycle.isCurrent(stopToken)
        )
        assertTrue(lifecycle.isCurrent(restartToken))
        assertTrue(lifecycle.markRunning(restartToken))
    }

    @Test
    fun stopWhenAlreadyStoppedStillCancelsInFlightStart() {
        val lifecycle = TunnelLifecycle()
        // Поток запуска уже пошёл (скачивает подписку), но состояние ещё STARTING.
        val startToken = lifecycle.beginStart()!!

        lifecycle.beginStop()
        lifecycle.beginStop()

        assertTrue(lifecycle.isStale(startToken))
        assertEquals(TunnelLifecycle.State.STOPPED, lifecycle.state())
    }

    @Test
    fun tokensGrowMonotonically() {
        val lifecycle = TunnelLifecycle()
        val before = lifecycle.currentToken()

        val token = lifecycle.beginStart()!!

        assertTrue(token > before)
        assertEquals(token, lifecycle.currentToken())
    }

    @Test
    fun markRunningRejectsForeignToken() {
        val lifecycle = TunnelLifecycle()
        val token = lifecycle.beginStart()!!

        assertFalse("чужой токен не должен переводить туннель в RUNNING", lifecycle.markRunning(token + 1))
        assertEquals(TunnelLifecycle.State.STARTING, lifecycle.state())
    }
}
