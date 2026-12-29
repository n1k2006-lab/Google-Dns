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

    /**
     * `gemini.google.com` в теле — ещё не успех: подстрока есть и в капче, и в заглушке
     * (canonical-ссылки, скрипты). Маркер из [GeminiProbe] убран, ответ уходит в UNKNOWN
     * и решает гео-IP.
     */
    @Test
    fun hostnameAloneDoesNotMeanOk() {
        val captcha = "<html><head><link rel=\"canonical\" href=\"https://gemini.google.com/\">" +
            "</head><body>Our systems have detected unusual traffic</body></html>"
        assertEquals(GeminiProbe.Verdict.UNKNOWN, GeminiProbe.verdict(200, null, captcha))
    }

    @Test
    fun regionStubTextMeansBlocked() {
        val stub =
            "<html><body>Gemini isn't currently supported in your country. Stay tuned!</body></html>"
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
        // Подстрока «gemini.google.com» в query чужого редиректа — ещё не успех:
        // проверяется именно хост, иначе любой трекер-редирект давал ложный OK.
        assertEquals(
            GeminiProbe.Verdict.UNKNOWN,
            GeminiProbe.verdict(302, "https://evil.com/?next=https://gemini.google.com", "")
        )
        // Похожий хост-обманка тоже не должен считаться безопасным редиректом.
        assertEquals(
            GeminiProbe.Verdict.UNKNOWN,
            GeminiProbe.verdict(302, "https://gemini.google.com.evil.com/app", "")
        )
    }

    /**
     * Галочек региона в интерфейсе больше нет, поэтому итоговый статус считает эта функция:
     * решает ответ страницы Gemini, гео-база только подстраховывает.
     */
    @Test
    fun pageVerdictWinsOverGeoDatabase() {
        // Гео-база сказала «регион закрыт» (частая ошибка), а страница открылась.
        assertEquals(
            GeminiRegions.Status.OK,
            GeminiProbe.decide(GeminiProbe.Verdict.OK, GeminiRegions.Status.UNSUPPORTED)
        )
        // Гео-база сказала «Германия», а Google показал заглушку — верим Google.
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            GeminiProbe.decide(GeminiProbe.Verdict.BLOCKED, GeminiRegions.Status.OK)
        )
        // Страница не дала ответа (403 / JS-челлендж) — решает гео-база.
        assertEquals(
            GeminiRegions.Status.OK,
            GeminiProbe.decide(GeminiProbe.Verdict.UNKNOWN, GeminiRegions.Status.OK)
        )
        assertEquals(
            GeminiRegions.Status.UNSUPPORTED,
            GeminiProbe.decide(GeminiProbe.Verdict.UNKNOWN, GeminiRegions.Status.UNSUPPORTED)
        )
        assertEquals(
            GeminiRegions.Status.UNKNOWN,
            GeminiProbe.decide(GeminiProbe.Verdict.UNKNOWN, GeminiRegions.Status.UNKNOWN)
        )
    }
}
