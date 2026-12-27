package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты нормализации темы оформления.
 *
 * Значение приходит из prefs, старого бэкапа или ручного ввода — всё неизвестное
 * обязано сводиться к системной теме: приложение не должно внезапно «переодеваться»
 * из-за битого импорта.
 */
class AppThemeModeTest {

    @Test
    fun defaultIsSystem() {
        assertEquals("system", AppThemeMode.DEFAULT)
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize(null))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize(""))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("   "))
    }

    @Test
    fun recognizesAllThreeModesCaseInsensitively() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("system"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize(" SYSTEM "))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.normalize("light"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.normalize("  LiGhT  "))
        assertEquals(AppThemeMode.DARK, AppThemeMode.normalize("dark"))
        assertEquals(AppThemeMode.DARK, AppThemeMode.normalize("DARK"))
    }

    @Test
    fun unknownValuesFallBackToSystem() {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("night"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("auto"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("true"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.normalize("darkness"))
    }

    @Test
    fun predicatesMatchNormalizedValue() {
        assertTrue(AppThemeMode.isSystem(null))
        assertTrue(AppThemeMode.isSystem("system"))
        assertFalse(AppThemeMode.isSystem("dark"))

        assertTrue(AppThemeMode.isLight(" light "))
        assertFalse(AppThemeMode.isLight("dark"))

        assertTrue(AppThemeMode.isDark("DARK"))
        assertFalse(AppThemeMode.isDark("system"))
    }
}
