package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Общий дедлайн проб: меньше времени → меньше сервисов и попыток. */
class ProbeBudgetTest {

    private val now = 1_000_000L
    private val deadline = now + 90_000L

    @Test
    fun noDeadlineMeansUnlimited() {
        assertEquals(Long.MAX_VALUE, ProbeBudget.remaining(0L, now))
        assertTrue(ProbeBudget.canProbe(0L, now))
        assertEquals(2, ProbeBudget.attempts(0L, now))
        assertEquals(6, ProbeBudget.maxUrls(0L, now, 6))
    }

    @Test
    fun plentyOfTimeAllowsAllUrlsAndRetries() {
        assertTrue(ProbeBudget.canProbe(deadline, now))
        assertEquals(6, ProbeBudget.maxUrls(deadline, now, 6))
        assertEquals(2, ProbeBudget.attempts(deadline, now))
    }

    @Test
    fun lowTimeCutsUrlsAndRetries() {
        val late = deadline - 8_000L
        assertTrue(ProbeBudget.canProbe(deadline, late))
        assertEquals(ProbeBudget.LOW_TIME_MAX_URLS, ProbeBudget.maxUrls(deadline, late, 6))
        assertEquals(1, ProbeBudget.attempts(deadline, late))
    }

    @Test
    fun expiredDeadlineStopsProbing() {
        assertFalse(ProbeBudget.canProbe(deadline, deadline))
        assertFalse(ProbeBudget.canProbe(deadline, deadline + 1_000L))
        assertEquals(0, ProbeBudget.maxUrls(deadline, deadline, 0))
    }
}
