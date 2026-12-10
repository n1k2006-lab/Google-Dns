package com.example.googleautotunnel

/**
 * Как показать состояние узла в списках: проверено / по тегу / закрыт / не проверен.
 *
 * Проверка стоит времени, поэтому непроверенные узлы всё равно помечаем по тегу
 * подписки («✅ по тегу» / «🚫 по тегу») — так в списке видно, где обещан рабочий
 * регион, а после скана метка становится «✅ Gemini».
 *
 * Без Android API — покрыто JVM-тестами.
 */
object NodeStatusView {

    data class State(
        val status: GeminiRegions.Status,
        val verified: Boolean,
        val country: String?,
        /** Вердикт получен от самой страницы Gemini или от кнопки «доверять», а не от гео-IP. */
        val byPage: Boolean = false
    )

    fun of(tag: String, entry: NodeCountryCache.Entry?, now: Long): State {
        val cached = NodeCountryCache.status(entry, now)
        if (cached != GeminiRegions.Status.UNKNOWN) {
            val byPage = entry?.pageOk == true || entry?.pageBlocked == true ||
                NodeCountryCache.isTrusted(entry, now)
            return State(cached, verified = true, country = entry?.country, byPage = byPage)
        }
        val code = GeminiRegions.codeOfTag(tag)
        // "EU-0" — узел без распознанной страны, тег ничего не обещает.
        if (code.isEmpty() || code == "EU") {
            return State(GeminiRegions.Status.UNKNOWN, verified = false, country = null)
        }
        return State(GeminiRegions.status(code), verified = false, country = code)
    }

    fun badge(state: State): String = when {
        state.status == GeminiRegions.Status.OK && state.byPage -> "✅ Gemini"
        state.status == GeminiRegions.Status.OK && state.verified -> "✅ по гео-IP"
        state.status == GeminiRegions.Status.OK -> "✅ по тегу"
        state.status == GeminiRegions.Status.UNSUPPORTED && state.byPage -> "🚫 Gemini нет"
        state.status == GeminiRegions.Status.UNSUPPORTED && state.verified -> "🚫 по гео-IP"
        state.status == GeminiRegions.Status.UNSUPPORTED -> "🚫 по тегу"
        else -> "❔ не проверен"
    }

    /** Меньше — выше в списке: проверенные хорошие, затем обещанные тегом, затем неизвестные. */
    fun rank(state: State): Int = when {
        state.verified && state.status == GeminiRegions.Status.OK -> 0
        !state.verified && state.status == GeminiRegions.Status.OK -> 1
        state.status == GeminiRegions.Status.UNKNOWN -> 2
        else -> 3
    }
}
