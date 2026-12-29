package com.example.googleautotunnel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import java.util.function.Consumer
import kotlin.math.max

/**
 * Ready-made frosted-glass drawables, specular glint animations, and Android 12+
 * live blur listener designed to layer cleanly onto existing views via [View.getOverlay].
 */
object GlassSurfaceDrawables {

    private class HighlightState(
        val drawable: GlassSpecularOverlayDrawable,
        val layoutListener: View.OnLayoutChangeListener
    )

    private class GlintState(
        val drawable: GlassGlintOverlayDrawable,
        val animator: ValueAnimator,
        val attachListener: View.OnAttachStateChangeListener
    )

    /**
     * Attaches a frosted-glass specular sheen and top-lit gradient border to [view]
     * via [View.getOverlay], preserving [MaterialCardView] background, ripple, and stroke.
     * Idempotent per view instance.
     */
    fun attachGlassHighlight(
        view: View,
        cornerRadiusPx: Float = resolveCornerRadiusPx(view),
        strokeWidthDp: Float = 1f
    ) {
        if (view.getTag(R.id.tag_glass_highlight_state) != null) return

        val ctx = view.context
        val drawable = GlassSpecularOverlayDrawable(
            sheenTopColor = ContextCompat.getColor(ctx, R.color.glass_fx_sheen_top),
            sheenMidColor = ContextCompat.getColor(ctx, R.color.glass_fx_sheen_mid),
            borderTopColor = ContextCompat.getColor(ctx, R.color.glass_fx_border_top),
            borderBottomColor = ContextCompat.getColor(ctx, R.color.glass_fx_border_bottom),
            cornerRadiusPx = cornerRadiusPx,
            strokeWidthPx = dpToPx(ctx, strokeWidthDp)
        )

        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            drawable.setBounds(0, 0, v.width, v.height)
        }

        if (view.width > 0 && view.height > 0) {
            drawable.setBounds(0, 0, view.width, view.height)
        }
        view.overlay.add(drawable)
        view.addOnLayoutChangeListener(listener)
        view.setTag(R.id.tag_glass_highlight_state, HighlightState(drawable, listener))
    }

    fun detachGlassHighlight(view: View) {
        val state = view.getTag(R.id.tag_glass_highlight_state) as? HighlightState ?: return
        view.removeOnLayoutChangeListener(state.layoutListener)
        view.overlay.remove(state.drawable)
        view.setTag(R.id.tag_glass_highlight_state, null)
    }

    /**
     * Plays a crisp one-shot diagonal frosted light-glint sweep across [view]
     * (e.g. when the tunnel transitions to RUNNING). Self-cleans on finish or view detach.
     */
    fun playGlassGlint(
        view: View,
        cornerRadiusPx: Float = resolveCornerRadiusPx(view),
        durationMs: Long = GLINT_DURATION_MS
    ) {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return

        cancelGlassGlint(view)

        val glintColor = ContextCompat.getColor(view.context, R.color.glass_fx_glint)
        val drawable = GlassGlintOverlayDrawable(
            glintColor = glintColor,
            cornerRadiusPx = cornerRadiusPx
        ).apply {
            setBounds(0, 0, view.width, view.height)
        }
        view.overlay.add(drawable)

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                drawable.setProgress(anim.animatedValue as Float)
            }
        }

        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                cancelGlassGlint(v)
            }
        }

        val state = GlintState(drawable, animator, attachListener)
        view.setTag(R.id.tag_glass_glint_state, state)
        view.addOnAttachStateChangeListener(attachListener)

        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                cleanupGlintState(view, state)
            }

            override fun onAnimationCancel(animation: Animator) {
                cleanupGlintState(view, state)
            }
        })
        animator.start()
    }

    fun cancelGlassGlint(view: View) {
        val state = view.getTag(R.id.tag_glass_glint_state) as? GlintState ?: return
        state.animator.cancel()
        cleanupGlintState(view, state)
    }

    private fun cleanupGlintState(view: View, state: GlintState) {
        if (view.getTag(R.id.tag_glass_glint_state) === state) {
            view.setTag(R.id.tag_glass_glint_state, null)
        }
        view.removeOnAttachStateChangeListener(state.attachListener)
        view.overlay.remove(state.drawable)
    }

    /** Creates a frosted-glass gradient background for BottomNavigationView with a 1dp luminous top edge. */
    fun createBottomNavBackground(context: Context): Drawable {
        return GlassBottomNavDrawable(
            topColor = ContextCompat.getColor(context, R.color.glass_fx_nav_top),
            bottomColor = ContextCompat.getColor(context, R.color.glass_fx_nav_bottom),
            dividerColor = ContextCompat.getColor(context, R.color.glass_fx_nav_divider),
            dividerHeightPx = dpToPx(context, 1f)
        )
    }

    private fun resolveCornerRadiusPx(view: View): Float {
        if (view is MaterialCardView && view.radius > 0f) {
            return view.radius
        }
        return dpToPx(view.context, 20f)
    }

    private fun dpToPx(context: Context, dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }

    private const val GLINT_DURATION_MS = 650L
}

