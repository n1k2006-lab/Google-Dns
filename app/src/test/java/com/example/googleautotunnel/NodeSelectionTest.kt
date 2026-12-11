package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Избранное (набор), чёрный список и `last_node`.
 *
 * Теги узлов стабильны (`DE-a1b2c3d4`), поэтому обновление подписки больше не повод
 * сбрасывать избранное: проверяем и сами наборы, и перенос старого `favorite_node`.
 */
class NodeSelectionTest {

    private val de = "DE-a1b2c3d4"
    private val nl = "NL-0f3c9d21"
    private val us = "US-5b8c11aa"

    @Test
    fun firstFavoriteWinsOnStart() {
        assertEquals(de, NodeSelection.preferredOnStart(us, linkedSetOf(de, nl)))
    }

    @Test
    fun lastNodeIsUsedWithoutFavorites() {
        assertEquals(us, NodeSelection.preferredOnStart(us, emptySet()))
        assertEquals(us, NodeSelection.preferredOnStart(us, setOf(" ", "")))
        assertEquals(us, NodeSelection.preferredOnStart(" $us ", emptyList()))
    }

    @Test
    fun nothingToChooseOnFreshInstall() {
        assertEquals("", NodeSelection.preferredOnStart(null, emptySet()))
        assertEquals("", NodeSelection.preferredOnStart("", setOf(" ")))
    }

    @Test
    fun trimmedValuesAreCompared() {
        assertEquals(de, NodeSelection.preferredOnStart(" $us ", setOf(" $de ")))
        assertTrue(NodeSelection.isConsistent(de, setOf(" $de ")))
    }

    @Test
    fun lastNodeMustBeOneOfFavorites() {
        assertTrue("last_node входит в набор — всё согласовано", NodeSelection.isConsistent(de, setOf(de, nl)))
        assertFalse(
            "шторка и список серверов показывали разные узлы",
            NodeSelection.isConsistent(us, setOf(de, nl))
        )
        assertFalse(NodeSelection.isConsistent(null, setOf(de)))
        assertTrue("без избранного согласовано всегда", NodeSelection.isConsistent(us, emptySet()))
    }

    @Test
    fun refreshKeepsFavoritesAndBlacklist() {
        // Сбрасываем только last_node: избранное и 🙈 привязаны к стабильным тегам.
        assertEquals(listOf("last_node"), NodeSelection.keysToResetOnRefresh())
        assertEquals("last_node", NodeSelection.KEY_LAST_NODE)
    }

    @Test
    fun parsesJsonSetInOrderAndIgnoresBlanks() {
        val parsed = NodeSelection.parseSet("""["$de"," $nl ","","$de"]""")
        assertEquals(listOf(de, nl), parsed.toList())
    }

    @Test
    fun parsesLegacyRawList() {
        // Так ключ могли записать вручную или старая версия: запятые/переносы строк.
        assertEquals(
            setOf("DE-a1b2c3d4", "NL-0f3c9d21"),
            NodeSelection.parseSet("DE-a1b2c3d4\n NL-0f3c9d21 ")
        )
        assertEquals(emptySet<String>(), NodeSelection.parseSet(null))
        assertEquals(emptySet<String>(), NodeSelection.parseSet("  "))
        // Битый JSON не должен ронять приложение.
        assertEquals(emptySet<String>(), NodeSelection.parseSet("[не json"))
    }

    @Test
    fun serializesSetAsJsonArray() {
        assertEquals("""["$de","$nl"]""", NodeSelection.serializeSet(listOf(de, nl)))
        assertEquals("[]", NodeSelection.serializeSet(emptySet()))
    }

    @Test
    fun serializedSetRoundTrips() {
        val saved = NodeSelection.serializeSet(linkedSetOf(de, nl, us))
        assertEquals(listOf(de, nl, us), NodeSelection.parseSet(saved).toList())
    }

    @Test
    fun mergesLegacySingleFavorite() {
        assertEquals(linkedSetOf(nl), NodeSelection.merge(null, nl))
        assertEquals(linkedSetOf(de, nl), NodeSelection.merge("""["$de"]""", nl))
        assertEquals(emptySet<String>(), NodeSelection.merge(null, "  "))
        // Старый ключ не должен затирать уже сохранённый набор.
        assertEquals(linkedSetOf(de, nl), NodeSelection.merge("""["$de","$nl"]""", de))
    }

    @Test
    fun toggleAddsAndRemoves() {
        assertEquals(setOf(de), NodeSelection.toggle(emptySet(), de))
        assertEquals(emptySet<String>(), NodeSelection.toggle(setOf(de), de))
        assertEquals(setOf(de, nl), NodeSelection.toggle(setOf(de), nl))
        assertEquals(emptySet<String>(), NodeSelection.toggle(emptySet(), " "))
    }

    @Test
    fun retainExistingDropsNodesGoneFromSubscription() {
        assertEquals(
            setOf(de),
            NodeSelection.retainExisting(listOf(de, nl, us), listOf(de, "AU-12345678"))
        )
        assertEquals(emptySet<String>(), NodeSelection.retainExisting(listOf(nl), emptyList()))
        assertEquals(listOf(de, nl), NodeSelection.retainExisting(listOf(de, nl), listOf(de, nl)).toList())
    }

    @Test
    fun keysMatchServiceLiterals() {
        // TunnelVpnService читает те же ключи: значения не должны разъезжаться.
        assertEquals("favorite_node", NodeSelection.KEY_FAVORITE_NODE)
        assertEquals("favorite_nodes", NodeSelection.KEY_FAVORITE_NODES)
        assertEquals("blacklisted_nodes", NodeSelection.KEY_BLACKLISTED_NODES)
    }
}

