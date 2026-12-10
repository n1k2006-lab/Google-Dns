package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Test

/** Метки в списках: проверено / по тегу / закрыт / не проверен. */
class NodeStatusViewTest {

    private val now = 1_700_000_000_000L

    @Test
    fun verifiedEntryWins() {
        val state = NodeStatusView.of(
            "RU-0",
            NodeCountryCache.Entry("RU", now, pageOk = true),
            now
        )
        assertEquals(GeminiRegions.Status.OK, state.status)
        assertEquals(true, state.verified)
        assertEquals("✅ Gemini", NodeStatusView.badge(state))
        assertEquals(0, NodeStatusView.rank(state))
    }

    @Test
    fun tagIsUsedBeforeVerification() {
        val de = NodeStatusView.of("DE-3", null, now)
        assertEquals(GeminiRegions.Status.OK, de.status)
        assertEquals(false, de.verified)
        assertEquals("✅ по тегу", NodeStatusView.badge(de))
        assertEquals(1, NodeStatusView.rank(de))

        val ru = NodeStatusView.of("RU-1", null, now)
        assertEquals(GeminiRegions.Status.UNSUPPORTED, ru.status)
        assertEquals("🚫 по тегу", NodeStatusView.badge(ru))
        assertEquals(3, NodeStatusView.rank(ru))
    }

    @Test
    fun unknownTagMeansNotVerified() {
        val state = NodeStatusView.of("EU-7", null, now)
        assertEquals(GeminiRegions.Status.UNKNOWN, state.status)
        assertEquals(false, state.verified)
        assertEquals("❔ не проверен", NodeStatusView.badge(state))
        assertEquals(2, NodeStatusView.rank(state))
    }

    @Test
    fun verifiedBlockedBeatsTag() {
        val state = NodeStatusView.of(
            "DE-0",
            NodeCountryCache.Entry("DE", now, pageBlocked = true),
            now
        )
        assertEquals(GeminiRegions.Status.UNSUPPORTED, state.status)
        assertEquals(true, state.verified)
        assertEquals("🚫 Gemini нет", NodeStatusView.badge(state))
    }

    @Test
    fun geoVerdictIsNotShownAsPageVerified() {
        // Гео-IP сказал «RU», но страницу не открывали — это не «подтверждённый» 🚫.
        val blocked = NodeStatusView.of("DE-0", NodeCountryCache.Entry("RU", now), now)
        assertEquals(GeminiRegions.Status.UNSUPPORTED, blocked.status)
        assertEquals(true, blocked.verified)
        assertEquals(false, blocked.byPage)
        assertEquals("🚫 по гео-IP", NodeStatusView.badge(blocked))

        val ok = NodeStatusView.of("RU-0", NodeCountryCache.Entry("DE", now), now)
        assertEquals(GeminiRegions.Status.OK, ok.status)
        assertEquals("✅ по гео-IP", NodeStatusView.badge(ok))
    }

    @Test
    fun trustedNodeCountsAsPageVerified() {
        val entries = mutableMapOf<String, NodeCountryCache.Entry>()
        NodeCountryCache.markTrusted(entries, "RU-9", "RU", now)

        val state = NodeStatusView.of("RU-9", entries["RU-9"], now)

        assertEquals(GeminiRegions.Status.OK, state.status)
        assertEquals(true, state.byPage)
        assertEquals("✅ Gemini", NodeStatusView.badge(state))
    }
}
