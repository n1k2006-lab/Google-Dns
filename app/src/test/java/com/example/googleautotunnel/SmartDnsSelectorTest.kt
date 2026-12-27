package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Выбор Smart DNS: что включить при старте, куда переключиться и в каком порядке
 * показать список серверов.
 *
 * Сам `TunnelVpnService` на JVM не поднять (Android API + libbox), поэтому правила
 * выбора живут в чистом [SmartDnsSelector]. Тесты фиксируют важное для пользователя:
 *  - выбранный вручную сервер не «прыгает» без причины;
 *  - заблокированный сервер обходится, только если есть подтверждённый рабочий;
 *  - в списке сверху всегда текущий, дальше — рабочие и быстрые.
 */
class SmartDnsSelectorTest {

    /** «Сейчас» для проверки свежести кэша (TTL — 6 часов). */
    private val now = 1_700_000_000_000L

    private val xboxDoh = entry("https://xbox-dns.ru/dns-query", "Xbox DNS (DoH)")
    private val xboxDot = entry("tls://xbox-dns.ru", "Xbox DNS (DoT)")
    private val xboxIpv4 = entry("111.88.96.54", "Xbox DNS (IPv4)")
    private val malwDoh = entry("https://dns.malw.link/dns-query", "Malw.link (DoH)")

    private val all = listOf(xboxDoh, xboxDot, xboxIpv4, malwDoh)

    @Test
    fun pickOnStartUsesAddressFromServerListFirst() {
        val cache = mapOf(xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 90))

        val picked = SmartDnsSelector.pickOnStart(
            entries = all,
            selectedAddress = malwDoh.address,
            preferredAddress = "111.88.96.54:53",
            cache = cache,
            now = now
        )

