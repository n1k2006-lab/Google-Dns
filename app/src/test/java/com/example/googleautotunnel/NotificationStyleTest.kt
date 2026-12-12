package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты нормализации стиля уведомления.
 *
 * Значение приходит из prefs, старого бэкапа или ручного ввода — всё неизвестное
 * обязано свестись к «Минимализму»: он не шумит второй иконкой в статус-баре,
 * но оставляет кнопки «Сменить» / «Стоп».
 */
class NotificationStyleTest {

    @Test
    fun normalize_defaultsToCompactForNullBlankAndUnknown() {
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.DEFAULT)
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize(null))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize(""))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize("   "))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize("verbose"))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize("minimall"))
    }

    @Test
    fun normalize_recognizesAllThreeStylesCaseInsensitively() {
        assertEquals(NotificationStyle.MINIMAL, NotificationStyle.normalize("minimal"))
        assertEquals(NotificationStyle.MINIMAL, NotificationStyle.normalize("  MiNiMaL "))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize("compact"))
        assertEquals(NotificationStyle.COMPACT, NotificationStyle.normalize("COMPACT"))
        assertEquals(NotificationStyle.DETAILED, NotificationStyle.normalize("detailed"))
        assertEquals(NotificationStyle.DETAILED, NotificationStyle.normalize(" Detailed "))

        assertTrue(NotificationStyle.isMinimal("minimal"))
        assertFalse(NotificationStyle.isMinimal("compact"))
        assertTrue(NotificationStyle.isCompact(null))
        assertTrue(NotificationStyle.isDetailed("DETAILED"))
        assertFalse(NotificationStyle.isDetailed("minimal"))
    }
}
