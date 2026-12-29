package app.rcstext.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import app.rcstext.utils.BarTones
import app.rcstext.utils.barTones

/** Off: bars only change from left to right. Kept here like [gradientAmount]. */
@Volatile var barsFade = true

/** The color behind a bar on [background]. Without a [span] it stands alone. */
fun barBackground(color: Int, background: Int, span: BarSpan? = null, host: View? = null): Drawable =
    if (barsFade) BarDrawable(color, background, span, host) else barGradient(color)

/**
 * How far down one screen's bar reaches. Views right below it, like a tall title, can be [parts] of it: then all of them
 * together show one fade instead of one each, also while they scroll away.
 */
class BarSpan(private val root: View) {
    private val parts = mutableListOf<View>()
    private val place = IntArray(2)
    /** Of the bar alone, with the strip behind the clock. */
    var barHeight = 0
    var bottom = 0
        private set

    init {
        root.viewTreeObserver.addOnPreDrawListener { measure(); true }
    }

    fun add(part: View) { parts += part }
    fun topOf(view: View): Int { view.getLocationInWindow(place); return place[1] }

    private fun measure() {
        var reached = barHeight
        parts.filter { it.isAttachedToWindow && it.isShown && it.height > 0 }.map { topOf(it) to it }.sortedBy { it.first }.forEach { (top, part) ->
            if (top <= reached + 1) reached = maxOf(reached, top + part.height)
        }
        if (reached == bottom) return
        bottom = reached
        root.invalidate()
        (root as? FrostedScreen)?.redrawBar()
        parts.forEach(View::invalidate)
    }
}

/** A color with a second tone coming in at an angle, that melts into the screen below. */
class BarDrawable(color: Int, private val background: Int, private val span: BarSpan?, private val host: View?) : Drawable() {
    var color = color
        set(value) { field = value; layers = emptyList(); invalidateSelf() }
    private val paint = Paint(Paint.DITHER_FLAG) // dark fades show stripes otherwise
    private var layers = emptyList<Shader>()
    private var madeFor = 0 to 0
    private var opacity = 255

    override fun draw(canvas: Canvas) {
        val top = if (host == null || span == null) 0 else span.topOf(host)
        val isPart = span != null && top <= span.bottom
        val above = if (isPart) top else 0
        val height = if (isPart) span!!.bottom else bounds.height()
        if (bounds.isEmpty || height <= 0) return
        if (layers.isEmpty() || madeFor != bounds.width() to height) {
            layers = barLayers(barTones(barColorNow(color), background, gradientAmount), background, bounds.width().toFloat(), height.toFloat())
            madeFor = bounds.width() to height
        }
        val saved = canvas.save()
        canvas.clipRect(bounds)
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat() - above)
        val isSeeThrough = opacity < 255
        if (isSeeThrough) canvas.saveLayerAlpha(0f, 0f, bounds.width().toFloat(), height.toFloat(), opacity)
        layers.forEach { paint.shader = it; canvas.drawRect(0f, 0f, bounds.width().toFloat(), height.toFloat(), paint) }
        if (isSeeThrough) canvas.restore()
        canvas.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) { if (opacity != alpha) { opacity = alpha; invalidateSelf() } }
    override fun getAlpha() = opacity
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** From the back to the front. `ComputerLook` draws the same in CSS. */
private fun barLayers(tones: BarTones, background: Int, width: Float, height: Float): List<Shader> {
    fun clear(color: Int) = color and 0x00FFFFFF
    val reach = width * 0.9f
    val from = height * tones.fadeFrom
    return listOfNotNull(
        LinearGradient(0f, 0f, reach, reach * 0.4f, intArrayOf(tones.corner, tones.main, tones.main), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP),
        RadialGradient(width * 0.86f, 0f, width * 0.5f, intArrayOf(clear(tones.glow) or (0xB0 shl 24), clear(tones.glow)), null, Shader.TileMode.CLAMP),
        if (tones.isGentle) slantedFade(background, width, height) else null,
        LinearGradient(0f, from, 0f, height, FADE_SHARES.map { clear(background) or (Math.round(it * 255) shl 24) }.toIntArray(), null, Shader.TileMode.CLAMP),
    )
}

/** From the upper right to the lower left corner, however flat the bar is. Half strength, the fade after it does the rest. */
private fun slantedFade(background: Int, width: Float, height: Float): Shader {
    val diagonal = width * width + height * height
    val x = height * width * height / diagonal
    val y = width * width * height / diagonal
    val clear = background and 0x00FFFFFF
    return LinearGradient(width / 2 + x, height / 2 - y, width / 2 - x, height / 2 + y, intArrayOf(clear, clear, clear or (0x8C shl 24)), floatArrayOf(0f, 0.25f, 0.85f), Shader.TileMode.CLAMP)
}

/** Soft at both ends. */
private val FADE_SHARES = List(9) { step -> (step / 8f).let { it * it * (3 - 2 * it) } }
