package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Строки списка Smart DNS: статус и плашка, протокол, задержка, поиск, фильтры и сводка.
 *
 * `ServersFragment` на JVM не поднять (Android API), поэтому вся логика строк живёт в
 * чистом [SmartDnsListModel]. Тесты фиксируют важное для пользователя:
 *  - просроченная проверка не выдаёт старую задержку за актуальную;
 *  - плашка остаётся короткой, а причина уходит в подзаголовок;
 *  - поиск находит сервер по имени, адресу, протоколу и IP из DNS-ответа.
 */
class SmartDnsListModelTest {

    /** «Сейчас» для проверки свежести кэша (TTL — 6 часов). */
    private val now = 1_700_000_000_000L

    private val xboxDoh = entry("https://xbox-dns.ru/dns-query", "Xbox DNS (DoH)")
    private val xboxDot = entry("tls://xbox-dns.ru", "Xbox DNS (DoT)")
    private val xboxIpv4 = entry("111.88.96.54", "Xbox DNS (IPv4)")
    private val malwDoh = entry("https://dns.malw.link/dns-query", "Malw.link (DoH)")

    private val all = listOf(xboxDoh, xboxDot, xboxIpv4, malwDoh)

    @Test
    fun rowsBuildStatusLatencyAndProtocolLabels() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 90, ip = "142.250.1.1"),
            xboxDot.address to cached(
                GeminiProbe.Verdict.BLOCKED,
                httpMs = 40,
                reason = "регион заблокирован Google"
            ),
            // Просроченная запись: статус и задержка должны сброситься в «не проверен».
            xboxIpv4.address to cached(
                GeminiProbe.Verdict.OK,
                httpMs = 30,
                checkedAt = now - SmartDnsResultCache.TTL_MS - 1
            )
        )

        val rows = SmartDnsListModel.rows(
            entries = all,
            currentAddress = xboxDot.address,
            selectedAddress = xboxDoh.address,
            cache = cache,
            query = "",
            now = now
        )

        assertEquals(4, rows.size)
        // Текущий сервер всегда сверху, даже если регион закрыт.
        assertEquals(xboxDot.address, rows[0].address)

        val doh = rows.first { it.address == xboxDoh.address }
        assertEquals(GeminiRegions.Status.OK, doh.status)
        assertEquals(SmartDnsListModel.BADGE_OK, doh.badgeText)
        assertEquals("DoH", doh.protocolLabel)
        assertEquals(90, doh.latencyMs)
        assertEquals("142.250.1.1", doh.resolvedIp)
        assertTrue("сохранённый выбор подсвечивается", doh.isSelected)
        assertFalse("активен другой сервер", doh.isCurrent)

        val dot = rows.first { it.address == xboxDot.address }
        assertEquals(GeminiRegions.Status.UNSUPPORTED, dot.status)
        assertEquals(SmartDnsListModel.BADGE_BLOCKED, dot.badgeText)
        assertEquals("DoT", dot.protocolLabel)
        assertEquals(40, dot.latencyMs)
        assertTrue(dot.isCurrent)

        val udp = rows.first { it.address == xboxIpv4.address }
        assertEquals(GeminiRegions.Status.UNKNOWN, udp.status)
        assertEquals(SmartDnsListModel.BADGE_UNKNOWN, udp.badgeText)
        assertEquals("UDP", udp.protocolLabel)
        assertEquals("просроченная проверка не даёт задержку", -1, udp.latencyMs)
        assertNull("и IP из просроченной проверки не показываем", udp.resolvedIp)
    }

    @Test
    fun rowsShowShortErrorBadgeForFreshFailure() {
        val cache = mapOf(
            malwDoh.address to cached(
                GeminiProbe.Verdict.UNKNOWN,
                httpMs = -1,
                dnsMs = 10,
                reason = "таймаут DNS-запроса"
            )
        )

        val rows = SmartDnsListModel.rows(all, null, null, cache, "", now)

        val row = rows.first { it.address == malwDoh.address }
        assertEquals(GeminiRegions.Status.UNKNOWN, row.status)
        assertEquals("плашка остаётся короткой", SmartDnsListModel.BADGE_ERROR, row.badgeText)
        assertEquals("причина уходит в подзаголовок", "таймаут DNS-запроса", row.reason)
        assertEquals("задержку даёт DNS-запрос", 10, row.latencyMs)
    }

    @Test
    fun rowsSearchMatchesNameAddressProtocolAndResolvedIp() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 90, ip = "142.250.1.1")
        )

        assertEquals(
            listOf(malwDoh.address),
            SmartDnsListModel.rows(all, null, null, cache, "malw", now).map { it.address }
        )
        assertEquals(
            listOf(xboxDot.address),
            SmartDnsListModel.rows(all, null, null, cache, "tls://", now).map { it.address }
        )
        assertEquals(
            "поиск по протоколу находит оба DoH-сервера",
            2,
            SmartDnsListModel.rows(all, null, null, cache, "doh", now).size
        )
        assertEquals(
            "IP из DNS-ответа тоже участвует в поиске",
            listOf(xboxDoh.address),
            SmartDnsListModel.rows(all, null, null, cache, "142.250", now).map { it.address }
        )
    }

    @Test
    fun fastFilterUsesDnsLatencyNotFullHttpsTime() {
        val cache = mapOf(
            // HTTPS до Gemini медленный, но сам DNS быстрый — сервер «быстрый».
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, dnsMs = 20, httpMs = 480),
            // Обратный случай: DNS медленный, HTTPS быстрый — в «быстрые» не попадает.
            xboxIpv4.address to cached(GeminiProbe.Verdict.OK, dnsMs = 300, httpMs = 90),
            xboxDot.address to cached(GeminiProbe.Verdict.BLOCKED, dnsMs = 30, httpMs = 40)
        )
        val rows = SmartDnsListModel.rows(all, null, null, cache, "", now)
        val counts = SmartDnsListModel.filterCounts(rows)

        assertEquals(4, counts.all)
        assertEquals("рабочих для Gemini — два", 2, counts.gemini)
        assertEquals("быстрых по DNS (1..149 мс) — два", 2, counts.fast)

        assertEquals(
            setOf(xboxDoh.address, xboxDot.address),
            SmartDnsListModel.filterRows(rows, SmartDnsListModel.Filter.FAST)
                .map { it.address }.toSet()
        )

        // Показ не изменился: в строке по-прежнему полная задержка (HTTPS важнее DNS).
        val doh = rows.first { it.address == xboxDoh.address }
        assertEquals(480, doh.latencyMs)
        assertEquals(20, doh.dnsLatencyMs)
    }

    @Test
    fun fastFilterFallsBackToTotalLatencyWhenDnsIsUnknown() {
        val cache = mapOf(
            // DNS-задержка не измерена (`-1`): решает полная, как раньше.
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, dnsMs = -1, httpMs = 60)
        )
        val rows = SmartDnsListModel.rows(all, null, null, cache, "", now)

        assertEquals(
            listOf(xboxDoh.address),
            SmartDnsListModel.filterRows(rows, SmartDnsListModel.Filter.FAST)
                .map { it.address }
        )
        assertEquals(1, SmartDnsListModel.filterCounts(rows).fast)
    }

    @Test
    fun summaryCountsStatusesAndAveragesMeasuredLatency() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 90),
            xboxIpv4.address to cached(GeminiProbe.Verdict.OK, httpMs = 200),
            xboxDot.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 40)
        )

        val summary = SmartDnsListModel.summary(all, cache, now)

        assertEquals(4, summary.total)
        assertEquals(2, summary.ok)
        assertEquals(1, summary.blocked)
        assertEquals("непроверенный сервер — UNKNOWN", 1, summary.unknown)
        assertEquals("средний пинг по измеренным: (90+200+40)/3", 110, summary.averageLatencyMs)
    }

    /** Запись каталога: адрес и подпись, как в пресетах [SmartDnsCatalog]. */
    private fun entry(address: String, name: String) =
        SmartDnsCatalog.SmartDnsEntry(address, name)

    /** Запись кэша проверок: вердикт, задержки, IP, причина и время проверки. */
    private fun cached(
        verdict: GeminiProbe.Verdict,
        httpMs: Int = 100,
        dnsMs: Int = 20,
        ip: String? = "142.250.1.1",
        reason: String? = null,
        checkedAt: Long = now
    ) = SmartDnsResultCache.Entry(
        verdict = verdict,
        resolvedIp = ip,
        dnsLatencyMs = dnsMs,
        httpLatencyMs = httpMs,
        httpCode = 200,
        reason = reason,
        checkedAt = checkedAt
    )
}
