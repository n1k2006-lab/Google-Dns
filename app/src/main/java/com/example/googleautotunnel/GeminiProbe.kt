package com.example.googleautotunnel

/**
 * Прямая проверка доступности Gemini по ответу `gemini.google.com`.
 *
 * Зачем: гео-базы (`api.country.is` и т.п.) иногда врут или отстают, а Google смотрит
 * на IP по-своему. Ответ самой страницы — сигнал прямо от Google.
 *
 * Правило (по итогам реальных ответов):
 *  - тело содержит «isn't currently supported in your country» и подобное → BLOCKED;
 *  - код 451 (Unavailable For Legal Reasons) → BLOCKED;
 *  - редирект (3xx) в заглушку (`/faq`, `support.google.com`, `available-regions`, …) → BLOCKED;
 *  - 2xx с нормальной страницей (`Google Gemini`, `BardChatUi`) → OK;
 *  - 3xx на `gemini.google.com`/`accounts.google.com`/`consent.google.com` → OK
 *    (это переключение локали или согласие, а не блокировка);
 *  - всё остальное (403/429/5xx, JS-челлендж, пустой Location) → UNKNOWN, решает гео-IP.
 *
 * Осторожно: по сообщениям сообщества Google, в закрытой стране страница без входа
 * может открыться с кодом 200, а ограничение всплывает после входа. Поэтому вердикт OK
 * не абсолютен — в приложении он мягкий (не ломает соединение), а «доверенный узел»
 * всегда имеет приоритет.
 *
 * Класс не зависит от Android API — покрыт JVM-тестами.
 */
object GeminiProbe {

    enum class Verdict { OK, BLOCKED, UNKNOWN }

    const val PAGE_URL = "https://gemini.google.com/app"
    val SECONDARY_URLS = listOf("https://aistudio.google.com/")

    /** Тексты, которыми Google сообщает о недоступности в стране. */
    private val blockedMarkers = listOf(
        "isn't currently supported in your country",
        "is not currently supported in your country",
        "not currently supported in your country",
        "isn't currently available in your country",
        "is not currently available in your country",
        "not currently available in your country",
        "isn't available in your country",
        "is not available in your country",
        "not available in your country",
        "location is not supported",
        "unsupported country",
        "недоступен в вашей стране",
        "не поддерживается в вашей стране"
    )

    /** Куда Google редиректит, если регион закрыт. */
    private val stubLocationMarkers = listOf(
        "/faq",
        "support.google.com",
        "available-regions",
        "not-supported",
        "unsupported",
        "sorry",
        "policies.google.com/terms/region"
    )

    /** Безопасные редиректы: локаль, согласие, вход — сервис при этом доступен. */
    private val okLocationHosts = listOf(
        "gemini.google.com",
        "accounts.google.com",
        "consent.google.com",
        "www.google.com"
    )

    /**
     * Признаки нормальной страницы Gemini.
     *
     * Подстроки `gemini.google.com` здесь нет намеренно: она есть и в заглушках, и в
     * капче (canonical-ссылки, скрипты), из-за чего любой ответ Google давал ложный OK.
     * Оставляем только то, что встречается именно в интерфейсе Gemini.
     */
    private val okBodyMarkers = listOf(
        "google gemini",
        "bardchatui"
    )

    fun verdict(statusCode: Int, location: String?, body: String): Verdict {
        val bodyLower = body.lowercase()
        if (statusCode == 451) return Verdict.BLOCKED
        if (blockedMarkers.any { bodyLower.contains(it) }) return Verdict.BLOCKED

        if (statusCode in 300..399) {
            val redirect = location?.trim().orEmpty()
            if (redirect.isEmpty()) return Verdict.UNKNOWN
            val redirectLower = redirect.lowercase()
            if (stubLocationMarkers.any { redirectLower.contains(it) }) return Verdict.BLOCKED
            // Сравниваем именно хост: `https://example.com/?next=https://gemini.google.com`
            // раньше давал ложный OK, хотя редирект ведёт совсем не в Google.
            val host = extractHost(redirect)
            if (host != null && okLocationHosts.any { host == it || host.endsWith(".$it") }) {
                return Verdict.OK
            }
            return Verdict.UNKNOWN
        }

        if (statusCode in 200..299) {
            return if (okBodyMarkers.any { bodyLower.contains(it) }) Verdict.OK else Verdict.UNKNOWN
        }

        return Verdict.UNKNOWN
    }

    /** Хост из Location-заголовка; null — битый или относительный адрес. */
    private fun extractHost(url: String): String? = try {
        java.net.URI(url).host?.lowercase()?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /**
     * Итоговый вердикт узла: решает ответ самой страницы Gemini, гео-база — только резерв.
     *
     * Гео-IP ошибается в обе стороны (пишет «RU» у рабочего узла и «DE» у заблокированного),
     * поэтому статус из справочника стран берём лишь когда страница не дала внятного ответа
     * (403/429/5xx, JS-челлендж, пустой Location).
     *
     * Класс не зависит от Android API — покрыт JVM-тестами.
     */
    fun decide(page: Verdict, geo: GeminiRegions.Status): GeminiRegions.Status = when (page) {
        Verdict.OK -> GeminiRegions.Status.OK
        Verdict.BLOCKED -> GeminiRegions.Status.UNSUPPORTED
        Verdict.UNKNOWN -> geo
    }
}
