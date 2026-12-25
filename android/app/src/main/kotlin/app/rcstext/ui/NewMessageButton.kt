package app.rcstext.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/** Hides [button] while [list] scrolls. A swipe that starts on the button scrolls the list instead of pressing it. */
@SuppressLint("ClickableViewAccessibility")
fun keepOutOfTheWay(button: View, list: RecyclerView) {
    list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(view: RecyclerView, state: Int) {
            val size = if (state == RecyclerView.SCROLL_STATE_IDLE) 1f else 0f
            button.animate().scaleX(size).scaleY(size).setDuration(120).start()
        }
    })
    val slop = ViewConfiguration.get(button.context).scaledTouchSlop
    var start: MotionEvent? = null
    var isSwiping = false
    fun passToList(event: MotionEvent) {
        val origin = IntArray(2).also(list::getLocationOnScreen)
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX - origin[0], event.rawY - origin[1])
        list.dispatchTouchEvent(copy)
        copy.recycle()
    }
    button.setOnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { start?.recycle(); start = MotionEvent.obtain(event); isSwiping = false }
            MotionEvent.ACTION_MOVE -> {
                val first = start
                if (!isSwiping && first != null && abs(event.rawY - first.rawY) > slop) {
                    isSwiping = true
                    button.isPressed = false
                    passToList(first)
                }
            }
        }
        if (isSwiping) passToList(event)
        isSwiping
    }
}
