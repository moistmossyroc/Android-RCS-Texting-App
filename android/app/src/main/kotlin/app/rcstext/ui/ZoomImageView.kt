package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView

/** Pinch or double-tap to zoom, drag to look around. At its edge, a drag goes on to the next picture. */
class ZoomImageView(context: Context, private val onSingleTap: () -> Unit) : ImageView(context) {
    private val placement = Matrix()
    private var fit = 1f
    private var zoom = 1f

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean { zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY); return true }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean { onSingleTap(); return true }
        override fun onDoubleTap(event: MotionEvent): Boolean { zoomTo(if (zoom > 1.05f) 1f else DOUBLE_TAP_ZOOM, event.x, event.y); return true }
        override fun onScroll(start: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1.01f) return false
            val before = shown()
            placement.postTranslate(-dx, -dy)
            keepInside()
            // Nothing left to see on that side, so let the pager have it.
            if (shown().left == before.left && Math.abs(dx) > Math.abs(dy)) parent.requestDisallowInterceptTouchEvent(false)
            return true
        }
    })

    init { scaleType = ScaleType.MATRIX }

    override fun setImageDrawable(drawable: Drawable?) { super.setImageDrawable(drawable); reset() }
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) { super.onSizeChanged(width, height, oldWidth, oldHeight); reset() }

    fun reset() {
        val picture = drawable ?: return
        if (width == 0 || picture.intrinsicWidth <= 0) return
        zoom = 1f
        fit = minOf(width / picture.intrinsicWidth.toFloat(), height / picture.intrinsicHeight.toFloat())
        placement.setScale(fit, fit)
        keepInside()
    }

    private fun shown() = RectF(0f, 0f, drawable?.intrinsicWidth?.toFloat() ?: 0f, drawable?.intrinsicHeight?.toFloat() ?: 0f).also(placement::mapRect)

    private fun zoomTo(wanted: Float, x: Float, y: Float) {
        val next = wanted.coerceIn(1f, MOST_ZOOM)
        placement.postScale(next / zoom, next / zoom, x, y)
        zoom = next
        keepInside()
    }

    private fun keepInside() {
        val at = shown()
        fun shift(start: Float, end: Float, room: Float) = when {
            end - start <= room -> (room - end - start) / 2
            start > 0 -> -start
            end < room -> room - end
            else -> 0f
        }
        placement.postTranslate(shift(at.left, at.right, width.toFloat()), shift(at.top, at.bottom, height.toFloat()))
        imageMatrix = placement
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_DOWN && zoom > 1.01f) parent.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    private companion object { const val DOUBLE_TAP_ZOOM = 2.6f; const val MOST_ZOOM = 8f }
}
