package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `last_node` и `favorite_node` должны указывать на один узел.
 *
 * Иначе после «Обновить базу» избранным остаётся тег из старой подписки, при старте
 * туннеля он же пишется в `last_node`, и шторка показывает один сервер, а список — другой.
 */
class NodeSelectionTest {

    @Test
    fun favoriteWinsOnStart() {
        assertEquals("DE-2", NodeSelection.preferredOnStart("US-1", "DE-2"))
    }

    @Test
    fun lastNodeIsUsedWithoutFavorite() {
        assertEquals("US-1", NodeSelection.preferredOnStart("US-1", null))
        assertEquals("US-1", NodeSelection.preferredOnStart("US-1", ""))
        assertEquals("US-1", NodeSelection.preferredOnStart("US-1", "   "))
    }

    @Test
    fun nothingToChooseOnFreshInstall() {
        assertEquals("", NodeSelection.preferredOnStart(null, null))
        assertEquals("", NodeSelection.preferredOnStart("", " "))
    }

    @Test
    fun trimmedValuesAreCompared() {
        assertEquals("DE-2", NodeSelection.preferredOnStart(" US-1 ", " DE-2 "))
        assertTrue(NodeSelection.isConsistent("DE-2", " DE-2 "))
    }

    @Test
    fun differentFavoriteAndLastNodeAreInconsistent() {
        assertFalse(
            "шторка и список серверов показывали разные узлы",
            NodeSelection.isConsistent("US-1", "DE-2")
        )
        assertFalse(NodeSelection.isConsistent(null, "DE-2"))
        assertTrue("без избранного согласовано всегда", NodeSelection.isConsistent("US-1", null))
    }

    @Test
    fun refreshResetsBothNodeKeys() {
        // Ключ избранного объявлен в TunnelVpnService (KEY_FAVORITE_NODE) —
        // здесь литерал, чтобы тест не тянул Android-класс сервиса.
        assertEquals(
            listOf("last_node", "favorite_node"),
            NodeSelection.keysToResetOnRefresh("favorite_node")
        )
    }
}
