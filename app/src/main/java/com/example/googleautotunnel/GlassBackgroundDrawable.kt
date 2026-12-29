package com.example.googleautotunnel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.max

/**
 * Живой фон режима «Градиент» (`GlassMode.GRADIENT`).
 *
 * Снизу вверх: вертикальный градиент `topColor → bottomColor` и мягкое радиальное
 * свечение под фазу туннеля (`glass_glow_running` / `_starting` / `_stopped`).
 * Свечение перекрашивается плавно (320 мс, `ArgbEvaluator`) при смене фазы
 * [TunnelState.Phase]; при первом показе цвет ставится мгновенно, чтобы фон не
 * «мигал» из прозрачного состояния.
 *
 * Шейдеры пересобираются только в [onBoundsChange] и при смене цвета — в `draw()`
 * нет ни одной аллокации `Paint`/`Shader`, фон не нагружает кадры.
 */
class GlassBackgroundDrawable(
    private val topColor: Int,
    private val bottomColor: Int,
    glowColor: Int
) : Drawable() {

    companion object {
        /** Центр свечения по горизонтали — посередине экрана. */
        private const val GLOW_CENTER_X = 0.5f

        /** Центр свечения по вертикали — верхняя часть экрана (под статус-баром). */
        private const val GLOW_CENTER_Y = 0.16f

        /** Радиус свечения относительно большей стороны экрана. */
        private const val GLOW_RADIUS_FACTOR = 0.65f

        /** Длительность перекраски свечения при смене фазы туннеля. */
        private const val GLOW_ANIMATION_MS = 320L
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /** Текущий цвет свечения: во время анимации пересчитывается каждый кадр. */
    private var glowColor: Int = glowColor

    private var glowAnimator: ValueAnimator? = null

    private val evaluator = ArgbEvaluator()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) {
            fillPaint.shader = null
            glowPaint.shader = null
            return
        }
        fillPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            height,
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP
        )
        updateGlowShader(width, height)
    }

    /**
     * Перекрашивает свечение: [animate] = `false` ставит цвет сразу (первый показ),
     * `true` — плавный переход 320 мс.
     */
    fun setGlowColor(color: Int, animate: Boolean) {
        glowAnimator?.cancel()
        glowAnimator = null
        if (!animate) {
            glowColor = color
            rebuildGlow()
            invalidateSelf()
            return
        }
        val from = glowColor
        if (from == color) return
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GLOW_ANIMATION_MS
            addUpdateListener { value ->
                glowColor = evaluator.evaluate(value.animatedFraction, from, color) as Int
                rebuildGlow()
                invalidateSelf()
            }
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (glowAnimator === animation) glowAnimator = null
            }
        })
        glowAnimator = animation
        animation.start()
    }

    /** Останавливает анимацию (вызывается из `MainActivity.onDestroy`). */
    fun stopAnimation() {
        glowAnimator?.cancel()
        glowAnimator = null
    }

    /** Пересобирает радиальный шейдер под текущие границы и цвет свечения. */
    private fun rebuildGlow() {
        val bounds = bounds
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) {
            glowPaint.shader = null
            return
        }
        updateGlowShader(width, height)
    }

    private fun updateGlowShader(width: Float, height: Float) {
        glowPaint.shader = RadialGradient(
            width * GLOW_CENTER_X,
            height * GLOW_CENTER_Y,
            max(width, height) * GLOW_RADIUS_FACTOR,
            glowColor,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val fill = fillPaint.shader
        if (fill != null) canvas.drawRect(bounds, fillPaint)
        val glow = glowPaint.shader
        if (glow != null) canvas.drawRect(bounds, glowPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        glowPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        glowPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
