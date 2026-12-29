package com.example.googleautotunnel

import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure JVM-testable math for in-app optical glass refraction (Android 13+ AGSL shaders
 * and pre-13 Canvas fallback): tilt normalization, low-pass smoothing, scroll light shift,
 * and meniscus refraction band sizing.
 */
object GlassLensMath {

    const val DEFAULT_LIGHT_X = -0.58f
    const val DEFAULT_LIGHT_Y = -0.81f
    const val MIN_TILT_DELTA = 0.012f
    const val TILT_SMOOTHING = 0.14f
    const val MENISCUS_BAND_DP = 20f
    const val MENISCUS_MAX_DISPLACEMENT_DP = 4.5f

    /**
     * Converts raw gravity/accelerometer axes (`gx`, `gy` in m/s^2) into a normalized
     * 2D light-direction vector in `[-1, 1]` with gentle bias toward top-left illumination.
     */
    fun normalizeTiltToLight(gx: Float, gy: Float): Pair<Float, Float> {
        val rawX = (-gx / 7.5f).coerceIn(-1f, 1f) * 0.72f + DEFAULT_LIGHT_X * 0.28f
        val rawY = ((gy - 5.2f) / 7.5f).coerceIn(-1f, 1f) * 0.72f + DEFAULT_LIGHT_Y * 0.28f
        val len = hypot(rawX.toDouble(), rawY.toDouble()).toFloat()
        if (len < 0.001f) return DEFAULT_LIGHT_X to DEFAULT_LIGHT_Y
        return (rawX / len) to (rawY / len)
    }

    /** Exponential low-pass filter to eliminate sensor jitter. */
    fun smoothAxis(current: Float, target: Float, alpha: Float = TILT_SMOOTHING): Float {
        val a = alpha.coerceIn(0.01f, 1f)
        return current + (target - current) * a
    }

    /** True when the light vector moved enough to justify redrawing card overlays. */
    fun shouldPublishLightUpdate(oldX: Float, oldY: Float, newX: Float, newY: Float): Boolean {
        return hypot((newX - oldX).toDouble(), (newY - oldY).toDouble()) >= MIN_TILT_DELTA
    }

    /**
     * Converts cumulative vertical scroll pixels into a smooth periodic specular shift `[-0.35, 0.35]`
     * so scrolling naturally refracts light across beveled card rims.
     */
    fun scrollShiftFactor(scrollYPx: Int): Float {
        val radians = (scrollYPx / 260.0)
        return (sin(radians) * 0.35).toFloat().coerceIn(-0.35f, 0.35f)
    }

    /**
     * Optical refraction strength `[0.35f, 1.0f]` derived from glass mode & wallpaper frost.
     * Returns `0f` when glass mode is OFF.
     */
    fun refractionStrength(glassMode: String, frostPercent: Int): Float {
        if (!GlassMode.isEnabled(glassMode)) return 0f
        if (GlassMode.isGradient(glassMode)) return 0.78f
        val t = frostPercent.coerceIn(0, 100) / 100f
        return (0.45f + 0.55f * (1f - t * 0.45f)).coerceIn(0.35f, 1f)
    }

    /** True on Android 13+ (API 33+) where AGSL `RuntimeShader` and `RenderEffect` are available. */
    fun supportsAgsl(sdkInt: Int): Boolean = sdkInt >= 33
}
