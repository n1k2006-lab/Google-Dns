package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты нормализации стиля прозрачности «Стекло».
 *
 * Значение приходит из prefs, старого бэкапа или ручного ввода: всё неизвестное
 * обязано сводиться к «Выкл», иначе битый импорт внезапно «размыл» бы интерфейс.
 */
class GlassModeTest {

    @Test
    fun defaultIsOff() {
        assertEquals("off", GlassMode.DEFAULT)
        assertEquals(GlassMode.OFF, GlassMode.normalize(null))
        assertEquals(GlassMode.OFF, GlassMode.normalize(""))
        assertEquals(GlassMode.OFF, GlassMode.normalize("   "))
    }

    @Test
    fun recognizesAllThreeModesCaseInsensitively() {
        assertEquals(GlassMode.OFF, GlassMode.normalize("off"))
        assertEquals(GlassMode.OFF, GlassMode.normalize("  OFF "))
        assertEquals(GlassMode.GRADIENT, GlassMode.normalize("gradient"))
        assertEquals(GlassMode.GRADIENT, GlassMode.normalize("  GrAdIeNt  "))
        assertEquals(GlassMode.WALLPAPER, GlassMode.normalize("wallpaper"))
        assertEquals(GlassMode.WALLPAPER, GlassMode.normalize("WALLPAPER"))
    }

    @Test
    fun unknownValuesFallBackToOff() {
        assertEquals(GlassMode.OFF, GlassMode.normalize("glass"))
        assertEquals(GlassMode.OFF, GlassMode.normalize("blur"))
        assertEquals(GlassMode.OFF, GlassMode.normalize("transparent"))
        assertEquals(GlassMode.OFF, GlassMode.normalize("1"))
        assertEquals(GlassMode.OFF, GlassMode.normalize("gradientt"))
    }

    @Test
    fun predicatesMatchNormalizedValue() {
        assertFalse(GlassMode.isEnabled(null))
        assertFalse(GlassMode.isEnabled("off"))
        assertTrue(GlassMode.isEnabled("gradient"))
        assertTrue(GlassMode.isEnabled(" WALLPAPER "))

        assertTrue(GlassMode.isGradient(" gradient "))
        assertFalse(GlassMode.isGradient("wallpaper"))
        assertFalse(GlassMode.isGradient("off"))

        assertTrue(GlassMode.isWallpaper("WALLPAPER"))
        assertFalse(GlassMode.isWallpaper("gradient"))
        assertFalse(GlassMode.isWallpaper(null))
    }
}
