package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.utils.LARGEST_TEXT_SP
import app.rcstext.utils.NORMAL_TEXT_SP
import app.rcstext.utils.SMALLEST_TEXT_SP
import app.rcstext.utils.fingersFor
import app.rcstext.utils.textSizeFor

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

/** Shows which row a jump was about. Call it after scrolling there. */
fun RecyclerView.pointOut(position: Int, rows: MessageAdapter) = postDelayed({
    val row = findViewHolderForAdapterPosition(position)?.itemView ?: return@postDelayed
    val body = rows.bodyOf(row) ?: return@postDelayed
    body.pivotX = if (rows.messageAt(row)?.isIncoming == true) 0f else body.width.toFloat()
    body.pivotY = body.height / 2f
    body.animate().scaleX(1.07f).scaleY(1.07f).setDuration(170).withEndAction {
        body.animate().scaleX(1f).scaleY(1f).setDuration(SLIDE_MS).setInterpolator(OvershootInterpolator(2f)).start()
    }.start()
}, 60)

/** Two fingers on a chat change the size of its text, with a notch at the normal size. [onDone] once they are lifted. */
class PinchToResize(context: Context, private val size: () -> Int, private val onSize: (Int) -> Unit, private val onDone: () -> Unit) : RecyclerView.SimpleOnItemTouchListener() {
    private var fingers = 0f
    private var list: RecyclerView? = null
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { fingers = fingersFor(size()); return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            fingers = (fingers * detector.scaleFactor).coerceIn(fingersFor(SMALLEST_TEXT_SP), fingersFor(LARGEST_TEXT_SP))
            val wanted = textSizeFor(fingers)
            if (wanted == size()) return true
            onSize(wanted)
            if (wanted == NORMAL_TEXT_SP) list?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
        this.list = list
        pinch.onTouchEvent(event)
        return event.pointerCount > 1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(list: RecyclerView, event: MotionEvent) {
        pinch.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) onDone()
    }
}
