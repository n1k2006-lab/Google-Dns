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
     * Матовость обоев по умолчанию (0 — почти полная прозрачность, 100 — плотное
     * матовое стекло). 55 соответствует прежнему фиксированному балансу scrim/blur.
     */
    const val DEFAULT_WALLPAPER_FROST = 55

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

    /** Приводит процент матовости обоев к диапазону `[0, 100]`. */
    fun clampWallpaperFrost(raw: Int): Int = raw.coerceIn(0, 100)

    /**
     * Радиус системного блюра обоев в dp для выбранной матовости.
     *
     * До 5 % включительно обои остаются полностью прозрачными без размытия (`0f`),
     * дальше радиус растёт линейно: 2 dp при 6 % и 38 dp при 100 %.
     */
    fun wallpaperBlurRadiusDp(frostPercent: Int): Float {
        val p = clampWallpaperFrost(frostPercent)
        if (p <= 5) return 0f
        val t = (p - 6) / 94f
        return 2f + (38f - 2f) * t
    }

    /**
     * Альфа-канал scrim поверх обоев: от почти прозрачного (0 %) до плотного (100 %).
     * С активным системным блюром scrim чуть светлее (24..218), без него плотнее
     * (32..230) — обои без размытия должны оставаться читаемыми.
     */
    fun wallpaperScrimAlpha(frostPercent: Int, blurActive: Boolean): Int {
        val t = clampWallpaperFrost(frostPercent) / 100f
        val alpha = if (blurActive) {
            24f + (218f - 24f) * t
        } else {
            32f + (230f - 32f) * t
        }
        return alpha.roundToInt().coerceIn(0, 255)
    }

    /** Заменяет альфа-канал ARGB-[color], не трогая RGB (альфа ограничивается 0..255). */
    fun withAlpha(color: Int, alpha: Int): Int {
        val a = alpha.coerceIn(0, 255)
        return (a shl 24) or (color and 0x00FFFFFF)
    }
}
