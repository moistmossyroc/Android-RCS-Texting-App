package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Overlapping circles to swipe through. The one in the middle is the largest, and is the chosen color. */
@SuppressLint("ViewConstructor")
class ColorCarousel(context: Context, private val colors: IntArray, start: Int, private val onPicked: (Int) -> Unit) : View(context) {
    private var position = start.toFloat()
    private var picked = start
    private val scroller = OverScroller(context)
    private var isSettled = true
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val step = context.dp(40).toFloat()

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onScroll(first: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            moveTo(position + dx / step)
            return true
        }
        override fun onFling(first: MotionEvent?, event: MotionEvent, vx: Float, vy: Float): Boolean {
            isSettled = false
            scroller.fling((position * step).toInt(), 0, -vx.toInt(), 0, 0, ((colors.size - 1) * step).toInt(), 0, 0)
            postInvalidateOnAnimation()
            return true
        }
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            val center = position.roundToInt()
            val tapped = (center - REACH..center + REACH).filter { it in colors.indices }
                .filter { abs(event.x - centerOf(it)) <= radiusAt(abs(it - position)) }.minByOrNull { abs(it - position) }
            settleOn(tapped ?: center)
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        val isOver = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (isOver && scroller.isFinished) settleOn(position.roundToInt())
        return true
    }

    fun show(index: Int) {
        scroller.forceFinished(true)
        position = index.toFloat()
        picked = index
        invalidate()
    }

    private fun settleOn(index: Int) {
        isSettled = true
        val from = (position * step).toInt()
        scroller.startScroll(from, 0, (index * step).toInt() - from, 0, 200)
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            moveTo(scroller.currX / step)
            postInvalidateOnAnimation()
        } else if (!isSettled) settleOn(position.roundToInt())
    }

    private fun moveTo(target: Float) {
        position = target.coerceIn(0f, (colors.size - 1).toFloat())
        invalidate()
        val index = position.roundToInt()
        if (index != picked) { picked = index; onPicked(index) }
    }

    private fun centerOf(index: Int): Float {
        val away = index - position
        val distance = abs(away)
        return width / 2f + sign(away) * context.dp(if (distance <= 1) 52 else 26) * (if (distance <= 1) distance else distance + 1)
    }

    private fun radiusAt(distance: Float): Float =
        resources.displayMetrics.density * if (distance <= 1) 34 - 4 * distance else maxOf(22f, 30 - 3 * (distance - 1))

    override fun onDraw(canvas: Canvas) {
        val center = position.roundToInt()
        (center - REACH..center + REACH).filter { it in colors.indices }.sortedByDescending { abs(it - position) }.forEach { index ->
            val radius = radiusAt(abs(index - position))
            paint.style = Paint.Style.FILL
            paint.color = colors[index]
            canvas.drawCircle(centerOf(index), height / 2f, radius, paint)
            paint.style = Paint.Style.STROKE // so black on black can still be seen
            paint.color = 0x33808080
            canvas.drawCircle(centerOf(index), height / 2f, radius, paint)
        }
    }

    private companion object { const val REACH = 9 }
}
