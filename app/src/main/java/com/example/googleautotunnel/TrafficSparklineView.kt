package com.example.googleautotunnel

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/**
 * Мини-график скорости соединений для карточки сводки радара.
 *
 * Без внешних библиотек: 60 последних замеров рисуются плавной кривой, под ней —
 * мягкая вертикальная градиентная заливка. Все объекты (`Paint`, `Path`, шейдер)
 * создаются один раз; `LinearGradient` пересобирается только при смене высоты, а в
 * `onDraw` нет ни одной аллокации — график обновляется каждые 2 секунды.
 *
 * Пустой список, одна точка, все нули и нулевые размеры обрабатываются отдельно:
 * деления на ноль и «прыжков» кривой в этом случае быть не должно.
 */
class TrafficSparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        /** Сколько замеров держим в окне: 60 × 2 с ≈ две минуты. */
        const val MAX_POINTS = 60

        /** Прозрачность заливки под кривой: ~32% вверху и 0% у базовой линии. */
        private const val FILL_ALPHA = 82
    }

    private val density = resources.displayMetrics.density

    /** Замеры скорости (байт/с), от старых к новым. */
    private val samples = ArrayList<Long>(MAX_POINTS)

    private val linePath = Path()
    private val fillPath = Path()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.state_running)
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 6f * density), 0f)
        color = ContextCompat.getColor(context, R.color.state_running)
        alpha = 70
    }

    /** Новое окно замеров: последние [MAX_POINTS] значений, отрицательные — нули. */
    fun submitSamples(values: List<Long>) {
        samples.clear()
        val from = (values.size - MAX_POINTS).coerceAtLeast(0)
        for (index in from until values.size) {
            samples.add(if (values[index] < 0L) 0L else values[index])
        }
        invalidate()
    }

    /** Очищает график (туннель выключили или опрос остановлен). */
    fun clear() {
        samples.clear()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        updateGradient(height)
    }

    /** Градиент зависит от высоты: пересобираем только при её смене, не в onDraw. */
    private fun updateGradient(height: Int) {
        if (height <= 0) {
            fillPaint.shader = null
            return
        }
        val color = ContextCompat.getColor(context, R.color.state_running)
        fillPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            height.toFloat(),
            ColorUtils.setAlphaComponent(color, FILL_ALPHA),
            ColorUtils.setAlphaComponent(color, 0),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = this.width.toFloat()
        val height = this.height.toFloat()
        if (width <= 0f || height <= 0f || samples.isEmpty()) return

        val stroke = linePaint.strokeWidth
        val plotTop = stroke
        val plotBottom = (height - stroke).coerceAtLeast(plotTop)
        val plotHeight = plotBottom - plotTop

        var max = 0L
        for (value in samples) {
            if (value > max) max = value
        }

        fun yAt(value: Long): Float =
            if (max <= 0L) plotBottom else plotBottom - value.toFloat() / max.toFloat() * plotHeight

        // Одна точка: горизонтальная базовая линия без деления на (n - 1).
        if (samples.size == 1) {
            linePath.reset()
            linePath.moveTo(0f, plotBottom)
            linePath.lineTo(width, plotBottom)
            canvas.drawPath(linePath, linePaint)
            return
        }

        val step = width / (samples.size - 1).toFloat()
        linePath.reset()
        fillPath.reset()

        var previousX = 0f
        var previousY = yAt(samples[0])
        val firstX = previousX
        linePath.moveTo(previousX, previousY)
        fillPath.moveTo(previousX, previousY)

        for (index in 1 until samples.size) {
            val x = step * index
            val y = yAt(samples[index])
            // Квадратичная кривая через середину отрезка: линия плавная, без углов.
            val midX = (previousX + x) / 2f
            val midY = (previousY + y) / 2f
            linePath.quadTo(previousX, previousY, midX, midY)
            fillPath.quadTo(previousX, previousY, midX, midY)
            previousX = x
            previousY = y
        }
        linePath.lineTo(previousX, previousY)
        fillPath.lineTo(previousX, previousY)
        fillPath.lineTo(previousX, plotBottom)
        fillPath.lineTo(firstX, plotBottom)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        // Пунктир-ориентир посередине: видно, растёт ли график, даже когда он ровный.
        if (max > 0L) {
            val guideY = plotTop + plotHeight / 2f
            canvas.drawLine(0f, guideY, width, guideY, guidePaint)
        }
        canvas.drawPath(linePath, linePaint)
    }
}
