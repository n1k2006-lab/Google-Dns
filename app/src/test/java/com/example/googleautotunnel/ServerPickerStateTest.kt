package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Состояние списка серверов под нагрузкой из нескольких потоков.
 *
 * В диалоге список заполняет фоновый поток Clash API, задержки приходят из пула пингов,
 * кэш стран перечитывает Handler, а читает всё UI-поток. Проверяем, что список не
 * попадает в перерисовку «наполовину обновлённым» и что пинги не запускаются дважды.
 */
class ServerPickerStateTest {

    private val now = 1_700_000_000_000L

    private fun server(name: String, delay: Int) =
        ServerPickerModel.Server(name = name, label = "🌍 $name", delayMs = delay)

    @Test
    fun delaysUpdatePingAndDeadMarks() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 0), server("US-1", 0)))
        assertEquals(2, state.size())

        state.applyDelays(mapOf("DE-0" to 120, "US-1" to -1))

        val rows = state.rows("", now)
        assertEquals(120, rows.first { it.name == "DE-0" }.delayMs)
        assertFalse(rows.first { it.name == "DE-0" }.dead)
        assertTrue("узел без ответа помечается ⛔", rows.first { it.name == "US-1" }.dead)

        // Повторный пинг вернул узел к жизни — метка «не отвечает» снимается.
        state.applyDelays(mapOf("US-1" to 90))
        assertFalse(state.rows("", now).first { it.name == "US-1" }.dead)
    }

    @Test
    fun applyDelaysWithoutMeasurementsKeepsOldValues() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 55)))

        // Узел не попал в замер (например, отфильтрован) — его пинг не сбрасывается.
        state.applyDelays(mapOf("DE-0" to -1))

        assertEquals(55, state.rows("", now).single().delayMs)
    }

    @Test
    fun onlyOnePingRoundAtATime() {
        val state = ServerPickerState()
        assertFalse("по пустому списку пинги не запускаем", state.tryBeginPing())

        state.setServers(listOf(server("DE-0", 0)))
        assertTrue(state.tryBeginPing())
        assertFalse("второй пул потоков не нужен", state.tryBeginPing())

        state.endPing()
        assertTrue("после завершения можно пинговать снова", state.tryBeginPing())
    }

    @Test
    fun cacheDecidesBadge() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 10)))
        state.setCache(mapOf("DE-0" to NodeCountryCache.Entry("DE", now, pageOk = true)))

        val row = state.rows("", now).single()

        assertEquals("✅ Gemini", row.badge)
    }

    @Test
    fun favoritesAndCurrentAreReadBack() {
        val state = ServerPickerState()
        state.setFavorites(linkedSetOf("US-1", "NL-2"))
        state.setCurrent("DE-0")

        assertEquals(listOf("US-1", "NL-2"), state.favorites().toList())
        val rows = state.rows("", now)
        assertTrue(rows.isEmpty())
    }

    @Test
    fun blacklistedNodesAreKeptAndSortedLast() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 10), server("US-1", 20)))
        state.setFavorites(setOf("US-1"))
        state.setBlacklisted(setOf("DE-0"))

        assertEquals(setOf("DE-0"), state.blacklisted())
        val rows = state.rows("", now)

        assertEquals(listOf("US-1", "DE-0"), rows.map { it.name })
        assertTrue(rows.last().isBlacklisted)
        assertEquals(ServerPickerModel.HIDDEN_BADGE, rows.last().badge)
    }

    @Test
    fun favoritesAndBlacklistAreSnapshots() {
        val state = ServerPickerState()
        val favorites = linkedSetOf("US-1")
        state.setFavorites(favorites)
        favorites.add("DE-0")

        val blacklisted = linkedSetOf("NL-2")
        state.setBlacklisted(blacklisted)
        blacklisted.add("DE-0")

        assertEquals(setOf("US-1"), state.favorites())
        assertEquals(setOf("NL-2"), state.blacklisted())
    }

    @Test
    fun deadNotBlacklistedListsOnlyUnhiddenDeadNodes() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 0), server("US-1", 0), server("NL-2", 0)))
        // DE-0 жив, US-1 и NL-2 не ответили; NL-2 уже скрыт вручную.
        state.applyDelays(mapOf("DE-0" to 120, "US-1" to -1, "NL-2" to -1))
        state.setBlacklisted(setOf("NL-2"))

        assertEquals(
            "«Скрыть мёртвые» не должна повторно скрывать уже скрытые узлы",
            setOf("US-1"),
            state.deadNotBlacklisted()
        )

        // Повторный пинг вернул узел к жизни — прятать больше нечего.
        state.applyDelays(mapOf("US-1" to 90))
        assertTrue(state.deadNotBlacklisted().isEmpty())
    }

    @Test
    fun clearDropsServersButKeepsFavorites() {
        val state = ServerPickerState()
        state.setServers(listOf(server("DE-0", 10)))
        state.setFavorites(setOf("DE-0"))
        state.markLoaded()

        state.clear()

        assertTrue("список должен опустеть", state.isEmpty())
        assertFalse("после сброса базу нужно загрузить заново", state.isLoaded())
        assertEquals("избранное переживает «Обновить базу»", setOf("DE-0"), state.favorites())
    }

    @Test
    fun concurrentReadersNeverSeePartialState() {
        val state = ServerPickerState()
        val writers = 4
        val iterations = 200
        val names = (0 until 40).map { "DE-$it" }
        val allowedSizes = setOf(0, 20, 40)
        val start = CountDownLatch(1)
        val failures = AtomicInteger(0)

        val reader = Thread {
            start.await()
            repeat(iterations) {
                // Один вызов rows() — это один снимок под блокировкой: либо пусто,
                // либо 20 узлов, либо 40. «Половины» обновления быть не может.
                val rows = state.rows("", now)
                if (rows.size !in allowedSizes) failures.incrementAndGet()
                if (rows.any { it.name.isEmpty() }) failures.incrementAndGet()
            }
        }
        reader.start()

        val writerThreads = (0 until writers).map { writer ->
            Thread {
                start.await()
                repeat(iterations) {
                    // Пишем списки разного размера: если бы setServers не был атомарным,
                    // читатель увидел бы промежуточный список.
                    val chunk = if (writer % 2 == 0) names else names.take(20)
                    state.setServers(chunk.map { name -> server(name, 10) })
                    state.setCache(
                        mapOf(
                            chunk.first() to
                                NodeCountryCache.Entry("DE", now, pageOk = writer % 2 == 0)
                        )
                    )
                    state.applyDelays(mapOf(chunk.first() to writer + 1))
                }
            }
        }
        writerThreads.forEach { it.start() }
        start.countDown()

        writerThreads.forEach { it.join(TimeUnit.SECONDS.toMillis(5)) }
        reader.join(TimeUnit.SECONDS.toMillis(5))

        assertEquals("перерисовка не должна видеть половину обновления", 0, failures.get())
    }
}
