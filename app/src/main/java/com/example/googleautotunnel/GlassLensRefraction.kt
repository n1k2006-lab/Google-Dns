package com.example.googleautotunnel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.util.TypedValue
import android.view.View
import androidx.annotation.RequiresApi
import com.google.android.material.card.MaterialCardView
import java.util.Collections
import java.util.WeakHashMap

/**
 * In-app optical glass refraction engine (Android 13+ AGSL [RuntimeShader] + [RenderEffect],
 * with a crisp zero-crash Canvas fallback on Android < 13):
 *
 * 1. **Card Optical Bevel Refraction ([attachCardLens]):**
 *    Draws an SDF-based Fresnel glass bevel with subtle RGB chromatic dispersion and
 *    specular caustics along the rounded perimeter of glass cards via [View.getOverlay].
 *    The center remains 100% transparent so card text stays razor-sharp, while the optical
 *    rim light shifts live as the user tilts the phone or scrolls the screen.
 *
 * 2. **Scrolling Bottom-Edge Glass Meniscus ([attachScrollMeniscus] / [detachScrollMeniscus]):**
 *    Attaches a real pixel-bending AGSL [RenderEffect] to `fragmentContainer`'s bottom 20dp
 *    lip right where scrolling cards slide beneath the frosted bottom navigation bar, creating
 *    live optical refraction + subtle RGB prism dispersion at native GPU refresh rate (0 CPU/frame).
 */
object GlassLensRefraction {

    private val activeLenses = Collections.newSetFromMap(WeakHashMap<GlassLensBevelDrawable, Boolean>())
    private var lightX: Float = GlassLensMath.DEFAULT_LIGHT_X
    private var lightY: Float = GlassLensMath.DEFAULT_LIGHT_Y
    private var scrollShift: Float = 0f

    private class LensAttachState(
        val drawable: GlassLensBevelDrawable,
        val layoutListener: View.OnLayoutChangeListener
    )

