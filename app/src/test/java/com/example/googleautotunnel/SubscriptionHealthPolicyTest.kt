package com.example.googleautotunnel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты политики автообновления «выгоревших» подписок.
 *
 * Обновление в фоне — это трафик и перезапуск туннеля, поэтому политика должна
 * срабатывать только на большой базе, где живых узлов почти не осталось, и не чаще
 * одного раза в [SubscriptionHealthPolicy.AUTO_REFRESH_COOLDOWN_MS].
 */
class SubscriptionHealthPolicyTest {

    private val now = 1_700_000_000_000L
    private val hour = 60L * 60L * 1000L

    private fun shouldRefresh(
        totalNodes: Int = 40,
        aliveNodes: Int = 2,
        lastAutoRefreshAtMs: Long = 0L,
        nowMs: Long = now,
        hasHttpSubscription: Boolean = true
    ) = SubscriptionHealthPolicy.shouldAutoRefresh(
        totalNodes = totalNodes,
        aliveNodes = aliveNodes,
        lastAutoRefreshAtMs = lastAutoRefreshAtMs,
        nowMs = nowMs,
        hasHttpSubscription = hasHttpSubscription
    )

    @Test
    fun constantsHaveDocumentedValues() {
        assertTrue(SubscriptionHealthPolicy.MIN_TOTAL_NODES == 10)
        assertTrue(SubscriptionHealthPolicy.MIN_ALIVE_NODES == 4)
        assertTrue(
            "cooldown автообновления — 6 часов",
            SubscriptionHealthPolicy.AUTO_REFRESH_COOLDOWN_MS == 6L * hour
        )
    }

    @Test
    fun onlyDirectKeysAreNeverRefreshed() {
        // У пользователя только свои vless:// — качать из сети нечего.
        assertFalse(
            "без HTTP(S)-подписки обновлять нечего",
            shouldRefresh(hasHttpSubscription = false)
        )
    }

    @Test
    fun smallPersonalSubscriptionIsNotRefreshed() {
        assertFalse(
            "9 узлов — это личная подписка, а не выгоревшая база",
            shouldRefresh(totalNodes = SubscriptionHealthPolicy.MIN_TOTAL_NODES - 1, aliveNodes = 0)
        )
        assertTrue(
            "10 узлов — уже база: граница включительная",
            shouldRefresh(totalNodes = SubscriptionHealthPolicy.MIN_TOTAL_NODES, aliveNodes = 0)
        )
    }

    @Test
    fun enoughAliveNodesMeansNoRefresh() {
        assertFalse(
            shouldRefresh(aliveNodes = SubscriptionHealthPolicy.MIN_ALIVE_NODES)
        )
        assertTrue(
            "на один живой узел меньше — уже выгорание",
            shouldRefresh(aliveNodes = SubscriptionHealthPolicy.MIN_ALIVE_NODES - 1)
        )
    }

    @Test
    fun cooldownBlocksFrequentRefreshes() {
        assertFalse(
            "обновляли час назад — ждём",
            shouldRefresh(lastAutoRefreshAtMs = now - hour)
        )
        assertFalse(
            "на секунду меньше cooldown — ещё ждём",
            shouldRefresh(
                lastAutoRefreshAtMs = now - SubscriptionHealthPolicy.AUTO_REFRESH_COOLDOWN_MS + 1_000L
            )
        )
        assertTrue(
            "cooldown истёк — можно обновлять",
            shouldRefresh(
                lastAutoRefreshAtMs = now - SubscriptionHealthPolicy.AUTO_REFRESH_COOLDOWN_MS
            )
        )
    }

    @Test
    fun firstEverRefreshIsAllowed() {
        assertTrue(
            "время 0 — автообновлений ещё не было",
            shouldRefresh(lastAutoRefreshAtMs = 0L)
        )
    }

    @Test
    fun burnedSubscriptionIsRefreshed() {
        assertTrue("40 узлов, 2 живых, обновлений не было", shouldRefresh(totalNodes = 40, aliveNodes = 2))
    }

    @Test
    fun healthySubscriptionIsNotRefreshed() {
        // 40 узлов, 30 живых: база рабочая, качать заново незачем.
        assertFalse(shouldRefresh(totalNodes = 40, aliveNodes = 30))
    }
}
