package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Правило разбора ответа gemini.google.com: что считать «открылось», что — заглушкой,
 * а что — непонятным ответом (тогда решает гео-IP).
 */
class GeminiProbeTest {

    private val pageOk = "<html><head><title>Google Gemini</title></head><body>app</body></html>"

    @Test
    fun cleanPageMeansOk() {
        assertEquals(
            GeminiProbe.Verdict.OK,
            GeminiProbe.verdict(200, null, pageOk)
        )
        assertEquals(
            GeminiProbe.Verdict.OK,
            GeminiProbe.verdict(200, null, "<script>BardChatUi</script>")
        )
    }

    @Test
    fun regionStubTextMeansBlocked() {
        val stub = "<html><body>Gemini isn't currently supported in your country. Stay tuned!</body></html>"
        assertEquals(GeminiProbe.Verdict.BLOCKED, GeminiProbe.verdict(200, null, stub))

        assertEquals(
            GeminiProbe.Verdict.BLOCKED,
            GeminiProbe.verdict(200, null, "Sorry, Gemini is not available in your country")
        )
        assertEquals(
            GeminiProbe.Verdict.BLOCKED,
            GeminiProbe.verdict(200, null, "Gemini недоступен в вашей стране")
        )
    }

    @Test
    fun legalRestrictionMeansBlocked() {
        assertEquals(GeminiProbe.Verdict.BLOCKED, GeminiProbe.verdict(451, null, ""))
    }

    @Test
    fun redirectToStubMeansBlocked() {
        assertEquals(
            GeminiProbe.Verdict.BLOCKED,
            GeminiProbe.verdict(302, "https://gemini.google.com/faq?hl=en", "")
        )
        assertEquals(
            GeminiProbe.Verdict.BLOCKED,
            GeminiProbe.verdict(302, "https://support.google.com/gemini/answer/14255020", "")
        )
        assertEquals(
            GeminiProbe.Verdict.BLOCKED,
            GeminiProbe.verdict(302, "https://ai.google.dev/gemini-api/docs/available-regions", "")
        )
    }

    @Test
    fun safeRedirectsMeanOk() {
        assertEquals(
            GeminiProbe.Verdict.OK,
            GeminiProbe.verdict(302, "https://gemini.google.com/app", "")
        )
        assertEquals(
            GeminiProbe.Verdict.OK,
            GeminiProbe.verdict(302, "https://consent.google.com/m?continue=1", "")
        )
        assertEquals(
            GeminiProbe.Verdict.OK,
            GeminiProbe.verdict(302, "https://accounts.google.com/ServiceLogin", "")
        )
    }

    @Test
    fun unclearAnswersAreUnknown() {
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(302, null, ""))
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(302, "", ""))
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(403, null, ""))
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(429, null, ""))
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(500, null, ""))
        // JS-челлендж: страница есть, но это не Gemini.
        assertEquals(
            GeminiProbe.Verdict.UNKNOWN,
            GeminiProbe.verdict(200, null, "<html>Our systems have detected unusual traffic</html>")
        )
        assertEquals(
            GeminiProbe.Verdict.UNKNOWN,
            GeminiProbe.verdict(302, "https://example.com/", "")
        )
    }
}
