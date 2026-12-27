package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Мягкие квоты по странам.
 *
 * Жёсткий лимит «первые N узлов» вытеснял все регионы, кроме перегруженной страны;
 * здесь проверяется двухэтапный отбор: квота 8 на страну, затем добор overflow
 * по кругу, и приоритет прямых ключей пользователя.
 */
class NodeQuotaSelectorTest {

    /** Коды стран в порядке появления: [count] узлов страны [code]. */
    private fun codes(code: String, count: Int): List<String> = List(count) { code }

    @Test
    fun smallSingleCountrySubscriptionIsNotCutToQuota() {
        // 15 серверов одной Германии: после квоты 8 остальные 7 добираются из overflow.
        val selected = NodeQuotaSelector.select(
            directCount = 0,
            regionalCodes = codes("DE", 15)
        )

        assertEquals(15, selected.size)
        assertEquals((0 until 15).toList(), selected)
    }

    @Test
    fun bigCountryDoesNotDisplaceOtherCountries() {
        // 25 DE + 10 NL + 10 US: все NL и US обязаны попасть в конфиг.
        val regional = codes("DE", 25) + codes("NL", 10) + codes("US", 10)

        val selected = NodeQuotaSelector.select(directCount = 0, regionalCodes = regional)

        assertEquals(45, selected.size)
        assertTrue(
            "все NL-узлы должны остаться",
            (25 until 35).all { it in selected }
        )
        assertTrue(
            "все US-узлы должны остаться",
            (35 until 45).all { it in selected }
        )
        assertTrue("и все 25 DE-узлов: overflow добирается", (0 until 25).all { it in selected })
    }

    @Test
    fun overflowIsCollectedRoundRobinByCountry() {
        // Ёмкость 6 при квоте 2: 4 узла из первого прохода, дальше по одному с каждой страны.
        val regional = codes("DE", 10) + codes("NL", 10)

        val selected = NodeQuotaSelector.select(
            directCount = 0,
            regionalCodes = regional,
            maxNodes = 6,
            perCountryQuota = 2
        )

        assertEquals(listOf(0, 1, 10, 11, 2, 12), selected)
    }

    @Test
    fun directKeysConsumeCapacityButAreNotQuotaLimited() {
        // 3 прямых ключа уже заняли места: из подписки остаётся только 2 слота.
        val selected = NodeQuotaSelector.select(
            directCount = 3,
            regionalCodes = codes("DE", 5) + codes("NL", 5),
            maxNodes = 5
        )

        assertEquals(listOf(0, 1), selected)
    }

    @Test
    fun noCapacityLeftWhenDirectKeysFillTheLimit() {
        val selected = NodeQuotaSelector.select(
            directCount = NodeQuotaSelector.DEFAULT_MAX_NODES,
            regionalCodes = codes("DE", 20)
        )

        assertTrue(selected.isEmpty())
    }

    @Test
    fun respectsMaxNodesWithManyCountries() {
        val regional = codes("DE", 20) + codes("NL", 20) + codes("FI", 20)

        val selected = NodeQuotaSelector.select(
            directCount = 0,
            regionalCodes = regional,
            maxNodes = 30
        )

        assertEquals(30, selected.size)
        // Первый проход — по 8 с каждой страны в порядке появления.
        assertTrue(selected.take(8).all { it < 20 })
        assertTrue(selected.subList(8, 16).all { it in 20 until 40 })
        assertTrue(selected.subList(16, 24).all { it >= 40 })
        // Добор overflow идёт по кругу: по одному узлу с каждой страны.
        assertEquals(2, selected.subList(24, 30).count { it < 20 })
        assertEquals(2, selected.subList(24, 30).count { it in 20 until 40 })
        assertEquals(2, selected.subList(24, 30).count { it >= 40 })
        assertTrue("индексы не повторяются", selected.toSet().size == selected.size)
    }

    @Test
    fun emptyInputAndInvalidLimitsReturnEmptyList() {
        assertTrue(NodeQuotaSelector.select(0, emptyList()).isEmpty())
        assertTrue(NodeQuotaSelector.select(0, codes("DE", 3), maxNodes = 0).isEmpty())
        assertTrue(NodeQuotaSelector.select(0, codes("DE", 3), perCountryQuota = 0).isEmpty())
    }
}
