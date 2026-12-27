package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Список серверов: порядок строк, фильтр поиска и сводка.
 *
 * Избранных теперь может быть несколько, а узел из чёрного списка обязан уйти
 * в самый низ с меткой «🙈 скрыт» — это видно только здесь, без эмулятора.
 */
class ServerPickerModelTest {

    private val now = 1_700_000_000_000L

    private fun server(name: String, delay: Int) =
        ServerPickerModel.Server(name = name, label = "🌍 $name", delayMs = delay)

    private fun render(
        servers: List<ServerPickerModel.Server>,
        current: String = "",
        favorites: Set<String> = emptySet(),
        blacklisted: Set<String> = emptySet(),
        dead: Set<String> = emptySet(),
        cache: Map<String, NodeCountryCache.Entry> = emptyMap(),
        query: String = "",
        sortMode: ServerPickerModel.SortMode = ServerPickerModel.SortMode.SMART,
        badge: (NodeStatusView.State, Boolean) -> String = { state, _ ->
            NodeStatusView.badge(state)
        }
    ) = ServerPickerModel.rows(
        servers = servers,
        current = current,
        favorites = favorites,
        blacklisted = blacklisted,
        dead = dead,
        cache = cache,
        query = query,
        now = now,
        sortMode = sortMode,
        badge = badge
    )

    @Test
    fun currentGoesFirstThenAllFavorites() {
        val servers = listOf(server("DE-a1b2c3d4", 120), server("US-5b8c11aa", 90), server("NL-0f3c9d21", 40))

        val rows = render(
            servers = servers,
            current = "NL-0f3c9d21",
            favorites = linkedSetOf("US-5b8c11aa", "DE-a1b2c3d4")
        )

        assertEquals(
            listOf("NL-0f3c9d21", "US-5b8c11aa", "DE-a1b2c3d4"),
            rows.map { it.name }
        )
        assertTrue(rows[0].isCurrent)
        assertTrue("оба избранных помечены звёздочкой", rows[1].isFavorite && rows[2].isFavorite)
    }

    @Test
    fun verifiedOkBeatsUnknownThenPingOrdersRest() {
        val cache = mapOf("DE-1" to NodeCountryCache.Entry("DE", now, pageOk = true))
        val servers = listOf(server("EU-2", 10), server("DE-1", 500), server("US-0", 200))

        val rows = render(servers = servers, cache = cache)

        assertEquals("проверенный ✅ идёт первым, затем живые по пингу, затем ❔", listOf("DE-1", "US-0", "EU-2"), rows.map { it.name })
    }

    @Test
    fun blacklistedNodesGoToTheBottomWithHiddenBadge() {
        val servers = listOf(server("DE-a1b2c3d4", 30), server("US-5b8c11aa", 10), server("NL-0f3c9d21", 20))

        val rows = render(
            servers = servers,
            current = "NL-0f3c9d21",
            favorites = setOf("US-5b8c11aa"),
            // Скрыт даже активный узел: правило «чёрный список — всегда внизу» сильнее.
            blacklisted = setOf("NL-0f3c9d21")
        )

        assertEquals(listOf("US-5b8c11aa", "DE-a1b2c3d4", "NL-0f3c9d21"), rows.map { it.name })
        val hidden = rows.last()
        assertTrue(hidden.isBlacklisted)
        assertTrue(hidden.isCurrent)
        assertEquals(ServerPickerModel.HIDDEN_BADGE, hidden.badge)
        assertEquals("🙈 скрыт", hidden.badge)
    }

    @Test
    fun deadNodeGetsCallerBadge() {
        val rows = render(
            servers = listOf(server("DE-0", -1)),
            dead = setOf("DE-0"),
            badge = { state, dead -> if (dead) "⛔ не отвечает" else NodeStatusView.badge(state) }
        )

        assertEquals(1, rows.size)
        assertTrue(rows[0].dead)
        assertEquals("⛔ не отвечает", rows[0].badge)
        assertFalse(rows[0].isBlacklisted)
    }

    @Test
    fun searchFiltersByLabelTagAndBadge() {
        val servers = listOf(server("DE-0", 50), server("RU-1", 80))

        assertEquals(listOf("DE-0"), render(servers = servers, query = "de-0").map { it.name })
        // RU закрыт по тегу, поэтому метка «🚫 по тегу» находится поиском.
        assertEquals(listOf("RU-1"), render(servers = servers, query = "🚫").map { it.name })
        assertTrue(render(servers = servers, query = "zzz").isEmpty())
    }

