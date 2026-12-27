package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты модели активных/выключенных источников подписок.
 *
 * Модель специально без Android API: тумблеры в настройках, «Оставить только эту»
 * и сериализация в prefs проверяются обычным unit-тестом без эмулятора.
 */
class SubscriptionSourcesStateTest {

    private val all = listOf(
        "https://a.example/sub1",
        "https://b.example/sub2",
        "https://c.example/sub3",
        "vless://uuid@d.example:443?type=tcp#DE-1 Berlin",
        "https://e.example/sub5"
    )

    @Test
    fun activeSourcesKeepsOrderAndSkipsDisabled() {
        val disabled = setOf(all[1], all[3])

        val active = SubscriptionSourcesState.activeSources(all, disabled)

        // Порядок исходного списка сохраняется: список в настройках не «прыгает».
        assertEquals(listOf(all[0], all[2], all[4]), active)
    }

    @Test
    fun activeSourcesWithoutDisabledReturnsAll() {
        assertEquals(all, SubscriptionSourcesState.activeSources(all, emptySet()))
    }

    @Test
    fun toggleDisablesActiveSource() {
        val next = SubscriptionSourcesState.toggle(all, emptySet(), all[2])

        assertEquals(setOf(all[2]), next)
    }

    @Test
    fun toggleEnablesDisabledSource() {
        val next = SubscriptionSourcesState.toggle(all, setOf(all[0], all[2]), all[2])

        assertEquals(setOf(all[0]), next)
    }

    @Test
    fun toggleReturnsNullForLastActiveSource() {
        // Выключены все, кроме последней: её выключить нельзя — качать будет нечего.
        val disabled = all.dropLast(1).toSet()

        assertNull(SubscriptionSourcesState.toggle(all, disabled, all.last()))
    }

    @Test
    fun toggleOfUnknownSourceChangesNothing() {
        val disabled = setOf(all[0])

        assertEquals(disabled, SubscriptionSourcesState.toggle(all, disabled, "https://zzz.example/sub"))
    }

    @Test
    fun soloLeavesOnlySelectedSourceActive() {
        val disabled = SubscriptionSourcesState.solo(all, all[3])

        assertEquals(4, disabled.size)
        assertFalse(disabled.contains(all[3]))
        assertEquals(listOf(all[3]), SubscriptionSourcesState.activeSources(all, disabled))
    }

    @Test
    fun soloOfUnknownSourceEnablesAll() {
        assertTrue(SubscriptionSourcesState.solo(all, "https://zzz.example/sub").isEmpty())
    }

    @Test
    fun soloOfSingleSourceDisablesNothing() {
        val single = listOf(all[0])

        assertTrue(SubscriptionSourcesState.solo(single, all[0]).isEmpty())
    }

    @Test
    fun pruneDropsRemovedSources() {
        val disabled = setOf(all[0], all[1], "https://removed.example/sub")

        val pruned = SubscriptionSourcesState.prune(all, disabled)

        assertEquals(setOf(all[0], all[1]), pruned)
    }

    @Test
    fun pruneIgnoresBlankAndUntrimmedEntries() {
        val pruned = SubscriptionSourcesState.prune(all, listOf("  ${all[0]}  ", "   "))

        // Лишние пробелы не делают источник «другим»: сравниваем нормализованно.
        assertEquals(setOf(all[0]), pruned)
    }

    @Test
    fun serializeAndParseRoundTrip() {
        val disabled = setOf(all[0], all[3])

        val raw = SubscriptionSourcesState.serializeDisabled(disabled)

        assertEquals(disabled, SubscriptionSourcesState.parseDisabled(raw))
    }

    @Test
    fun parseDisabledHandlesNullEmptyAndBrokenJson() {
        assertTrue(SubscriptionSourcesState.parseDisabled(null).isEmpty())
        assertTrue(SubscriptionSourcesState.parseDisabled("").isEmpty())
        assertTrue(SubscriptionSourcesState.parseDisabled("   ").isEmpty())
        // Битый JSON не должен ронять настройки: включаем все источники.
        assertTrue(SubscriptionSourcesState.parseDisabled("[\"https://a.example/sub1\"").isEmpty())
        assertTrue(SubscriptionSourcesState.parseDisabled("не json").isEmpty())
    }

    @Test
    fun serializeDisabledSkipsBlankEntries() {
        val raw = SubscriptionSourcesState.serializeDisabled(listOf("", "  ", all[1]))

        assertEquals(setOf(all[1]), SubscriptionSourcesState.parseDisabled(raw))
    }

    @Test
    fun sameActiveSourcesDetectsChangedActiveSet() {
        assertFalse(
            SubscriptionSourcesState.sameActiveSources(
                all,
                emptySet(),
                all,
                setOf(all[2])
            )
        )
    }

    @Test
    fun sameActiveSourcesIgnoresDisabledReorder() {
        // Порядок выключенных ничего не значит: важно только, что реально качается.
        assertTrue(
            SubscriptionSourcesState.sameActiveSources(
                all,
                setOf(all[0], all[3]),
                all,
                setOf(all[3], all[0])
            )
        )
    }

    @Test
    fun sameActiveSourcesIgnoresPrunedRemovedEntries() {
        val shorter = all.dropLast(1)

        assertTrue(
            SubscriptionSourcesState.sameActiveSources(
                all,
                setOf(all[4]),
                shorter,
                emptySet()
            )
        )
    }
}
