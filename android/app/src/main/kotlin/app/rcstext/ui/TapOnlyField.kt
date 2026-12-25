package app.rcstext.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.EditText
import kotlin.math.abs

/** While the keyboard is closed, only a real tap opens it. A swipe that crosses the field does nothing. */
@SuppressLint("ClickableViewAccessibility")
fun EditText.openKeyboardOnlyOnTap() {
    val slop = ViewConfiguration.get(context).scaledTouchSlop
    var startX = 0f
    var startY = 0f
    var isGuarded = false
    var isSwipe = false
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            startX = event.rawX
            startY = event.rawY
            isSwipe = false
            isGuarded = rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true
        } else if (isGuarded && !isSwipe && (abs(event.rawX - startX) > slop || abs(event.rawY - startY) > slop)) {
            isSwipe = true
            // Tells the field to forget the touch, or it would count as a tap when the finger lifts.
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            onTouchEvent(cancel)
            cancel.recycle()
        }
        isSwipe
    }
}
