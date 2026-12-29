package com.example.googleautotunnel

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure JVM-testable math helpers for glass animations (ambient glow breathing,
 * specular glint sweep geometry, and alpha scaling without Android dependencies).
 */
object GlassFxMath {

    /**
     * Scales the alpha channel of an ARGB [color] by [factor] (clamped to `[0f, 1.5f]`),
     * leaving RGB channels untouched.
     */
    fun scaleAlpha(color: Int, factor: Float): Int {
        val clamped = factor.coerceIn(0f, 1.5f)
        val baseAlpha = (color ushr 24) and 0xFF
        val scaledAlpha = (baseAlpha * clamped).roundToInt().coerceIn(0, 255)
        return (scaledAlpha shl 24) or (color and 0x00FFFFFF)
    }

    /**
     * Smooth breathing multiplier in `[minScale, maxScale]` for a normalized cycle
     * `phase` in `[0f, 1f]` (0 -> minScale, 0.5 -> maxScale, 1 -> minScale).
     */
    fun breathingScale(
        phase: Float,
        minScale: Float = 0.72f,
        maxScale: Float = 1.18f
    ): Float {
        val p = phase.coerceIn(0f, 1f)
        val wave = sin(p * PI).toFloat().coerceIn(0f, 1f)
        return minScale + (maxScale - minScale) * wave
    }

    /**
     * Horizontal translation of a diagonal specular glint band of [bandWidth]
     * sweeping cleanly from fully left of `[0, width]` to fully right of it.
     */
    fun glintTranslateX(width: Float, bandWidth: Float, progress: Float): Float {
        if (width <= 0f || bandWidth <= 0f) return 0f
        val p = progress.coerceIn(0f, 1f)
        val startX = -bandWidth
        val endX = width + bandWidth
        return startX + (endX - startX) * p
    }
}