    fun attachCardLens(
        view: View,
        cornerRadiusPx: Float = resolveCornerRadiusPx(view),
        bevelDp: Float = 11f,
        strength: Float = 0.85f
    ) {
        val existing = view.getTag(R.id.tag_glass_lens_refraction) as? LensAttachState
        if (existing != null) {
            existing.drawable.setStrength(strength)
            return
        }

        val ctx = view.context
        val drawable = GlassLensBevelDrawable(
            cornerRadiusPx = cornerRadiusPx,
            bevelPx = dpToPx(ctx, bevelDp),
            initialStrength = strength
        ).apply {
            setLightVector(lightX, lightY, scrollShift)
        }

        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            drawable.setBounds(0, 0, v.width, v.height)
        }
        if (view.width > 0 && view.height > 0) {
            drawable.setBounds(0, 0, view.width, view.height)
        }
        view.overlay.add(drawable)
        view.addOnLayoutChangeListener(listener)
        view.setTag(R.id.tag_glass_lens_refraction, LensAttachState(drawable, listener))
        activeLenses.add(drawable)
    }

    fun detachCardLens(view: View) {
        val state = view.getTag(R.id.tag_glass_lens_refraction) as? LensAttachState ?: return
        view.removeOnLayoutChangeListener(state.layoutListener)
        view.overlay.remove(state.drawable)
        view.setTag(R.id.tag_glass_lens_refraction, null)
        activeLenses.remove(state.drawable)
    }

    fun updateLightFromTilt(x: Float, y: Float) {
        if (!GlassLensMath.shouldPublishLightUpdate(lightX, lightY, x, y)) return
        lightX = x
        lightY = y
        dispatchLightToCards()
    }

    fun updateScrollOffset(scrollYPx: Int) {
        val next = GlassLensMath.scrollShiftFactor(scrollYPx)
        if (kotlin.math.abs(next - scrollShift) < 0.008f) return
        scrollShift = next
        dispatchLightToCards()
    }

    fun updatePhaseTint(phase: TunnelState.Phase) {
        val tintColor = when (phase) {
            TunnelState.Phase.RUNNING -> 0xFF27B874.toInt()
            TunnelState.Phase.STARTING -> 0xFFF59E0B.toInt()
            TunnelState.Phase.STOPPED -> 0xFF38BDF8.toInt()
        }
        for (lens in activeLenses) {
            lens.setAccentTint(tintColor)
        }
    }

    private fun dispatchLightToCards() {
        for (lens in activeLenses) {
            lens.setLightVector(lightX, lightY, scrollShift)
        }
    }

    fun attachScrollMeniscus(container: View, strength: Float): () -> Unit {
        if (!GlassLensMath.supportsAgsl(Build.VERSION.SDK_INT) || strength <= 0f) {
            detachScrollMeniscus(container)
            return {}
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            attachScrollMeniscusApi33(container, strength)
        } else {
            {}
        }
    }

    fun detachScrollMeniscus(container: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { container.setRenderEffect(null) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun attachScrollMeniscusApi33(container: View, strength: Float): () -> Unit {
        val shader = runCatching { RuntimeShader(MENISCUS_REFRACTION_AGSL) }.getOrNull()
            ?: return {}

        val bandPx = dpToPx(container.context, GlassLensMath.MENISCUS_BAND_DP)
        val maxDispPx = dpToPx(container.context, GlassLensMath.MENISCUS_MAX_DISPLACEMENT_DP)

        fun applyEffect(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            runCatching {
                shader.setFloatUniform("uSize", w.toFloat(), h.toFloat())
                shader.setFloatUniform("uBandHeight", bandPx)
                shader.setFloatUniform("uMaxDisp", maxDispPx * strength.coerceIn(0f, 1f))
                shader.setFloatUniform("uChroma", (1.6f * strength).coerceIn(0f, 2.2f))
                container.setRenderEffect(
                    RenderEffect.createRuntimeShaderEffect(shader, "content")
                )
            }
        }

        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            applyEffect(v.width, v.height)
        }
        container.addOnLayoutChangeListener(listener)
        if (container.width > 0 && container.height > 0) {
            applyEffect(container.width, container.height)
        }

        return {
            container.removeOnLayoutChangeListener(listener)
            detachScrollMeniscus(container)
        }
    }

    private fun resolveCornerRadiusPx(view: View): Float {
        if (view is MaterialCardView && view.radius > 0f) return view.radius
        return dpToPx(view.context, 20f)
    }

    private fun dpToPx(context: Context, dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }

    internal const val MENISCUS_REFRACTION_AGSL = """
        uniform shader content;
        uniform float2 uSize;
        uniform float uBandHeight;
        uniform float uMaxDisp;
        uniform float uChroma;

        half4 main(float2 fragCoord) {
            float distFromBottom = uSize.y - fragCoord.y;
            if (distFromBottom >= uBandHeight || uBandHeight <= 1.0) {
                return content.eval(fragCoord);
            }
            float t = clamp(1.0 - (distFromBottom / uBandHeight), 0.0, 1.0);
            float lensCurve = t * t * (3.0 - 2.0 * t);

            float centerOffset = (fragCoord.x / max(uSize.x, 1.0)) - 0.5;
            float2 refractOffset = float2(
                centerOffset * uMaxDisp * 0.55 * lensCurve,
                -uMaxDisp * lensCurve
            );

            float2 uvR = clamp(fragCoord + refractOffset + float2(uChroma * lensCurve, 0.0), float2(0.0), uSize - float2(1.0));
            float2 uvG = clamp(fragCoord + refractOffset, float2(0.0), uSize - float2(1.0));
            float2 uvB = clamp(fragCoord + refractOffset - float2(uChroma * lensCurve, 0.0), float2(0.0), uSize - float2(1.0));

            half4 sR = content.eval(uvR);
            half4 sG = content.eval(uvG);
            half4 sB = content.eval(uvB);

            half3 rgb = half3(sR.r, sG.g, sB.b);
            float sheen = smoothstep(0.65, 1.0, lensCurve) * 0.06;
            rgb += half3(sheen);
            return half4(rgb, sG.a);
        }
    """

    internal const val CARD_BEVEL_REFRACTION_AGSL = """
        uniform float2 uSize;
        uniform float uRadius;
        uniform float uBevel;
        uniform float2 uLightDir;
        uniform float uStrength;
        uniform float3 uAccent;

        float roundedBoxSdf(float2 p, float2 halfSize, float r) {
            float2 q = abs(p) - (halfSize - float2(r));
            return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSize = uSize * 0.5;
            float r = min(uRadius, min(halfSize.x, halfSize.y));
            float2 p = fragCoord - halfSize;

            float d = roundedBoxSdf(p, halfSize, r);
            if (d > 0.0 || d < -uBevel) {
                return half4(0.0);
            }

            float2 q = abs(p) - (halfSize - float2(r));
            float2 grad = (q.x > 0.0 || q.y > 0.0)
                ? normalize(max(q, float2(0.0001)) * sign(p))
                : ((q.x > q.y) ? float2(sign(p.x), 0.0) : float2(0.0, sign(p.y)));

            float edgeT = clamp(-d / max(uBevel, 1.0), 0.0, 1.0);
            float fresnel = pow(1.0 - edgeT, 2.4);

            float align = dot(grad, normalize(uLightDir));
            float specPrimary = pow(clamp(align, 0.0, 1.0), 2.0);
            float causticOpposite = pow(clamp(-align, 0.0, 1.0), 2.2);

            float outerRim = smoothstep(0.22, 0.0, edgeT);
            float innerLip = smoothstep(0.10, 0.24, edgeT) * smoothstep(0.44, 0.24, edgeT);

            float prismR = smoothstep(0.0, 0.30, edgeT) * smoothstep(0.62, 0.25, edgeT) * specPrimary;
            float prismB = smoothstep(0.14, 0.45, edgeT) * smoothstep(0.85, 0.45, edgeT) * specPrimary;

            float3 col = float3(0.0);
            col += float3(1.0, 1.0, 1.0) * (outerRim * (0.28 + 0.52 * specPrimary) + innerLip * 0.22 * specPrimary);
            col += float3(0.42, 0.85, 1.0) * prismB * 0.28;
            col += float3(1.0, 0.72, 0.58) * prismR * 0.16;
            col += uAccent * (fresnel * causticOpposite * 0.42);

            float alpha = clamp(
                (outerRim * (0.22 + 0.45 * specPrimary) +
                 fresnel * (0.14 * specPrimary + 0.24 * causticOpposite) +
                 innerLip * 0.16) * uStrength,
                0.0,
                0.72
            );
            return half4(col * alpha, alpha);
        }
    """
}

