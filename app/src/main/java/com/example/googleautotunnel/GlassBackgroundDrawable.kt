package com.example.googleautotunnel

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
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.max

/**
 * Multi-layer ambient background for [GlassMode.GRADIENT].
 *
 * Compatible with both the 3-arg constructor `(topColor, bottomColor, initialGlowColor)`
 * and the optional 4th parameter [secondaryGlowColor]:
 * 1. Vertical base gradient ([topColor] -> [bottomColor]).
 * 2. Subtle counter-glow in the lower-right corner for frosted-glass depth.
 * 3. Top radial status glow that smoothly animates on [TunnelState.Phase] changes
 *    and supports a gentle breathing pulse via [setBreathing] while connecting.
 *
 * Zero object allocations inside [draw].
 */
class GlassBackgroundDrawable(
    private val topColor: Int,
    private val bottomColor: Int,
    initialGlowColor: Int,
    private val secondaryGlowColor: Int = Color.TRANSPARENT
) : Drawable() {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var currentGlowColor: Int = initialGlowColor
    private var targetGlowColor: Int = initialGlowColor
    private var breathingScale: Float = 1f
    private var glowAnimator: ValueAnimator? = null
    private var breathingAnimator: ValueAnimator? = null

    fun setGlowColor(color: Int, animate: Boolean = true) {
        if (color == targetGlowColor && glowAnimator == null) return
        targetGlowColor = color
        glowAnimator?.cancel()
        glowAnimator = null

        if (!animate || bounds.isEmpty) {
            currentGlowColor = color
            rebuildPrimaryGlowShader(bounds)
            invalidateSelf()
            return
        }

        val startColor = currentGlowColor
        val animator = ValueAnimator.ofObject(ArgbEvaluator(), startColor, color).apply {
            duration = GLOW_ANIMATION_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                currentGlowColor = anim.animatedValue as Int
                rebuildPrimaryGlowShader(bounds)
                invalidateSelf()
            }
        }
        glowAnimator = animator
        animator.start()
    }

    /**
     * Enables or disables a subtle breathing pulse on the top status glow
     * (ideal for [TunnelState.Phase.STARTING] while connecting or scanning).
     */
    fun setBreathing(enabled: Boolean) {
        if (!enabled) {
            if (breathingAnimator != null || breathingScale != 1f) {
                breathingAnimator?.cancel()
                breathingAnimator = null
                breathingScale = 1f
                rebuildPrimaryGlowShader(bounds)
                invalidateSelf()
            }
            return
        }
        if (breathingAnimator?.isRunning == true) return

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BREATHING_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val phase = anim.animatedValue as Float
                breathingScale = GlassFxMath.breathingScale(phase)
                rebuildPrimaryGlowShader(bounds)
                invalidateSelf()
            }
        }
        breathingAnimator = animator
        animator.start()
    }

    fun stopAnimation() {
        glowAnimator?.cancel()
        glowAnimator = null
        breathingAnimator?.cancel()
        breathingAnimator = null
        breathingScale = 1f
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            basePaint.shader = null
            glowPaint.shader = null
            secondaryPaint.shader = null
            return
        }
        basePaint.shader = LinearGradient(
            0f,
            bounds.top.toFloat(),
            0f,
            bounds.bottom.toFloat(),
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP
        )
        rebuildPrimaryGlowShader(bounds)
        rebuildSecondaryGlowShader(bounds)
    }

    private fun rebuildPrimaryGlowShader(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) {
            glowPaint.shader = null
            return
        }
        val effectiveColor = if (breathingScale == 1f) {
            currentGlowColor
        } else {
            GlassFxMath.scaleAlpha(currentGlowColor, breathingScale)
        }
        val radius = max(w, h) * PRIMARY_GLOW_RADIUS_FACTOR
        glowPaint.shader = RadialGradient(
            b.left + w * 0.5f,
            b.top + h * 0.15f,
            radius,
            effectiveColor,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildSecondaryGlowShader(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f || Color.alpha(secondaryGlowColor) == 0) {
            secondaryPaint.shader = null
            return
        }
        val radius = max(w, h) * SECONDARY_GLOW_RADIUS_FACTOR
        secondaryPaint.shader = RadialGradient(
            b.left + w * 0.88f,
            b.top + h * 0.82f,
            radius,
            secondaryGlowColor,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (basePaint.shader != null) {
            canvas.drawRect(bounds, basePaint)
        } else {
            canvas.drawColor(topColor)
        }
        if (secondaryPaint.shader != null) {
            canvas.drawRect(bounds, secondaryPaint)
        }
        if (glowPaint.shader != null) {
            canvas.drawRect(bounds, glowPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
        glowPaint.alpha = alpha
        secondaryPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        basePaint.colorFilter = colorFilter
        glowPaint.colorFilter = colorFilter
        secondaryPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        private const val GLOW_ANIMATION_MS = 360L
        private const val BREATHING_CYCLE_MS = 2_400L
        private const val PRIMARY_GLOW_RADIUS_FACTOR = 0.68f
        private const val SECONDARY_GLOW_RADIUS_FACTOR = 0.55f
    }
}
