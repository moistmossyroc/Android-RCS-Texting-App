package app.rcstext.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.Rect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.utils.glassShare

/**
 * A screen whose [list] runs on behind the top bar and shows through it, blurred. The list may sit anywhere inside
 * [content]; what is laid out above it stays on top. With [hasTallTitle] the bar stays solid until the first row is gone.
 */
@SuppressLint("ViewConstructor")
class FrostedScreen(activity: Activity, private val palette: Palette, toolbar: View, private val content: ViewGroup, private val list: RecyclerView, private val hasTallTitle: Boolean) : FrameLayout(activity) {
    private val toolbarHeight = activity.dp(56)
    private val listPadding = list.paddingTop
    private val glass = Glass()
    private val bar = FrameLayout(activity).apply {
        isClickable = true // so taps don't reach the messages behind it
        addView(glass, LayoutParams(MATCH, MATCH))
        addView(toolbar, LayoutParams(MATCH, toolbarHeight, Gravity.BOTTOM))
    }

    var span: BarSpan? = null
        set(value) { field = value; glass.drawBar() }
    fun redrawBar() = glass.invalidate()

    /** Another color, like that of a selection, is never see-through. */
    var barColor: Int = palette.accent
        set(value) { field = value; glass.drawBar() }

    init {
        addView(content, LayoutParams(MATCH, MATCH))
        addView(bar, LayoutParams(MATCH, toolbarHeight))
        var above: View = list
        while (above !== this) {
            val parent = above.parent as ViewGroup
            parent.clipChildren = false
            parent.clipToPadding = false
            if (parent === content) for (index in 0 until parent.indexOfChild(above)) parent.getChildAt(index).apply { outlineProvider = null; translationZ = 1f }
            // Only open at the top: what is below the list has no background of its own.
            if (parent === content) above.addOnLayoutChangeListener { view, _, top, _, bottom, _, _, _, _ -> view.clipBounds = Rect(0, -content.height, view.width, bottom - top) }
            above = parent
        }
        setStatusBar(0)
    }

    fun setStatusBar(height: Int) {
        val full = height + toolbarHeight
        if (content.paddingTop == full) return
        bar.layoutParams = bar.layoutParams.apply { this.height = full }
        content.setPadding(0, full, 0, content.paddingBottom)
        list.layoutParams = (list.layoutParams as MarginLayoutParams).apply { topMargin = -full }
        list.setPadding(list.paddingLeft, listPadding + full, list.paddingRight, list.paddingBottom)
    }

    private inner class Glass : View(context) {
        private val blurred = RenderNode("glass").apply { setRenderEffect(RenderEffect.createBlurEffect(BLUR * density(), BLUR * density(), Shader.TileMode.CLAMP)) }
        private val mostSeen = glassShare(palette.accent, palette.onAccent)
        private var gradient = barBackground(palette.accent, palette.background)

        init {
            // Rows that only change their looks need no call: their own drawing is what is drawn here again.
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() { override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = invalidate() })
            list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }
        }

        private fun density() = resources.displayMetrics.density
        fun drawBar() { gradient = barBackground(barColor, palette.background, span, this); invalidate() }

        /** 0 while nothing is behind the bar. */
        private fun openness(): Float {
            if (barColor != palette.accent) return 0f
            val rows = list.layoutManager as LinearLayoutManager
            if (rows.findFirstVisibleItemPosition() < 0) return 0f
            val first = rows.findViewByPosition(0) ?: return 1f
            val hidden = if (hasTallTitle) height + OPENS_OVER * density() - first.bottom else list.paddingTop - first.top.toFloat()
            return (hidden / (OPENS_OVER * density())).coerceIn(0f, 1f)
        }

        override fun onDraw(canvas: Canvas) {
            val open = if (canvas.isHardwareAccelerated) openness() * mostSeen else 0f
            if (open > 0) {
                blurred.setPosition(0, 0, width, height)
                val behind = blurred.beginRecording()
                behind.drawColor(palette.background)
                list.draw(behind) // it starts where this view does
                blurred.endRecording()
                canvas.drawRenderNode(blurred)
            }
            gradient.alpha = Math.round(255 * (1 - open))
            gradient.setBounds(0, 0, width, height)
            gradient.draw(canvas)
        }
    }

    private companion object { const val BLUR = 18f; const val OPENS_OVER = 40 }
}
