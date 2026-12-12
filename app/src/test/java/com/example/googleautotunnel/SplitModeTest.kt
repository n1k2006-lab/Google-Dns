package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты нормализации режима Split Tunneling.
 *
 * Значение приходит из prefs, старого бэкапа или ручного ввода — всё неизвестное
 * обязано свестись к безопасному include, иначе VPN неожиданно завернул бы
 * весь телефон (exclude) после битого импорта.
 */
class SplitModeTest {

    @Test
    fun defaultIsInclude() {
        assertEquals("include", SplitMode.DEFAULT)
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize(null))
    }

    @Test
    fun acceptsExcludeRegardlessOfCaseAndSpaces() {
        assertEquals(SplitMode.EXCLUDE, SplitMode.normalize("exclude"))
        assertEquals(SplitMode.EXCLUDE, SplitMode.normalize("EXCLUDE"))
        assertEquals(SplitMode.EXCLUDE, SplitMode.normalize("  ExClUdE  "))
    }

    @Test
    fun acceptsIncludeExplicitly() {
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize("include"))
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize(" INCLUDE "))
    }

    @Test
    fun unknownValuesFallBackToInclude() {
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize(""))
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize("   "))
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize("deny"))
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize("all-except"))
        assertEquals(SplitMode.INCLUDE, SplitMode.normalize("excludee"))
    }

    @Test
    fun predicatesMatchNormalizedValue() {
        assertTrue(SplitMode.isInclude(null))
        assertTrue(SplitMode.isInclude("include"))
        assertFalse(SplitMode.isInclude("exclude"))

        assertTrue(SplitMode.isExclude("exclude"))
        assertTrue(SplitMode.isExclude(" Exclude "))
        assertFalse(SplitMode.isExclude(null))
        assertFalse(SplitMode.isExclude("include"))
    }
}