    @Test
    fun searchFindsHiddenNodesByBadge() {
        val servers = listOf(server("DE-a1b2c3d4", 50), server("US-5b8c11aa", 20))

        val found = render(servers = servers, blacklisted = setOf("DE-a1b2c3d4"), query = "🙈")

        assertEquals(listOf("DE-a1b2c3d4"), found.map { it.name })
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
    fun filterCounts_countsAllCategoriesFromUnfilteredRows() {
        fun row(
            name: String,
            delay: Int,
            badge: String,
            favorite: Boolean = false,
            hidden: Boolean = false
        ) = ServerPickerModel.Row(
            name = name,
            label = "🌍 $name",
            delayMs = delay,
            badge = badge,
            dead = badge.startsWith("⛔"),
            isCurrent = false,
            isFavorite = favorite,
            isBlacklisted = hidden
        )

        val counts = ServerPickerModel.filterCounts(
            listOf(
                row("DE-0", 40, "✅ Gemini", favorite = true),
                row("US-1", 149, "❔ не проверен"),
                row("NL-2", 150, "❔ не проверен"),
                row("RU-3", 0, ServerPickerModel.HIDDEN_BADGE, hidden = true),
                row("FR-4", -1, "⛔ не отвечает")
            )
        )

        assertEquals(5, counts.all)
        assertEquals(1, counts.gemini)
        assertEquals(1, counts.favorites)
        // «Быстрый» — только 1..149 мс: 0, 150 и -1 в диапазон не попадают.
        assertEquals(2, counts.fast)
        assertEquals(1, counts.hidden)
    }

    @Test
    fun emptyListGivesZeroedSummary() {
        val summary = ServerPickerModel.summary(emptyList(), emptySet(), emptyMap(), now)

        assertEquals(0, summary.total)
        assertEquals(0, summary.averageDelayMs)
    }

    @Test
    fun pingSortOrdersByDelayAndKeepsUnmeasuredAtTheEnd() {
        val servers = listOf(
            server("DE-a", 200),
            server("US-b", -1),
            server("NL-c", 40),
            server("FR-d", 0)
        )

        val rows = render(servers = servers, sortMode = ServerPickerModel.SortMode.PING)

        // Живые — по возрастанию пинга; неизмеренные (-1 и 0) уходят в конец,
        // а между собой сортируются по статусу и имени, чтобы порядок был стабильным.
        assertEquals(listOf("NL-c", "DE-a", "FR-d", "US-b"), rows.map { it.name })
    }

    @Test
    fun pingSortKeepsCurrentNodeOnTop() {
        val servers = listOf(server("DE-a", 300), server("NL-c", 20))

        val rows = render(
            servers = servers,
            current = "DE-a",
            sortMode = ServerPickerModel.SortMode.PING
        )

        assertEquals(listOf("DE-a", "NL-c"), rows.map { it.name })
    }

    @Test
    fun countrySortUsesLabelAlphabeticallyThenPing() {
        val servers = listOf(
            ServerPickerModel.Server(name = "US-b", label = "🇺🇸 США", delayMs = 50),
            ServerPickerModel.Server(name = "DE-a", label = "🇩🇪 Германия", delayMs = 300),
            ServerPickerModel.Server(name = "DE-c", label = "🇩🇪 Германия", delayMs = 100)
        )

        val rows = render(servers = servers, sortMode = ServerPickerModel.SortMode.COUNTRY)

        // «Германия» раньше «США», внутри одной страны — по пингу.
        assertEquals(listOf("DE-c", "DE-a", "US-b"), rows.map { it.name })
    }

    @Test
    fun rowCountryComesFromCacheInsteadOfEuTag() {
        val cache = mapOf(
            // Узел проверен: реальная страна выхода — Германия, хотя тег `EU-…`.
            "EU-0d666a1b" to NodeCountryCache.Entry("DE", now)
        )
        val rows = render(
            servers = listOf(server("EU-0d666a1b", 40), server("EU-1a2b3c4d", 60)),
            cache = cache
        )

        val checked = rows.first { it.name == "EU-0d666a1b" }
        assertEquals("страна берётся из кэша, а не из тега EU", "DE", checked.countryCode)
        assertEquals("✅ по гео-IP", checked.badge)

        val unchecked = rows.first { it.name == "EU-1a2b3c4d" }
        assertNull("непроверенный EU-узел не обещает страну", unchecked.countryCode)
    }

    @Test
    fun countrySortStillPutsHiddenNodesAtTheBottom() {
        val servers = listOf(
            ServerPickerModel.Server(name = "US-b", label = "🇺🇸 США", delayMs = 50),
            ServerPickerModel.Server(name = "DE-a", label = "🇩🇪 Германия", delayMs = 300),
            ServerPickerModel.Server(name = "NL-c", label = "🇳🇱 Нидерланды", delayMs = 10)
        )

        val rows = render(
            servers = servers,
            current = "NL-c",
            // Скрытый текущий узел всё равно уезжает вниз: правило чёрного списка сильнее.
            blacklisted = setOf("NL-c"),
            sortMode = ServerPickerModel.SortMode.COUNTRY
        )

        assertEquals(listOf("DE-a", "US-b", "NL-c"), rows.map { it.name })
    }
}

