package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GlassLensMathTest {

    @Test
    fun normalizeTiltToLight_returnsUnitVectorAndRespondsToTilt() {
        val (lx1, ly1) = GlassLensMath.normalizeTiltToLight(gx = -4.5f, gy = 6.0f)
        val (lx2, ly2) = GlassLensMath.normalizeTiltToLight(gx = 4.5f, gy = 6.0f)

        assertEquals(1f, hypot(lx1.toDouble(), ly1.toDouble()).toFloat(), 0.01f)
        assertEquals(1f, hypot(lx2.toDouble(), ly2.toDouble()).toFloat(), 0.01f)
        assertTrue(lx1 > lx2)
    }

    @Test
    fun smoothAxis_interpolatesWithoutOvershoot() {
        val next = GlassLensMath.smoothAxis(current = 0f, target = 1f, alpha = 0.2f)
        assertEquals(0.2f, next, 0.001f)
    }

    @Test
    fun shouldPublishLightUpdate_filtersTinySensorNoise() {
        assertFalse(GlassLensMath.shouldPublishLightUpdate(0f, 0f, 0.003f, 0.002f))
        assertTrue(GlassLensMath.shouldPublishLightUpdate(0f, 0f, 0.05f, 0f))
    }

    @Test
    fun scrollShiftFactor_staysWithinSmoothBounds() {
        for (scrollY in listOf(0, 120, 400, 1200, 5000)) {
            val shift = GlassLensMath.scrollShiftFactor(scrollY)
            assertTrue(shift in -0.35f..0.35f)
        }
        assertEquals(0f, GlassLensMath.scrollShiftFactor(0), 0.001f)
    }

    @Test
    fun refractionStrength_zeroWhenOffAndPositiveForGlassModes() {
        assertEquals(0f, GlassLensMath.refractionStrength(GlassMode.OFF, 55), 0.001f)
        assertTrue(GlassLensMath.refractionStrength(GlassMode.GRADIENT, 55) > 0.5f)
        val atClear = GlassLensMath.refractionStrength(GlassMode.WALLPAPER, 0)
        val atFrosted = GlassLensMath.refractionStrength(GlassMode.WALLPAPER, 100)
        assertTrue(atClear in 0.35f..1f)
        assertTrue(atFrosted in 0.35f..1f)
        assertTrue(atClear > atFrosted)
    }

    @Test
    fun supportsAgsl_requiresApi33() {
        assertFalse(GlassLensMath.supportsAgsl(31))
        assertFalse(GlassLensMath.supportsAgsl(32))
        assertTrue(GlassLensMath.supportsAgsl(33))
        assertTrue(GlassLensMath.supportsAgsl(35))
    }
}
