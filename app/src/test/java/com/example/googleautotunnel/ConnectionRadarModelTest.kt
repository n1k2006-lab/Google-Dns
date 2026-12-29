package com.example.googleautotunnel

import com.example.googleautotunnel.ConnectionRadarModel.Category
import com.example.googleautotunnel.ConnectionRadarModel.Filter
import com.example.googleautotunnel.ConnectionRadarModel.buildRows
import com.example.googleautotunnel.ConnectionRadarModel.classifyCategory
import com.example.googleautotunnel.ConnectionRadarModel.extractCountryCode
import com.example.googleautotunnel.ConnectionRadarModel.filterCounts
import com.example.googleautotunnel.ConnectionRadarModel.filterRows
import com.example.googleautotunnel.ConnectionRadarModel.formatBytes
import com.example.googleautotunnel.ConnectionRadarModel.formatEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Модель «Радара соединений»: категории цепочек, страны, подписи и скорости.
 *
 * Логика чистая и лежит в [ConnectionRadarModel] именно ради этих тестов: ошибка в
 * классификации chains показывала бы direct-потоки как proxy, а неверная дельта
 * счётчиков рисовала бы фейковые всплески скорости каждые две секунды.
 */
class ConnectionRadarModelTest {

    private fun raw(
        id: String,
        host: String = "",
        ip: String = "1.1.1.1",
        port: Int = 443,
        network: String = "tcp",
        inboundType: String = "tun/tun-in",
        chains: List<String> = listOf("DE-a1b2c3d4", "auto", "proxy"),
        rule: String = "final",
        rulePayload: String = "",
        upload: Long = 0L,
        download: Long = 0L,
        start: String = "2026-12-29T12:00:00Z"
    ): ClashApiClient.RawConnection = ClashApiClient.RawConnection(
        id = id,
        host = host,
        destinationIp = ip,
        destinationPort = port,
        network = network,
        inboundType = inboundType,
        chains = chains,
        rule = rule,
        rulePayload = rulePayload,
        uploadBytes = upload,
        downloadBytes = download,
        start = start
    )

    private fun snapshot(
        vararg connections: ClashApiClient.RawConnection,
        uploadTotal: Long = 0L,
        downloadTotal: Long = 0L
    ): ClashApiClient.ConnectionsSnapshot =
        ClashApiClient.ConnectionsSnapshot(uploadTotal, downloadTotal, connections.toList())

    @Test
    fun classifyCategory_prefersRejectAndIgnoresChainOrder() {
        assertEquals(Category.PROXY, classifyCategory(listOf("DE-a1b2c3d4", "auto", "proxy")))
        // Тот же набор в обратном порядке — та же категория.
        assertEquals(Category.PROXY, classifyCategory(listOf("proxy", "auto", "DE-a1b2c3d4")))
        assertEquals(Category.DIRECT, classifyCategory(listOf("direct")))
        assertEquals(Category.REJECT, classifyCategory(listOf("DE-a1b2c3d4", "reject")))
        assertEquals(Category.REJECT, classifyCategory(listOf("block")))
        assertEquals(Category.REJECT, classifyCategory(emptyList(), rule = "reject"))
        assertEquals(Category.REJECT, classifyCategory(listOf("direct"), rule = " Reject "))
        assertEquals(Category.PROXY, classifyCategory(emptyList(), rule = "final"))
    }

    @Test
    fun classifyCategory_treatsProbeChainsAsProxyLinks() {
        // probe-слоты скана Gemini — тоже прокси-звенья, даже рядом с direct.
        assertEquals(Category.PROXY, classifyCategory(listOf("probe-1", "direct")))
        assertEquals(Category.PROXY, classifyCategory(listOf("probe-2", "DE-a1b2c3d4")))
        assertEquals(Category.PROXY, classifyCategory(listOf("probe", "direct")))
        assertEquals(Category.DIRECT, classifyCategory(listOf("direct", "dns-out")))
    }

    @Test
    fun extractCountryCode_findsTagAnywhereAndSkipsEu() {
        assertEquals("DE", extractCountryCode(listOf("DE-a1b2c3d4", "auto", "proxy")))
        assertEquals("NL", extractCountryCode(listOf("auto", "proxy", "NL-0f0f")))
        assertEquals("NL", extractCountryCode(listOf("EU-aaaa", "NL-bbbb")))
        assertNull(extractCountryCode(listOf("EU-aaaa", "auto", "proxy")))
        assertNull(extractCountryCode(emptyList()))
    }

    @Test
    fun formatEndpoint_prefersHostAndBracketsIpv6() {
        assertEquals(
            "gemini.google.com:443",
            formatEndpoint("gemini.google.com", "142.250.185.78", 443)
        )
        assertEquals("142.250.185.78:443", formatEndpoint("", "142.250.185.78", 443))
        assertEquals("[2001:db8::1]:443", formatEndpoint("", "2001:db8::1", 443))
        assertEquals("[2001:db8::1]", formatEndpoint("", "[2001:db8::1]", 0))
        assertEquals("example.com", formatEndpoint("  example.com  ", "1.1.1.1", 0))
        assertEquals("—", formatEndpoint("", "", 443))
        assertEquals("—", formatEndpoint("   ", "   ", 0))
    }

    @Test
    fun formatBytes_formatsRussianUnitsAndClampsNegatives() {
        assertEquals("0 Б", formatBytes(0))
        assertEquals("0 Б", formatBytes(-1024))
        assertEquals("512 Б", formatBytes(512))
        assertEquals("1.4 КБ", formatBytes(1_434))
        assertEquals("18.2 МБ", formatBytes(19_084_083))
        assertEquals("1.1 ГБ", formatBytes(1_181_116_006))
    }

