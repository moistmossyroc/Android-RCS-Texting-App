package app.rcstext.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Stored by position, so new ones go at the end. */
enum class CircleEdge(val label: String) { SHARP("Off"), GLOW("Glow"), FADE("Fade out") }

/** The contact circle in a chat's top bar. Stored by position, so new ones go at the end. */
enum class BarCircle(val label: String) { OUTLINE("Outline"), FILLED("Filled") }

/** A filled circle whose color runs out into its surroundings. It draws past its bounds, so the view around it must not clip. */
class CircleDrawable(private val color: Int, private val edge: CircleEdge) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@CircleDrawable.color }
    private val surround = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(bounds: Rect) {
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        if (radius <= 0f || edge == CircleEdge.SHARP) return
        fun faded(share: Float) = color and 0xFFFFFF or ((share * 255).toInt() shl 24)
        // Several steps, because an even fade ends in a visible ring.
        val (colors, stops) = when (edge) {
            CircleEdge.FADE -> intArrayOf(faded(1f), faded(1f), faded(0.72f), faded(0.3f), faded(0.08f), faded(0f)) to floatArrayOf(0f, 0.58f, 0.72f, 0.83f, 0.91f, 0.96f)
            else -> intArrayOf(faded(0.6f), faded(0.6f), faded(0.3f), faded(0.1f), faded(0f)) to floatArrayOf(0f, 1 / REACH, 0.81f, 0.89f, 0.96f)
        }
        surround.shader = RadialGradient(bounds.exactCenterX(), bounds.exactCenterY(), radius * REACH, colors, stops, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        // A little short of where the fade ends, so no drawing error at its rim can show as a ring.
        if (edge != CircleEdge.SHARP) canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius * REACH * 0.97f, surround)
        if (edge != CircleEdge.FADE) canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, fill)
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; surround.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { fill.colorFilter = filter; surround.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object { const val REACH = 1.36f }
}

/** A round spot in the middle of a view that is wider than high. */
class CenteredCircle(color: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(canvas: android.graphics.Canvas) = canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), minOf(bounds.width(), bounds.height()) * 0.46f, paint)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
