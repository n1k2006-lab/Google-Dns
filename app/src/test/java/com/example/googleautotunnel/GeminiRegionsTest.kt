package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Проверки списка регионов Gemini и разбора ответов probe-сервисов.
 * Класс GeminiRegions не зависит от Android API, поэтому тест обычный JVM.
 */
class GeminiRegionsTest {

    @Test
    fun marksRegionsWhereGeminiIsUnavailable() {
        for (code in listOf("RU", "BY", "CN", "IR", "KP", "SY", "CU", "AF", "ru")) {
            assertEquals(
                "Регион $code должен считаться закрытым",
                GeminiRegions.Status.UNSUPPORTED,
                GeminiRegions.status(code)
            )
        }
    }

    @Test
    fun marksHongKongAndMacauAsSupported() {
        // Google добавил Гонконг и Макао в список Gemini (март 2026).
        assertEquals(GeminiRegions.Status.OK, GeminiRegions.status("HK"))
        assertEquals(GeminiRegions.Status.OK, GeminiRegions.status("MO"))
    }

    @Test
    fun marksWorkingRegionsAsSupported() {
        for (code in listOf("DE", "PL", "NL", "US", "JP", "GB", "FI", "TR", "ch")) {
            assertEquals(GeminiRegions.Status.OK, GeminiRegions.status(code))
        }
    }

    @Test
    fun returnsUnknownWhenCountryIsNotDetected() {
        assertEquals(GeminiRegions.Status.UNKNOWN, GeminiRegions.status(null))
        assertEquals(GeminiRegions.Status.UNKNOWN, GeminiRegions.status(""))
        assertEquals(GeminiRegions.Status.UNKNOWN, GeminiRegions.status("Европа"))
    }

    @Test
    fun detectsCountryFromSubscriptionRemark() {
        assertEquals("DE", GeminiRegions.detect("🇩🇪 Frankfurt #1"))
        assertEquals("PL", GeminiRegions.detect("PL-3 Warsaw"))
        assertEquals("US", GeminiRegions.detect("New York premium"))
        assertEquals("RU", GeminiRegions.detect("🇷🇺 Moscow"))
        assertEquals("HK", GeminiRegions.detect("Hong Kong 01"))
        assertEquals("JP", GeminiRegions.detect("Tokyo node"))
        assertEquals(null, GeminiRegions.detect("Fast node 1"))
    }

    @Test
    fun buildsHumanReadableLabels() {
        assertEquals("🇩🇪 Германия", GeminiRegions.label("DE"))
        assertEquals("🇩🇪 Германия", GeminiRegions.label("de"))
        assertEquals("🇭🇰 Гонконг", GeminiRegions.label("HK"))
        assertEquals("🌍", GeminiRegions.label(null))
        assertTrue(GeminiRegions.badge(GeminiRegions.Status.OK).contains("Gemini"))
        assertTrue(GeminiRegions.badge(GeminiRegions.Status.UNSUPPORTED, "HK").contains("HK"))
    }

    @Test
    fun parsesCountryFromNodeTag() {
        // Старые позиционные теги (для совместимости с сохранёнными данными).
        assertEquals("DE", GeminiRegions.codeOfTag("DE-3"))
        assertEquals("US", GeminiRegions.codeOfTag("US-11"))
        assertEquals("EU", GeminiRegions.codeOfTag("EU-0"))
        // Новые стабильные теги: <CODE>-<hash8> из NodeId.
        assertEquals("DE", GeminiRegions.codeOfTag("DE-a1b2c3d4"))
        assertEquals("NL", GeminiRegions.codeOfTag("NL-0f3c9d21"))
        assertEquals("EU", GeminiRegions.codeOfTag("EU-5b8c11aa"))
        assertEquals("", GeminiRegions.codeOfTag("node"))
        assertEquals("", GeminiRegions.codeOfTag("a1b2c3d4"))
    }

    @Test
    fun parsesProbeServiceResponses() {
        assertEquals(
            "NL",
            GeminiRegions.parseProbeResponse(
                GeminiRegions.COUNTRY_API_URL,
                """{"ip":"1.2.3.4","country":"NL"}"""
            )
        )
        assertEquals(
            "SG",
            GeminiRegions.parseProbeResponse(
                "https://www.cloudflare.com/cdn-cgi/trace",
                "fl=abc\nh=www.google.com\nloc=SG\nts=1700000000"
            )
        )
        assertEquals(
            "CH",
            GeminiRegions.parseProbeResponse("https://ipinfo.io/country", "CH\n")
        )
        assertEquals(
            "FI",
            GeminiRegions.parseProbeResponse("https://ifconfig.co/country-iso", "FI\n")
        )
        assertEquals(
            null,
            GeminiRegions.parseProbeResponse(GeminiRegions.COUNTRY_API_URL, "not json")
        )
    }

    @Test
    fun rejectsHostsOnBlockedDomains() {
        assertTrue(GeminiRegions.isUnsupportedHost("node.example.ru"))
        // Гонконг разблокирован для Gemini: .hk больше не закрытый TLD.
        assertFalse(GeminiRegions.isUnsupportedHost("gateway.hk"))
        assertFalse(GeminiRegions.isUnsupportedHost("de1.example.com"))
    }

    @Test
    fun treatsClosedRegionRemarkAsHint() {
        assertTrue(GeminiRegions.isUnsupportedHint("🇷🇺 Moscow"))
        assertTrue(GeminiRegions.isUnsupportedHint("Kabul node"))
        assertFalse(GeminiRegions.isUnsupportedHint("🇩🇪 Frankfurt"))
        assertFalse(GeminiRegions.isUnsupportedHint("Fast node"))
    }
}
