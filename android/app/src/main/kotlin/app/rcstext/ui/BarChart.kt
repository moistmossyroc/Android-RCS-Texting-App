package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import app.rcstext.app
import app.rcstext.utils.visibleOn

/** [axis] is written under the bar, empty for most when there are many. [name] is for the number that shows on a touch. */
class Bar(val name: String, val axis: String, val value: Int)

/** Bars of one color. The tallest carries its number, and a finger on the chart shows the others. */
@SuppressLint("ViewConstructor")
class BarChart(context: Context, palette: Palette, private val bars: List<Bar>) : View(context) {
    private val most = bars.maxOf { it.value }.coerceAtLeast(1)
    private val tallest = bars.indexOfFirst { it.value == most }
    private var touched = -1
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = visibleOn(palette.accent, palette.background) }
    private val line = Paint().apply { color = 0x55808080 }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.dimText; textSize = 11 * context.resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER; typeface = context.app.settings.typeface() }
    private val number = Paint(small).apply { color = palette.text; textSize = small.textSize * 1.15f }
    private val shape = Path()

    init { contentDescription = bars.filter { it.value > 0 }.joinToString(", ") { "${it.name}: ${it.value}" } }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension(MeasureSpec.getSize(width), context.dp(150))

    override fun onDraw(canvas: Canvas) {
        val top = number.textSize * 1.8f
        val bottom = height - small.textSize * 1.8f
        val slot = width / bars.size.toFloat()
        val thickness = (slot - context.dp(2)).coerceAtMost(context.dp(24).toFloat())
        val radius = minOf(context.dp(4).toFloat(), thickness / 2)
        val shown = if (touched >= 0) touched else tallest
        bars.forEachIndexed { index, bar ->
            val middle = slot * (index + 0.5f)
            if (bar.value > 0) {
                val high = maxOf((bottom - top) * bar.value / most, radius)
                fill.alpha = if (touched < 0 || touched == index) 255 else 110
                shape.rewind()
                shape.addRoundRect(middle - thickness / 2, bottom - high, middle + thickness / 2, bottom, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                canvas.drawPath(shape, fill)
            }
            if (bar.axis.isNotEmpty()) canvas.drawText(bar.axis, small.measureText(bar.axis).let { middle.coerceIn(it / 2, width - it / 2) }, height - small.textSize * 0.4f, small)
        }
        canvas.drawRect(0f, bottom, width.toFloat(), bottom + 1, line)
        val bar = bars.getOrNull(shown) ?: return
        val text = if (touched < 0) "%,d".format(bar.value) else "${bar.name}: %,d".format(bar.value)
        val half = number.measureText(text) / 2
        val high = if (touched < 0) bottom - (bottom - top) * bar.value / most else top
        canvas.drawText(text, (slot * (shown + 0.5f)).coerceIn(half, maxOf(half, width - half)), high - number.textSize * 0.5f, number)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        touched = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> (event.x / width * bars.size).toInt().coerceIn(bars.indices)
            MotionEvent.ACTION_CANCEL -> -1 // the page scrolls
            else -> touched // stays, so it can be read without a finger on it
        }
        invalidate()
        return true
    }
}