class GlassLensBevelDrawable(
    private val cornerRadiusPx: Float,
    private val bevelPx: Float,
    initialStrength: Float = 0.85f
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val rect = RectF()
    private var runtimeShader: Any? = null

    private var lightX: Float = GlassLensMath.DEFAULT_LIGHT_X
    private var lightY: Float = GlassLensMath.DEFAULT_LIGHT_Y
    private var scrollShift: Float = 0f
    private var strength: Float = initialStrength.coerceIn(0f, 1f)
    private var accentR: Float = 0.15f
    private var accentG: Float = 0.72f
    private var accentB: Float = 0.45f

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runtimeShader = runCatching {
                RuntimeShader(GlassLensRefraction.CARD_BEVEL_REFRACTION_AGSL)
            }.getOrNull()
        }
    }

    fun setLightVector(x: Float, y: Float, scroll: Float) {
        lightX = x
        lightY = y
        scrollShift = scroll
        syncShaderUniforms()
        invalidateSelf()
    }

    fun setStrength(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (next == strength) return
        strength = next
        syncShaderUniforms()
        invalidateSelf()
    }

    fun setAccentTint(color: Int) {
        accentR = Color.red(color) / 255f
        accentG = Color.green(color) / 255f
        accentB = Color.blue(color) / 255f
        syncShaderUniforms()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        syncShaderUniforms()
    }

    private fun syncShaderUniforms() {
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) {
            paint.shader = null
            fallbackPaint.shader = null
            return
        }

        val lx = (lightX + scrollShift * 0.65f).coerceIn(-1.2f, 1.2f)
        val ly = (lightY - scrollShift * 0.45f).coerceIn(-1.2f, 1.2f)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader is RuntimeShader) {
            val shader = runtimeShader as RuntimeShader
            runCatching {
                shader.setFloatUniform("uSize", w, h)
                shader.setFloatUniform("uRadius", cornerRadiusPx)
                shader.setFloatUniform("uBevel", bevelPx)
                shader.setFloatUniform("uLightDir", lx, ly)
                shader.setFloatUniform("uStrength", strength)
                shader.setFloatUniform("uAccent", accentR, accentG, accentB)
                paint.shader = shader
            }
            return
        }

        val startX = rect.centerX() + lx * w * 0.5f
        val startY = rect.centerY() + ly * h * 0.5f
        val endX = rect.centerX() - lx * w * 0.5f
        val endY = rect.centerY() - ly * h * 0.5f
        val topAlpha = (110 * strength).toInt().coerceIn(0, 255)
        val botAlpha = (64 * strength).toInt().coerceIn(0, 255)
        val accentColor = Color.argb(
            botAlpha,
            (accentR * 255).toInt().coerceIn(0, 255),
            (accentG * 255).toInt().coerceIn(0, 255),
            (accentB * 255).toInt().coerceIn(0, 255)
        )
        fallbackPaint.shader = LinearGradient(
            startX,
            startY,
            endX,
            endY,
            intArrayOf(Color.argb(topAlpha, 255, 255, 255), Color.TRANSPARENT, accentColor),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || strength <= 0f) return
        if (paint.shader != null) {
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        } else if (fallbackPaint.shader != null) {
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, fallbackPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        fallbackPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        fallbackPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class GlassTiltTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var active = false
    private var smoothX = GlassLensMath.DEFAULT_LIGHT_X
    private var smoothY = GlassLensMath.DEFAULT_LIGHT_Y

    fun start() {
        if (active) return
        // Локальные ссылки: смарт-каст свойств не работает внутри лямбды runCatching.
        val manager = sensorManager ?: return
        val target = sensor ?: return
        active = runCatching {
            manager.registerListener(this, target, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
    }

    fun stop() {
        if (!active) return
        val manager = sensorManager ?: return
        runCatching { manager.unregisterListener(this) }
        active = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val values = event?.values ?: return
        if (values.size < 2) return
        val (targetX, targetY) = GlassLensMath.normalizeTiltToLight(values[0], values[1])
        smoothX = GlassLensMath.smoothAxis(smoothX, targetX)
        smoothY = GlassLensMath.smoothAxis(smoothY, targetY)
        GlassLensRefraction.updateLightFromTilt(smoothX, smoothY)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
