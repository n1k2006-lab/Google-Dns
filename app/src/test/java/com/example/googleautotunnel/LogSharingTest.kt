package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Подготовка логов к отправке: большой лог режем, чтобы Intent не падал. */
class LogSharingTest {

    @Test
    fun shortLogIsNotTruncated() {
        val prepared = LogSharing.prepare(
            dump = "line1\nline2\n",
            header = "header\n"
        )

        assertFalse(prepared.truncated)
        assertEquals("header\nline1\nline2\n", prepared.text)
        assertEquals(12, prepared.totalChars)
    }

    @Test
    fun longLogKeepsHeaderAndTail() {
        val dump = (1..10_000).joinToString("\n") { "line $it" }
        val prepared = LogSharing.prepare(dump, header = "HEADER\n", limit = 2_000)

        assertTrue(prepared.truncated)
        assertTrue(prepared.text.startsWith("HEADER\n"))
        assertTrue(prepared.text.contains("обрезано"))
        // В хвосте — последние строки лога, а не начало.
        assertTrue(prepared.text.contains("line 10000"))
        assertFalse(prepared.text.contains("line 1\n"))
        assertTrue(prepared.text.length <= 2_200)
        assertEquals(dump.length, prepared.totalChars)
    }
}
