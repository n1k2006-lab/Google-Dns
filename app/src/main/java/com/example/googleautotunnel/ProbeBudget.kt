package com.example.googleautotunnel

/**
 * Общий бюджет времени на сетевые пробы (гео-IP + страница Gemini).
 *
 * Раньше лимит проверялся только между узлами: один узел мог «съесть» минуту
 * (6 сервисов × 2 попытки × (4 с таймаут + 0.8 с пауза)), и скан вместо обещанных
 * 10–30 секунд шёл несколько минут. Теперь дедлайн протаскивается внутрь проб:
 * чем меньше времени осталось, тем меньше резервных сервисов и попыток.
 *
 * `deadlineMs <= 0` означает «без дедлайна» (используется в тестах и как значение
 * по умолчанию). Класс не зависит от Android API — покрыт JVM-тестами.
 */
object ProbeBudget {

    /** Меньше этого остатка запускать новый запрос бессмысленно: он всё равно оборвётся. */
    const val MIN_REQUEST_MS = 4_000L

    /** При остатке от этого значения можно перебрать все сервисы и сделать две попытки. */
    const val COMFORTABLE_MS = 20_000L

    /** Сколько резервных сервисов оставляем, когда времени уже мало. */
    const val LOW_TIME_MAX_URLS = 2

    /** Остаток времени; без дедлайна — «бесконечность». */
    fun remaining(deadlineMs: Long, now: Long): Long =
        if (deadlineMs <= 0L) Long.MAX_VALUE else deadlineMs - now

    /** Можно ли начинать ещё один запрос. */
    fun canProbe(deadlineMs: Long, now: Long): Boolean =
        remaining(deadlineMs, now) > MIN_REQUEST_MS

    /** Сколько сервисов из списка имеет смысл опросить при текущем остатке. */
    fun maxUrls(deadlineMs: Long, now: Long, total: Int): Int {
        if (total <= 0) return 0
        return if (remaining(deadlineMs, now) >= COMFORTABLE_MS) total
        else minOf(total, LOW_TIME_MAX_URLS)
    }

    /** Две попытки — только когда есть запас: первая часто обрывается на TLS-хендшейке. */
    fun attempts(deadlineMs: Long, now: Long): Int =
        if (remaining(deadlineMs, now) >= COMFORTABLE_MS) 2 else 1
}