    @Test
    fun buildRows_computesSpeedsFromCountersAndIgnoresRegression() {
        val current = snapshot(
            raw(id = "a", host = "gemini.google.com", upload = 2_000, download = 10_000),
            raw(id = "b", host = "slow.example", upload = 500, download = 500),
            raw(id = "c", host = "new.example", upload = 900, download = 900)
        )
        val previous = mapOf("a" to (1_000L to 5_000L), "b" to (500L to 1_000L))

        val rows = buildRows(current, previous, 1_000L)

        val fast = rows.first { it.id == "a" }
        assertEquals(5_000L, fast.rxBytesPerSec)
        assertEquals(1_000L, fast.txBytesPerSec)
        assertEquals(12_000L, fast.totalBytes)

        val regressed = rows.first { it.id == "b" }
        assertEquals("убывшая дельта — не скорость", 0L, regressed.rxBytesPerSec)
        assertEquals(0L, regressed.txBytesPerSec)

        val fresh = rows.first { it.id == "c" }
        assertEquals("новое соединение не даёт всплеска", 0L, fresh.rxBytesPerSec)
        assertEquals(0L, fresh.txBytesPerSec)

        assertEquals("самый быстрый поток обязан быть первым", "a", rows.first().id)
    }

    @Test
    fun buildRows_returnsZeroSpeedsWithoutElapsedTime() {
        val current = snapshot(raw(id = "a", upload = 2_000, download = 10_000))
        val rows = buildRows(current, mapOf("a" to (1_000L to 5_000L)), 0L)
        assertEquals(0L, rows.first().rxBytesPerSec)
        assertEquals(0L, rows.first().txBytesPerSec)
    }

    @Test
    fun buildRows_ordersByVolumeThenEndpointWhenSpeedsAreEqual() {
        val current = snapshot(
            raw(id = "z", host = "b.example", download = 10),
            raw(id = "y", host = "a.example", download = 10),
            raw(id = "x", host = "c.example", download = 50)
        )
        val rows = buildRows(current, emptyMap(), 0L)
        assertEquals(
            listOf("c.example:443", "a.example:443", "b.example:443"),
            rows.map { it.endpoint }
        )
    }

    @Test
    fun buildRows_derivesLabelsCategoryAndCountry() {
        val current = snapshot(
            raw(id = "a", host = "gemini.google.com", ip = "142.250.185.78", network = "tcp"),
            raw(id = "b", host = "", ip = "8.8.8.8", network = "", chains = listOf("direct"))
        )
        val rows = buildRows(current, emptyMap(), 0L)

        val proxy = rows.first { it.id == "a" }
        assertEquals("gemini.google.com:443", proxy.endpoint)
        assertEquals("TCP", proxy.networkLabel)
        assertEquals(Category.PROXY, proxy.category)
        assertEquals("DE", proxy.countryCode)

        val direct = rows.first { it.id == "b" }
        assertEquals("8.8.8.8:443", direct.endpoint)
        assertEquals("—", direct.networkLabel)
        assertEquals(Category.DIRECT, direct.category)
        assertNull(direct.countryCode)
    }

    @Test
    fun filterCountsAndRowsSplitByCategoryAndSearch() {
        val current = snapshot(
            raw(
                id = "1",
                host = "gemini.google.com",
                ip = "142.250.185.78",
                chains = listOf("DE-a1b2c3d4", "auto", "proxy")
            ),
            raw(
                id = "2",
                host = "direct.example",
                ip = "8.8.8.8",
                chains = listOf("direct"),
                rule = "geoip"
            ),
            raw(
                id = "3",
                host = "ads.example",
                ip = "1.1.1.1",
                chains = listOf("block"),
                rule = "reject"
            )
        )
        val rows = buildRows(current, emptyMap(), 0L)

        val counts = filterCounts(rows)
        assertEquals(3, counts.all)
        assertEquals(1, counts.proxy)
        assertEquals(1, counts.direct)
        assertEquals(1, counts.reject)

        assertEquals(
            listOf("gemini.google.com:443"),
            filterRows(rows, Filter.PROXY, "").map { it.endpoint }
        )
        assertEquals(
            listOf("direct.example:443"),
            filterRows(rows, Filter.DIRECT, "").map { it.endpoint }
        )
        assertEquals(
            listOf("ads.example:443"),
            filterRows(rows, Filter.REJECT, "").map { it.endpoint }
        )
        assertEquals(3, filterRows(rows, Filter.ALL, "").size)

        // Поиск без учёта регистра: домен, IP, правило и звено цепочки.
        assertEquals(
            listOf("gemini.google.com:443"),
            filterRows(rows, Filter.ALL, "GEMINI").map { it.endpoint }
        )
        assertEquals(
            listOf("direct.example:443"),
            filterRows(rows, Filter.ALL, "8.8.8.8").map { it.endpoint }
        )
        assertEquals(
            listOf("ads.example:443"),
            filterRows(rows, Filter.ALL, "reject").map { it.endpoint }
        )
        assertEquals(
            listOf("direct.example:443"),
            filterRows(rows, Filter.ALL, "geoip").map { it.endpoint }
        )
        assertTrue(
            "поиск по звену цепочки",
            filterRows(rows, Filter.ALL, "de-a1b2c3d4").any { it.id == "1" }
        )
        assertTrue(filterRows(rows, Filter.DIRECT, "gemini").isEmpty())
    }
}
