package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кэш состояния узла: страна, страница Gemini, доверие и TTL. */
class NodeCountryCacheTest {

    private val now = 1_700_000_000_000L

    @Test
    fun roundTripKeepsFreshEntries() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "de", now)
        NodeCountryCache.put(entries, "RU-1", "RU", now, pageOk = true)

        val parsed = NodeCountryCache.parse(NodeCountryCache.serialize(entries, now))

        assertEquals("DE", parsed["DE-0"]?.country)
        assertEquals("RU", parsed["RU-1"]?.country)
        assertTrue(parsed["RU-1"]?.pageOk == true)
        assertEquals(now, parsed["DE-0"]?.checkedAt)
    }

    @Test
    fun dropsExpiredEntriesOnSerialize() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.put(entries, "DE-0", "DE", now - NodeCountryCache.TTL_MS - 1)

        assertTrue(NodeCountryCache.parse(NodeCountryCache.serialize(entries, now)).isEmpty())
    }

    @Test
    fun statusIsDerivedFromCountryAndPage() {
        assertEquals(
            GeminiRegions.Status.OK,
            NodeCountryCache.status(NodeCountryCache.Entry("DE", now), now)
        )
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            NodeCountryCache.status(NodeCountryCache.Entry("RU", now), now)
        )
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(null, now))
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            NodeCountryCache.status(NodeCountryCache.Entry("DE", now - NodeCountryCache.TTL_MS - 1), now)
        )
    }

    @Test
    fun pageVerdictOverridesCountry() {
        // Гео-база сказала «RU», но страница Gemini открылась — верим странице.
        val pageOk = NodeCountryCache.Entry("RU", now, pageOk = true)
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(pageOk, now))

        // Гео-база сказала «DE», но страница показала заглушку — блокируем.
        val pageBlocked = NodeCountryCache.Entry("DE", now, pageBlocked = true)
        assertEquals(GeminiRegions.Status.UNSUPPORTED, NodeCountryCache.status(pageBlocked, now))
    }

    @Test
    fun trustedNodeStaysOkAndLivesLonger() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(entries, "RU-9", "RU", now)
        val entry = entries["RU-9"]

        assertTrue(NodeCountryCache.isTrusted(entry, now))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entry, now))

        // Через 20 дней доверие ещё живо, а обычная проверка уже нет.
        val in20Days = now + 20L * 24L * 60L * 60L * 1000L
        assertTrue(NodeCountryCache.isTrusted(entry, in20Days))
        assertFalse(NodeCountryCache.isFresh(entry, in20Days))
        assertEquals(GeminiRegions.Status.OK, NodeCountryCache.status(entry, in20Days))

        // Через 31 день доверие истекло, данные устарели — нужна новая проверка.
        val in31Days = now + 31L * 24L * 60L * 60L * 1000L
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(entry, in31Days))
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
        assertEquals(null, entries["DE-0"]?.country)
        // Запись сохранилась (может прийти из проверки страницы), но страна не распознана.
        assertEquals(GeminiRegions.Status.UNKNOWN, NodeCountryCache.status(entries["DE-0"], now))
    }
}
