package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кэш «узел → страна выхода»: сериализация в SharedPreferences и TTL. */
class NodeCountryCacheTest {

    private val now = 1_700_000_000_000L

    @Test
    fun roundTripKeepsFreshEntries() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "de", now)
        NodeCountryCache.put(entries, "HK-1", "HK", now)

        val parsed = NodeCountryCache.parse(NodeCountryCache.serialize(entries, now))

        assertEquals("DE", parsed["DE-0"]?.country)
        assertEquals("HK", parsed["HK-1"]?.country)
        assertEquals(now, parsed["DE-0"]?.checkedAt)
    }

    @Test
    fun dropsExpiredEntriesOnSerialize() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "DE", now - NodeCountryCache.TTL_MS - 1)

        assertTrue(NodeCountryCache.parse(NodeCountryCache.serialize(entries, now)).isEmpty())
    }

    @Test
    fun statusIsDerivedFromCountry() {
        assertEquals(
            GeminiRegions.Status.OK,
            NodeCountryCache.status(NodeCountryCache.Entry("DE", now), now)
        )
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            NodeCountryCache.status(NodeCountryCache.Entry("HK", now), now)
        )
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(null, now))
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            NodeCountryCache.status(
                NodeCountryCache.Entry("DE", now - NodeCountryCache.TTL_MS - 1),
                now
            )
        )
    }

    @Test
    fun ignoresBrokenJson() {
        assertTrue(NodeCountryCache.parse(null).isEmpty())
        assertTrue(NodeCountryCache.parse("не json").isEmpty())
    }

    @Test
    fun ignoresInvalidCountryCode() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "Германия", now)
        assertTrue(entries.isEmpty())
    }
}
