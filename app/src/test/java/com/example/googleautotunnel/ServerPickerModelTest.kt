package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Список серверов: порядок строк, фильтр поиска и сводка.
 *
 * Раньше это считалось прямо в `showServerPickerDialog()` между аллокациями View,
 * поэтому проверить «активный узел всегда первый» или «мёртвый узел не получает метку
 * Gemini» было нельзя. Здесь чистая модель.
 */
class ServerPickerModelTest {

    private val now = 1_700_000_000_000L

    private fun server(name: String, delay: Int) =
        ServerPickerModel.Server(name = name, label = "🌍 $name", delayMs = delay)

    @Test
    fun currentGoesFirstAndFavoriteSecond() {
        val servers = listOf(server("DE-0", 120), server("US-1", 90), server("NL-2", 40))

        val rows = ServerPickerModel.rows(
            servers = servers,
            current = "DE-0",
            favorite = "US-1",
            dead = emptySet(),
            cache = emptyMap(),
            query = "",
            now = now
        )

        assertEquals(listOf("DE-0", "US-1", "NL-2"), rows.map { it.name })
        assertTrue(rows[0].isCurrent)
        assertTrue(rows[1].isFavorite)
    }

    @Test
    fun verifiedOkBeatsUnknownThenPingOrdersRest() {
        val cache = mapOf("DE-1" to NodeCountryCache.Entry("DE", now, pageOk = true))
        val servers = listOf(server("EU-2", 10), server("DE-1", 500), server("US-0", 200))

        val rows = ServerPickerModel.rows(
            servers = servers,
            current = "",
            favorite = "",
            dead = emptySet(),
            cache = cache,
            query = "",
            now = now
        )

        assertEquals("проверенный ✅ идёт первым, затем живые по пингу, затем ❔", listOf("DE-1", "US-0", "EU-2"), rows.map { it.name })
    }

    @Test
    fun deadNodeGetsCallerBadge() {
        val rows = ServerPickerModel.rows(
            servers = listOf(server("DE-0", -1)),
            current = "",
            favorite = "",
            dead = setOf("DE-0"),
            cache = emptyMap(),
            query = "",
            now = now,
            badge = { state, dead -> if (dead) "⛔ не отвечает" else NodeStatusView.badge(state) }
        )

        assertEquals(1, rows.size)
        assertTrue(rows[0].dead)
        assertEquals("⛔ не отвечает", rows[0].badge)
    }

    @Test
    fun searchFiltersByLabelTagAndBadge() {
        val servers = listOf(server("DE-0", 50), server("RU-1", 80))

        fun names(query: String) = ServerPickerModel.rows(
            servers = servers,
            current = "",
            favorite = "",
            dead = emptySet(),
            cache = emptyMap(),
            query = query,
            now = now
        ).map { it.name }

        assertEquals(listOf("DE-0"), names("de-0"))
        assertEquals(listOf("RU-1"), names("🚫"))   // RU закрыт по тегу
        assertTrue(names("zzz").isEmpty())
    }

    @Test
    fun summaryCountsWholeListNotFilteredRows() {
        val cache = mapOf(
            "DE-0" to NodeCountryCache.Entry("DE", now, pageOk = true),
            "RU-1" to NodeCountryCache.Entry("RU", now, pageBlocked = true)
        )
        val servers = listOf(server("DE-0", 100), server("RU-1", 200), server("EU-2", 0))

        val summary = ServerPickerModel.summary(servers, setOf("EU-2"), cache, now)

        assertEquals(1, summary.ok)
        assertEquals(1, summary.blocked)
        assertEquals(1, summary.unknown)
        assertEquals(1, summary.dead)
        assertEquals(3, summary.total)
        // Средний пинг считается только по измеренным узлам: (100 + 200) / 2.
        assertEquals(150, summary.averageDelayMs)
    }

    @Test
    fun emptyListGivesZeroedSummary() {
        val summary = ServerPickerModel.summary(emptyList(), emptySet(), emptyMap(), now)

        assertEquals(0, summary.total)
        assertEquals(0, summary.averageDelayMs)
    }
}