        assertEquals("тап по строке списка важнее сохранённого выбора", xboxIpv4, picked)
    }

    @Test
    fun pickOnStartKeepsAddressEvenIfNotInCatalog() {
        val picked = SmartDnsSelector.pickOnStart(
            entries = all,
            selectedAddress = "",
            preferredAddress = "https://dns.example.org/dns-query",
            cache = emptyMap(),
            now = now
        )

        assertEquals(
            "адрес из списка серверов не обязан быть в каталоге",
            "https://dns.example.org/dns-query",
            picked?.address
        )
        assertEquals("dns.example.org", picked?.name)
    }

    @Test
    fun pickOnStartKeepsSelectedWhenOkOrUnknown() {
        val cache = mapOf(
            xboxDot.address to cached(GeminiProbe.Verdict.OK, httpMs = 120),
            xboxIpv4.address to cached(GeminiProbe.Verdict.UNKNOWN, httpMs = -1)
        )

        assertEquals(
            "подтверждённый сервер остаётся",
            xboxDot,
            SmartDnsSelector.pickOnStart(all, xboxDot.address, null, cache, now)
        )
        assertEquals(
            "непроверенный сервер тоже не меняем без причины",
            xboxIpv4,
            SmartDnsSelector.pickOnStart(all, xboxIpv4.address, null, cache, now)
        )
    }

    @Test
    fun pickOnStartBypassesBlockedSelectedForFreshOk() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 400),
            malwDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 150)
        )

        val picked = SmartDnsSelector.pickOnStart(all, xboxDoh.address, null, cache, now)

        assertEquals("свежий OK обходит заблокированный сервер", malwDoh, picked)
    }

    @Test
    fun pickOnStartKeepsBlockedSelectedWithoutWorkingAlternative() {
        val cache = mapOf(xboxDoh.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 400))

        val picked = SmartDnsSelector.pickOnStart(all, xboxDoh.address, null, cache, now)

        assertEquals(
            "другого подтверждённого сервера нет — остаётся текущий",
            xboxDoh,
            picked
        )
    }

    @Test
    fun pickOnStartIgnoresStaleVerdicts() {
        val stale = mapOf(
            xboxDoh.address to cached(
                GeminiProbe.Verdict.BLOCKED,
                httpMs = 400,
                checkedAt = now - SmartDnsResultCache.TTL_MS - 1L
            ),
            malwDoh.address to cached(
                GeminiProbe.Verdict.OK,
                httpMs = 100,
                checkedAt = now - SmartDnsResultCache.TTL_MS - 1L
            )
        )

        val picked = SmartDnsSelector.pickOnStart(all, xboxDoh.address, null, stale, now)

        assertEquals("просроченный вердикт не считается блокировкой", xboxDoh, picked)
    }

    @Test
    fun pickOnStartChoosesFastestOkWithoutSelection() {
        val cache = mapOf(
            xboxDot.address to cached(GeminiProbe.Verdict.OK, httpMs = 320),
            malwDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 110),
            xboxIpv4.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 40)
        )

        val picked = SmartDnsSelector.pickOnStart(all, "", null, cache, now)

        assertEquals("выбора нет — самый быстрый рабочий сервер", malwDoh, picked)
    }

    @Test
    fun pickOnStartFallsBackToFirstEntryWithoutCache() {
        assertEquals(
            "без проверок берём первый сервер каталога",
            xboxDoh,
            SmartDnsSelector.pickOnStart(all, "", null, emptyMap(), now)
        )
    }

    @Test
    fun pickOnStartReturnsNullForEmptyCatalog() {
        assertNull(SmartDnsSelector.pickOnStart(emptyList(), xboxDoh.address, null, emptyMap(), now))
    }

    @Test
    fun pickNextSkipsCurrentAddress() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 60),
            xboxDot.address to cached(GeminiProbe.Verdict.OK, httpMs = 200)
        )

        val next = SmartDnsSelector.pickNext(all, xboxDoh.address, cache, now)

        assertEquals("текущий сервер повторно не выбирается", xboxDot, next)
    }

    @Test
    fun pickNextPrefersOkThenUnknownThenUnsupported() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 10),
            xboxDot.address to cached(GeminiProbe.Verdict.UNKNOWN, httpMs = 10),
            xboxIpv4.address to cached(GeminiProbe.Verdict.OK, httpMs = 900)
        )

        val next = SmartDnsSelector.pickNext(all, malwDoh.address, cache, now)

        assertEquals("OK важнее UNKNOWN и UNSUPPORTED даже при худшем пинге", xboxIpv4, next)
    }

    @Test
    fun pickNextSortsByFastestLatencyWithinStatus() {
        val slow = entry("tls://slow.example.org", "Slow DoT")
        val fast = entry("tls://fast.example.org", "Fast DoT")
        val entries = listOf(xboxDoh, slow, fast)
        val cache = mapOf(
            slow.address to cached(GeminiProbe.Verdict.OK, httpMs = 480),
            fast.address to cached(GeminiProbe.Verdict.OK, httpMs = 95)
        )

        val next = SmartDnsSelector.pickNext(entries, xboxDoh.address, cache, now)

        assertEquals("внутри одного статуса первым идёт самый быстрый", fast, next)
    }

    @Test
    fun pickNextReturnsNullForSingleServer() {
        assertNull(
            "в списке один сервер — переключаться некуда",
            SmartDnsSelector.pickNext(listOf(xboxDoh), xboxDoh.address, emptyMap(), now)
        )
    }

    @Test
    fun orderForDisplayKeepsCurrentFirst() {
        val cache = mapOf(
            xboxDoh.address to cached(GeminiProbe.Verdict.OK, httpMs = 90),
            xboxDot.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 30),
            xboxIpv4.address to cached(GeminiProbe.Verdict.OK, httpMs = 120)
        )

        val ordered = SmartDnsSelector.orderForDisplay(all, xboxDot.address, cache, now)

        assertEquals("текущий сервер всегда сверху, даже если регион закрыт", xboxDot, ordered[0])
        assertEquals("следом самый быстрый рабочий", xboxDoh, ordered[1])
        assertEquals(xboxIpv4, ordered[2])
    }

    @Test
    fun orderForDisplaySortsByStatusThenLatency() {
        val cache = mapOf(
            malwDoh.address to cached(GeminiProbe.Verdict.UNKNOWN, httpMs = -1),
            xboxIpv4.address to cached(GeminiProbe.Verdict.OK, httpMs = 300),
            xboxDot.address to cached(GeminiProbe.Verdict.BLOCKED, httpMs = 20)
        )

        val ordered = SmartDnsSelector.orderForDisplay(all, "", cache, now)

        assertEquals(listOf(xboxIpv4, malwDoh, xboxDoh, xboxDot), ordered)
    }

    /** Запись каталога: адрес и подпись, как в пресетах [SmartDnsCatalog]. */
    private fun entry(address: String, name: String) =
        SmartDnsCatalog.SmartDnsEntry(address, name)

    /** Запись кэша проверок: вердикт, задержка HTTPS и время проверки. */
    private fun cached(
        verdict: GeminiProbe.Verdict,
        httpMs: Int = 100,
        checkedAt: Long = now
    ) = SmartDnsResultCache.Entry(
        verdict = verdict,
        resolvedIp = "142.250.1.1",
        dnsLatencyMs = 20,
        httpLatencyMs = httpMs,
        httpCode = 200,
        reason = null,
        checkedAt = checkedAt
    )
}
