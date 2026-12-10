package com.example.googleautotunnel

/**
 * Порядок перебора узлов при поиске сервера, с которого Gemini работает.
 *
 * Правила:
 *  1. текущий узел — первым, чтобы не дёргать пользователя, если он уже хороший
 *     (но только если про него не известно, что регион закрыт);
 *  2. затем узлы с уже подтверждённой страной (кэш) — их не нужно перепроверять;
 *  3. затем непроверенные, от быстрых к медленным;
 *  4. узлы с закрытым регионом — последними, они нужны только как аварийный выход,
 *     когда больше ничего не отвечает.
 *
 * Класс без Android API: проверяется JVM-тестами.
 */
object GeminiRegionPicker {

    data class Candidate(
        val name: String,
        val delay: Int,
        val status: GeminiRegions.Status,
        val current: Boolean = false
    )

    fun order(candidates: List<Candidate>): List<Candidate> =
        candidates.sortedWith(
            compareBy<Candidate>(
                { rank(it) },
                { it.delay <= 0 },
                { it.delay.coerceAtLeast(0) },
                { it.name }
            )
        )

    /** Меньше — раньше: 0 — текущий, 1 — проверенный хороший, 2 — неизвестный, 3 — закрытый. */
    fun rank(candidate: Candidate): Int = when {
        candidate.current && candidate.status != GeminiRegions.Status.UNSUPPORTED -> 0
        candidate.status == GeminiRegions.Status.OK -> 1
        candidate.status == GeminiRegions.Status.UNKNOWN -> 2
        else -> 3
    }
}
