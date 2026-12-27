package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кэш проверок Smart DNS: TTL, вердикт, порядок выбора и устойчивость к битому JSON. */
class SmartDnsResultCacheTest {

    private val now = 1_700_000_000_000L

    private fun entry(
        verdict: GeminiProbe.Verdict = GeminiProbe.Verdict.OK,
        checkedAt: Long = now,
        dnsLatencyMs: Int = 18,
        httpLatencyMs: Int = 240,
        httpCode: Int = 200,
        reason: String? = null
    ) = SmartDnsResultCache.Entry(
        verdict = verdict,
        resolvedIp = "142.250.1.1",
        dnsLatencyMs = dnsLatencyMs,
        httpLatencyMs = httpLatencyMs,
        httpCode = httpCode,
        reason = reason,
        checkedAt = checkedAt
    )

    @Test
    fun roundTripKeepsFreshEntries() {
        val entries = mutableMapOf(
            "111.88.96.54" to entry(),
            "https://xbox-dns.ru/dns-query" to entry(
                verdict = GeminiProbe.Verdict.BLOCKED,
                httpCode = 451,
                reason = "регион заблокирован Google"
            )
        )

        val parsed = SmartDnsResultCache.parse(SmartDnsResultCache.serialize(entries, now))

        assertEquals(2, parsed.size)
        assertEquals(GeminiProbe.Verdict.OK, parsed["111.88.96.54"]?.verdict)
        assertEquals("142.250.1.1", parsed["111.88.96.54"]?.resolvedIp)
        assertEquals(18, parsed["111.88.96.54"]?.dnsLatencyMs)
        assertEquals(240, parsed["111.88.96.54"]?.httpLatencyMs)
        assertEquals(200, parsed["111.88.96.54"]?.httpCode)
        assertNull(parsed["111.88.96.54"]?.reason)
        assertEquals(now, parsed["111.88.96.54"]?.checkedAt)

        val blocked = parsed["https://xbox-dns.ru/dns-query"]
        assertEquals(GeminiProbe.Verdict.BLOCKED, blocked?.verdict)
        assertEquals(451, blocked?.httpCode)
        assertEquals("регион заблокирован Google", blocked?.reason)
    }

    @Test
    fun entryExpiresAfterSixHours() {
        assertEquals(6L * 60L * 60L * 1000L, SmartDnsResultCache.TTL_MS)

        val fresh = entry(checkedAt = now - SmartDnsResultCache.TTL_MS)
        assertTrue(SmartDnsResultCache.isFresh(fresh, now))

        val stale = entry(checkedAt = now - SmartDnsResultCache.TTL_MS - 1)
        assertFalse(SmartDnsResultCache.isFresh(stale, now))

        // Просроченные записи не попадают в хранилище.
        val text = SmartDnsResultCache.serialize(mapOf("111.88.96.54" to stale), now)
        assertTrue(SmartDnsResultCache.parse(text).isEmpty())
        assertFalse(SmartDnsResultCache.isFresh(null, now))
    }

    @Test
    fun geminiStatusMapsVerdicts() {
        assertEquals(
            GeminiRegions.Status.OK,
            SmartDnsResultCache.geminiStatus(entry(), now)
        )
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            SmartDnsResultCache.geminiStatus(entry(GeminiProbe.Verdict.BLOCKED), now)
        )
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            SmartDnsResultCache.geminiStatus(entry(GeminiProbe.Verdict.UNKNOWN), now)
        )
        assertEquals(GeminiRegions.Status.UNKNOWN, SmartDnsResultCache.geminiStatus(null, now))
        // Просроченный OK — снова «не проверено».
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            SmartDnsResultCache.geminiStatus(entry(checkedAt = now - SmartDnsResultCache.TTL_MS - 1), now)
        )
    }

    @Test
    fun rankForPickOrdersOkBeforeUnknownBeforeUnsupported() {
        val ok = SmartDnsResultCache.rankForPick(entry(), now)
        val unknown = SmartDnsResultCache.rankForPick(entry(GeminiProbe.Verdict.UNKNOWN), now)
        val blocked = SmartDnsResultCache.rankForPick(entry(GeminiProbe.Verdict.BLOCKED), now)
        val expired = SmartDnsResultCache.rankForPick(
            entry(checkedAt = now - SmartDnsResultCache.TTL_MS - 1),
            now
        )

        assertEquals(0, ok)
        assertEquals(1, unknown)
        assertEquals(2, blocked)
        assertTrue(ok < unknown && unknown < blocked)
        // Просроченная запись равна «не проверено».
        assertEquals(1, expired)
        assertEquals(1, SmartDnsResultCache.rankForPick(null, now))
    }

    @Test
    fun totalLatencyPrefersHttpOverDns() {
        assertEquals(240, SmartDnsResultCache.totalLatencyMs(entry()))
        assertEquals(18, SmartDnsResultCache.totalLatencyMs(entry(httpLatencyMs = 0)))
        assertEquals(-1, SmartDnsResultCache.totalLatencyMs(entry(dnsLatencyMs = 0, httpLatencyMs = 0)))
        assertEquals(-1, SmartDnsResultCache.totalLatencyMs(null))
    }

    @Test
    fun brokenJsonGivesEmptyCache() {
        assertTrue(SmartDnsResultCache.parse(null).isEmpty())
        assertTrue(SmartDnsResultCache.parse("").isEmpty())
        assertTrue(SmartDnsResultCache.parse("{не json").isEmpty())
        // Запись без времени проверки бесполезна.
        assertTrue(SmartDnsResultCache.parse("""{"111.88.96.54":{"v":"ok"}}""").isEmpty())
    }
}
