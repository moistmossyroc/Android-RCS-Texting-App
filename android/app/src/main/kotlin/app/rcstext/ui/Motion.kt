package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.recyclerview.widget.RecyclerView

private const val SLIDE_MS = 240L

/** The newest [count] rows come up from below and push the others along. Call it before they are drawn for the first time. */
fun RecyclerView.slideInNewest(count: Int, rows: MessageAdapter) {
    if (count == 0) return
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            val shown = (0 until childCount).map(::getChildAt)
            val fresh = shown.filter { getChildAdapterPosition(it) >= rows.itemCount - count }
            val distance = fresh.sumOf { it.height }.toFloat()
            shown.forEach { row ->
                row.translationY = distance
                row.animate().translationY(0f).setDuration(SLIDE_MS).setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
            fresh.forEach { row ->
                val body = rows.bodyOf(row) ?: return@forEach
                body.pivotX = if (rows.messageAt(row)?.isIncoming == true) 0f else body.width.toFloat()
                body.pivotY = body.height.toFloat()
                body.scaleX = 0.8f
                body.scaleY = 0.8f
                body.animate().scaleX(1f).scaleY(1f).setDuration(SLIDE_MS + 80).setInterpolator(OvershootInterpolator(1.4f)).start()
            }
            return true
        }
    })
}

/** Two fingers on a chat change the size of its text. [onDone] once they are lifted. */
class PinchToResize(context: Context, private val size: () -> Int, private val onSize: (Int) -> Unit, private val onDone: () -> Unit) : RecyclerView.SimpleOnItemTouchListener() {
    private var exact = 0f
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { exact = size().toFloat(); return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            exact = (exact * detector.scaleFactor).coerceIn(SMALLEST, LARGEST)
            val wanted = Math.round(exact)
            if (wanted != size()) onSize(wanted)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        return event.pointerCount > 1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(list: RecyclerView, event: MotionEvent) {
        pinch.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) onDone()
    }

    private companion object { const val SMALLEST = 10f; const val LARGEST = 32f }
}
