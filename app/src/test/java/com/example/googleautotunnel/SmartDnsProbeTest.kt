package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Проверка Smart DNS: разбор сырого HTTP-ответа (без сети) и оркестрация пробы
 * с подменёнными резолвером/HTTPS-пробой.
 */
class SmartDnsProbeTest {

    private val pageOk = "<html><head><title>Google Gemini</title></head><body>app</body></html>"

    private fun raw(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun parsesStatusCodeAndBody() {
        val response = SmartDnsProbe.parseHttpResponse(
            raw("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n$pageOk")
        )
        assertEquals(200, response?.statusCode)
        assertNull(response?.location)
        assertEquals(pageOk, response?.body)
    }

    @Test
    fun parsesRedirectLocation() {
        val response = SmartDnsProbe.parseHttpResponse(
            raw("HTTP/1.1 302 Found\r\nLocation: https://gemini.google.com/faq\r\n\r\n")
        )
        assertEquals(302, response?.statusCode)
        assertEquals("https://gemini.google.com/faq", response?.location)
        assertEquals("", response?.body)
    }

    @Test
    fun parsesChunkedBody() {
        val chunked = "HTTP/1.1 200 OK\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "\r\n" +
            "6\r\nGoogle\r\n" +
            "1\r\n \r\n" +
            "6\r\nGemini\r\n" +
            "0\r\n\r\n"
        val response = SmartDnsProbe.parseHttpResponse(raw(chunked))
        assertEquals(200, response?.statusCode)
        assertEquals("Google Gemini", response?.body)
    }

    @Test
    fun brokenResponseGivesNull() {
        assertNull(SmartDnsProbe.parseHttpResponse(ByteArray(0)))
        // Заголовки не завершены — ответ обрезан.
        assertNull(SmartDnsProbe.parseHttpResponse(raw("HTTP/1.1 200 OK\r\nContent-Length: 5")))
        // Мусор вместо статус-строки.
        assertNull(SmartDnsProbe.parseHttpResponse(raw("не http\r\n\r\nbody")))
        assertNull(SmartDnsProbe.parseHttpResponse(raw("\r\n\r\n")))
    }

    @Test
    fun probeReturnsOkForHealthyPage() {
        var parsedAddress = ""
        val result = SmartDnsProbe.probe(
            address = "https://xbox-dns.ru/dns-query",
            resolver = { parsed ->
                parsedAddress = parsed.singBoxAddress
                SmartDnsProbe.DnsResolveResult("142.250.1.1", 18, null)
            },
            httpsProbe = { ip ->
                assertEquals("142.250.1.1", ip)
                SmartDnsProbe.HttpProbeResponse(200, null, pageOk) to null
            }
        )

        assertEquals("https://xbox-dns.ru/dns-query", parsedAddress)
        assertEquals(GeminiProbe.Verdict.OK, result.verdict)
        assertEquals("142.250.1.1", result.resolvedIp)
        assertEquals(18, result.dnsLatencyMs)
        assertEquals(200, result.httpCode)
        assertNull(result.reason)
        assertTrue("время HTTPS-пробы должно измеряться", result.httpLatencyMs >= 0)
    }

    @Test
    fun probeReturnsBlockedForRegionStub() {
        val stub = "<html><body>Gemini isn't currently supported in your country</body></html>"
        val byText = SmartDnsProbe.probe(
            address = "111.88.96.54",
            resolver = { SmartDnsProbe.DnsResolveResult("10.0.0.1", 12, null) },
            httpsProbe = { SmartDnsProbe.HttpProbeResponse(200, null, stub) to null }
        )
        assertEquals(GeminiProbe.Verdict.BLOCKED, byText.verdict)
        assertEquals("регион заблокирован Google", byText.reason)

        // 451 Unavailable For Legal Reasons.
        val byCode = SmartDnsProbe.probe(
            address = "tls://xbox-dns.ru",
            resolver = { SmartDnsProbe.DnsResolveResult("10.0.0.2", 15, null) },
            httpsProbe = { SmartDnsProbe.HttpProbeResponse(451, null, "blocked") to null }
        )
        assertEquals(GeminiProbe.Verdict.BLOCKED, byCode.verdict)

        // Редирект в заглушку региона (/faq).
        val byRedirect = SmartDnsProbe.probe(
            address = "dns.malw.link",
            resolver = { SmartDnsProbe.DnsResolveResult("10.0.0.3", 20, null) },
            httpsProbe = {
                SmartDnsProbe.HttpProbeResponse(
                    302,
                    "https://gemini.google.com/faq",
                    ""
                ) to null
            }
        )
        assertEquals(GeminiProbe.Verdict.BLOCKED, byRedirect.verdict)
    }

    @Test
    fun probeReturnsUnknownForFailures() {
        // DNS не ответил: HTTPS-проба без IP невозможна.
        val dnsFailed = SmartDnsProbe.probe(
            address = "111.88.96.54",
            resolver = { SmartDnsProbe.DnsResolveResult(null, -1, "таймаут DNS-запроса") },
            httpsProbe = { error("HTTPS-проба не должна вызываться без IP") }
        )
        assertEquals(GeminiProbe.Verdict.UNKNOWN, dnsFailed.verdict)
        assertNull(dnsFailed.resolvedIp)
        assertEquals("таймаут DNS-запроса", dnsFailed.reason)

        // TLS-сертификат не совпал с именем: провайдер подменил адрес.
        val badTls = SmartDnsProbe.probe(
            address = "111.88.96.54",
            resolver = { SmartDnsProbe.DnsResolveResult("10.0.0.4", 30, null) },
            httpsProbe = { null to "невалидный TLS-сертификат" }
        )
        assertEquals(GeminiProbe.Verdict.UNKNOWN, badTls.verdict)
        assertEquals("10.0.0.4", badTls.resolvedIp)
        assertEquals("невалидный TLS-сертификат", badTls.reason)

        // 429 — Google ограничил частоту: вердикт неизвестен, код сохраняется.
        val tooMany = SmartDnsProbe.probe(
            address = "https://1.1.1.1/dns-query",
            resolver = { SmartDnsProbe.DnsResolveResult("10.0.0.5", 25, null) },
            httpsProbe = { SmartDnsProbe.HttpProbeResponse(429, null, "") to null }
        )
        assertEquals(GeminiProbe.Verdict.UNKNOWN, tooMany.verdict)
        assertEquals(429, tooMany.httpCode)
        assertEquals("HTTP 429", tooMany.reason)

        // Некорректный адрес вообще не доходит до сети.
        val invalid = SmartDnsProbe.probe(
            address = "http://example.com",
            resolver = { error("резолвер не должен вызываться") },
            httpsProbe = { error("HTTPS-проба не должна вызываться") }
        )
        assertEquals(GeminiProbe.Verdict.UNKNOWN, invalid.verdict)
        assertEquals("некорректный адрес", invalid.reason)
    }

    @Test
    fun probeAllReportsProgressAndCollectsResults() {
        val addresses = listOf(
            "111.88.96.54",
            "https://xbox-dns.ru/dns-query",
            "tls://dns.malw.link"
        )
        val completed = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val totals = java.util.Collections.synchronizedList(mutableListOf<Int>())

        val results = SmartDnsProbe.probeAll(
            addresses = addresses,
            parallelism = 3,
            onProgress = { _, done, total ->
                completed.add(done)
                totals.add(total)
            },
            singleProbe = { address ->
                SmartDnsProbe.ProbeResult(
                    address = address,
                    verdict = GeminiProbe.Verdict.OK,
                    resolvedIp = "1.1.1.1",
                    dnsLatencyMs = 5,
                    httpLatencyMs = 6,
                    httpCode = 200,
                    reason = null
                )
            }
        )

        assertEquals(addresses.toSet(), results.keys)
        assertEquals("каждый сервер даёт один прогресс", 3, completed.size)
        assertEquals(setOf(3), totals.toSet())
        assertEquals(listOf(1, 2, 3), completed.sorted())
    }

    @Test
    fun probeAllStopsOnCancel() {
        val cancelled = AtomicBoolean(false)
        val calls = AtomicInteger(0)

        val results = SmartDnsProbe.probeAll(
            addresses = (1..20).map { "111.88.96.$it" },
            parallelism = 1,
            isCancelled = { cancelled.get() },
            onProgress = { _, done, _ -> if (done == 1) cancelled.set(true) },
            singleProbe = { address ->
                calls.incrementAndGet()
                Thread.sleep(10)
                SmartDnsProbe.ProbeResult(
                    address = address,
                    verdict = GeminiProbe.Verdict.OK,
                    resolvedIp = "1.1.1.1",
                    dnsLatencyMs = 5,
                    httpLatencyMs = 6,
                    httpCode = 200,
                    reason = null
                )
            }
        )

        assertEquals("после отмены проверки не продолжаются", 1, calls.get())
        assertEquals(1, results.size)
    }

    @Test
    fun probeAllReturnsEmptyWhenCancelledUpfront() {
        val calls = AtomicInteger(0)
        val results = SmartDnsProbe.probeAll(
            addresses = listOf("111.88.96.54"),
            isCancelled = { true },
            singleProbe = { address ->
                calls.incrementAndGet()
                SmartDnsProbe.ProbeResult(address, GeminiProbe.Verdict.OK, null, -1, -1, 0, null)
            }
        )
        assertTrue(results.isEmpty())
        assertEquals(0, calls.get())
        assertTrue(SmartDnsProbe.probeAll(emptyList()).isEmpty())
    }
}