/**
 * Subtle frosted upper sheen + top-lit gradient border drawn inside a view's overlay.
 * Zero allocations in [draw].
 */
class GlassSpecularOverlayDrawable(
    private val sheenTopColor: Int,
    private val sheenMidColor: Int,
    private val borderTopColor: Int,
    private val borderBottomColor: Int,
    private val cornerRadiusPx: Float,
    private val strokeWidthPx: Float
) : Drawable() {

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val sheenRect = RectF()
    private val borderRect = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) {
            sheenPaint.shader = null
            borderPaint.shader = null
            return
        }

        val halfStroke = strokeWidthPx * 0.5f
        sheenRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        borderRect.set(
            bounds.left + halfStroke,
            bounds.top + halfStroke,
            bounds.right - halfStroke,
            bounds.bottom - halfStroke
        )

        sheenPaint.shader = LinearGradient(
            0f,
            bounds.top.toFloat(),
            0f,
            bounds.top + h * 0.42f,
            intArrayOf(sheenTopColor, sheenMidColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        borderPaint.shader = LinearGradient(
            0f,
            bounds.top.toFloat(),
            0f,
            bounds.bottom.toFloat(),
            borderTopColor,
            borderBottomColor,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (sheenPaint.shader != null) {
            canvas.drawRoundRect(sheenRect, cornerRadiusPx, cornerRadiusPx, sheenPaint)
        }
        if (borderPaint.shader != null) {
            val insetRadius = (cornerRadiusPx - strokeWidthPx * 0.5f).coerceAtLeast(0f)
            canvas.drawRoundRect(borderRect, insetRadius, insetRadius, borderPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        sheenPaint.alpha = alpha
        borderPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        sheenPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Hardware-friendly diagonal specular glint band translated via [Shader.setLocalMatrix].
 * Anti-aliased to the card's rounded corners with zero per-frame allocations.
 */
class GlassGlintOverlayDrawable(
    private val glintColor: Int,
    private val cornerRadiusPx: Float
) : Drawable() {

    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cardRect = RectF()
    private val shaderMatrix = Matrix()
    private var glintShader: LinearGradient? = null
    private var bandWidth: Float = 0f
    private var progress: Float = 0f

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        updateShaderMatrix()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) {
            glintShader = null
            glintPaint.shader = null
            return
        }
        cardRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        bandWidth = (w * 0.42f).coerceAtLeast(1f)
        val shader = LinearGradient(
            0f,
            0f,
            bandWidth,
            bandWidth * 0.35f,
            intArrayOf(Color.TRANSPARENT, glintColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        glintShader = shader
        glintPaint.shader = shader
        updateShaderMatrix()
    }

    private fun updateShaderMatrix() {
        val shader = glintShader ?: return
        val dx = GlassFxMath.glintTranslateX(cardRect.width(), bandWidth, progress)
        shaderMatrix.setTranslate(cardRect.left + dx, cardRect.top)
        shader.setLocalMatrix(shaderMatrix)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || glintPaint.shader == null) return
        canvas.drawRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, glintPaint)
    }

    override fun setAlpha(alpha: Int) {
        glintPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        glintPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Translucent frosted-glass background for BottomNavigationView with a 1dp luminous top border.
 */
class GlassBottomNavDrawable(
    private val topColor: Int,
    private val bottomColor: Int,
    private val dividerColor: Int,
    private val dividerHeightPx: Float
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dividerColor
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            fillPaint.shader = null
            return
        }
        fillPaint.shader = LinearGradient(
            0f,
            bounds.top.toFloat(),
            0f,
            bounds.bottom.toFloat(),
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (fillPaint.shader != null) {
            canvas.drawRect(bounds, fillPaint)
        } else {
            canvas.drawColor(topColor)
        }
        canvas.drawRect(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.top + dividerHeightPx,
            dividerPaint
        )
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        dividerPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        dividerPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Semi-transparent scrim drawn over the live wallpaper in [GlassMode.WALLPAPER],
 * paired with a subtle animated top status tint and optional breathing pulse while connecting.
 */
class GlassWallpaperScrimDrawable(
    initialScrimColor: Int,
    initialTintColor: Int
) : Drawable() {

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = initialScrimColor
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var currentTintColor: Int = initialTintColor
    private var targetTintColor: Int = initialTintColor
    private var breathingScale: Float = 1f
    private var tintAnimator: ValueAnimator? = null
    private var breathingAnimator: ValueAnimator? = null

    fun setScrimColor(color: Int) {
        if (scrimPaint.color == color) return
        scrimPaint.color = color
        invalidateSelf()
    }

    fun setStatusTintColor(color: Int, animate: Boolean = true) {
        if (color == targetTintColor && tintAnimator == null) return
        targetTintColor = color
        tintAnimator?.cancel()
        tintAnimator = null

        if (!animate || bounds.isEmpty) {
            currentTintColor = color
            rebuildTintShader(bounds)
            invalidateSelf()
            return
        }

        val startColor = currentTintColor
        val animator = ValueAnimator.ofObject(ArgbEvaluator(), startColor, color).apply {
            duration = TINT_ANIMATION_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                currentTintColor = anim.animatedValue as Int
                rebuildTintShader(bounds)
                invalidateSelf()
            }
        }
        tintAnimator = animator
        animator.start()
    }

    fun setBreathing(enabled: Boolean) {
        if (!enabled) {
            if (breathingAnimator != null || breathingScale != 1f) {
                breathingAnimator?.cancel()
                breathingAnimator = null
                breathingScale = 1f
                rebuildTintShader(bounds)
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
                breathingScale = GlassFxMath.breathingScale(anim.animatedValue as Float)
                rebuildTintShader(bounds)
                invalidateSelf()
            }
        }
        breathingAnimator = animator
        animator.start()
    }

    fun stopAnimation() {
        tintAnimator?.cancel()
        tintAnimator = null
        breathingAnimator?.cancel()
        breathingAnimator = null
        breathingScale = 1f
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildTintShader(bounds)
    }

    private fun rebuildTintShader(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f || Color.alpha(currentTintColor) == 0) {
            tintPaint.shader = null
            return
        }
        val effectiveColor = if (breathingScale == 1f) {
            currentTintColor
        } else {
            GlassFxMath.scaleAlpha(currentTintColor, breathingScale)
        }
        tintPaint.shader = RadialGradient(
            b.left + w * 0.5f,
            b.top + h * 0.14f,
            max(w, h) * 0.62f,
            effectiveColor,
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawRect(bounds, scrimPaint)
        if (tintPaint.shader != null) {
            canvas.drawRect(bounds, tintPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        scrimPaint.alpha = alpha
        tintPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        scrimPaint.colorFilter = colorFilter
        tintPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val TINT_ANIMATION_MS = 360L
        private const val BREATHING_CYCLE_MS = 2_400L
    }
}

/**
 * Lightweight Android 12+ listener that notifies [MainActivity] when system cross-window
 * blur toggles at runtime (e.g. Battery Saver turned on/off) so scrim density adapts live.
 */
class GlassBlurLiveSync {

    private var listener: Consumer<Boolean>? = null

    fun attach(activity: Activity, onBlurStateChanged: (Boolean) -> Unit) {
        detach(activity)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val consumer = Consumer<Boolean> { enabled ->
            onBlurStateChanged(enabled)
        }
        listener = consumer
        runCatching {
            activity.windowManager.addCrossWindowBlurEnabledListener(consumer)
        }
    }

    fun detach(activity: Activity) {
        val current = listener ?: return
        listener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                activity.windowManager.removeCrossWindowBlurEnabledListener(current)
            }
        }
    }
}
