package com.example.googleautotunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassFxMathTest {

    @Test
    fun scaleAlpha_preservesRgbAndClampsAlpha() {
        val base = 0x8010B981.toInt()
        val half = GlassFxMath.scaleAlpha(base, 0.5f)
        assertEquals(0x4010B981, half)

        val zero = GlassFxMath.scaleAlpha(base, -2f)
        assertEquals(0x0010B981, zero)

        val bright = GlassFxMath.scaleAlpha(0xF010B981.toInt(), 1.5f)
        assertEquals(0xFF10B981.toInt(), bright)
    }

    @Test
    fun breathingScale_peaksAtHalfCycleAndReturnsToMin() {
        val atStart = GlassFxMath.breathingScale(0f, minScale = 0.7f, maxScale = 1.2f)
        val atPeak = GlassFxMath.breathingScale(0.5f, minScale = 0.7f, maxScale = 1.2f)
        val atEnd = GlassFxMath.breathingScale(1f, minScale = 0.7f, maxScale = 1.2f)

        assertEquals(0.7f, atStart, 0.001f)
        assertEquals(1.2f, atPeak, 0.001f)
        assertEquals(0.7f, atEnd, 0.001f)
    }

    @Test
    fun glintTranslateX_sweepsFromOffLeftToOffRight() {
        assertEquals(-100f, GlassFxMath.glintTranslateX(width = 400f, bandWidth = 100f, progress = 0f), 0.001f)
        assertEquals(200f, GlassFxMath.glintTranslateX(width = 400f, bandWidth = 100f, progress = 0.5f), 0.001f)
        assertEquals(500f, GlassFxMath.glintTranslateX(width = 400f, bandWidth = 100f, progress = 1f), 0.001f)
        assertEquals(0f, GlassFxMath.glintTranslateX(width = 0f, bandWidth = 100f, progress = 0.5f), 0.001f)
        assertTrue(GlassFxMath.glintTranslateX(width = 400f, bandWidth = 100f, progress = 1.5f) == 500f)
    }
}
