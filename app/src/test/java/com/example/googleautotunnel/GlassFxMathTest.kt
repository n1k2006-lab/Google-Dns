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

    @Test
    fun clampWallpaperFrost_limitsRangeAndKeepsDefault() {
        assertEquals(55, GlassFxMath.DEFAULT_WALLPAPER_FROST)
        assertEquals(0, GlassFxMath.clampWallpaperFrost(-40))
        assertEquals(0, GlassFxMath.clampWallpaperFrost(0))
        assertEquals(55, GlassFxMath.clampWallpaperFrost(55))
        assertEquals(100, GlassFxMath.clampWallpaperFrost(100))
        assertEquals(100, GlassFxMath.clampWallpaperFrost(1000))
    }

    @Test
    fun wallpaperBlurRadiusDp_isZeroUntilFiveAndGrowsTo38() {
        assertEquals(0f, GlassFxMath.wallpaperBlurRadiusDp(0), 0.001f)
        assertEquals(0f, GlassFxMath.wallpaperBlurRadiusDp(5), 0.001f)
        assertEquals(2f, GlassFxMath.wallpaperBlurRadiusDp(6), 0.001f)
        assertEquals(38f, GlassFxMath.wallpaperBlurRadiusDp(100), 0.001f)
        assertEquals(38f, GlassFxMath.wallpaperBlurRadiusDp(250), 0.001f)

        // Между границами радиус растёт монотонно.
        var previous = GlassFxMath.wallpaperBlurRadiusDp(6)
        for (frost in 7..100) {
            val radius = GlassFxMath.wallpaperBlurRadiusDp(frost)
            assertTrue("радиус должен расти: $frost %", radius > previous)
            previous = radius
        }
    }

    @Test
    fun wallpaperScrimAlpha_isMonotonicForBothBlurStates() {
        assertEquals(24, GlassFxMath.wallpaperScrimAlpha(0, blurActive = true))
        assertEquals(218, GlassFxMath.wallpaperScrimAlpha(100, blurActive = true))
        assertEquals(32, GlassFxMath.wallpaperScrimAlpha(0, blurActive = false))
        assertEquals(230, GlassFxMath.wallpaperScrimAlpha(100, blurActive = false))
        assertEquals(
            "вне диапазона — крайние значения",
            218,
            GlassFxMath.wallpaperScrimAlpha(500, blurActive = true)
        )

        var previousWithBlur = -1
        var previousNoBlur = -1
        for (frost in 0..100) {
            val withBlur = GlassFxMath.wallpaperScrimAlpha(frost, blurActive = true)
            val noBlur = GlassFxMath.wallpaperScrimAlpha(frost, blurActive = false)
            assertTrue("с блюром альфа не должна падать: $frost %", withBlur >= previousWithBlur)
            assertTrue("без блюра альфа не должна падать: $frost %", noBlur >= previousNoBlur)
            assertTrue("без блюра scrim плотнее", withBlur <= noBlur)
            previousWithBlur = withBlur
            previousNoBlur = noBlur
        }
    }

    @Test
    fun withAlpha_replacesOnlyAlphaChannel() {
        assertEquals(
            0x8010B981.toInt(),
            GlassFxMath.withAlpha(0xFF10B981.toInt(), 0x80)
        )
        assertEquals("отрицательная альфа обрезается до нуля", 0x0010B981, GlassFxMath.withAlpha(0xFF10B981.toInt(), -5))
        assertEquals("альфа больше 255 обрезается", 0xFF10B981.toInt(), GlassFxMath.withAlpha(0x0010B981, 999))
    }
}
