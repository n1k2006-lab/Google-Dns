package com.example.googleautotunnel

/**
 * Подготовка логов к отправке: большой файл нельзя целиком класть в Intent —
 * на части устройств это падает (TransactionTooLargeException).
 *
 * Оставляем шапку с версией/моделью и последние строки лога, добавляя пометку
 * об обрезке. Без Android API — покрыто JVM-тестами.
 */
object LogSharing {

    const val DEFAULT_LIMIT = 48_000

    data class Prepared(val text: String, val truncated: Boolean, val totalChars: Int)

    fun prepare(dump: String, header: String, limit: Int = DEFAULT_LIMIT): Prepared {
        val total = header.length + dump.length
        if (total <= limit) {
            return Prepared(header + dump, truncated = false, totalChars = dump.length)
        }
        val note = "\n…обрезано: показаны последние строки лога\n"
        val tailLength = (limit - header.length - note.length).coerceAtLeast(1_000)
        return Prepared(
            text = header + note + dump.takeLast(tailLength),
            truncated = true,
            totalChars = dump.length
        )
    }
}
