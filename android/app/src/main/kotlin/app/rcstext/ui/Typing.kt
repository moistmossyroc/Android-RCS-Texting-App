package app.rcstext.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

/** Turns key presses into "is typing" and "stopped typing", without reporting every key. */
class TypingReporter(private val report: (isTyping: Boolean) -> Unit) {
    private val timer = Handler(Looper.getMainLooper())
    private var reportedAt = 0L

    fun onTyped(isEmpty: Boolean) {
        if (isEmpty) return stop()
        val now = SystemClock.elapsedRealtime()
        if (now - reportedAt > REPEAT_MS) { reportedAt = now; report(true) }
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed(::stop, PAUSE_MS)
    }

    fun stop() {
        timer.removeCallbacksAndMessages(null)
        if (reportedAt == 0L) return
        reportedAt = 0
        report(false)
    }

    private companion object { const val REPEAT_MS = 8_000L; const val PAUSE_MS = 6_000L }
}

/** Three dots that bob up and down in a bubble: someone is typing. */
class TypingDots(context: Context, bubbleColor: Int, dotColor: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }

    init {
        background = roundedShape(bubbleColor, context.dp(14).toFloat())
        contentDescription = "Typing"
    }

    override fun onDraw(canvas: Canvas) {
        val radius = height * 0.11f
        repeat(3) { index ->
            val wave = sin((SystemClock.uptimeMillis() % CYCLE_MS) / CYCLE_MS.toFloat() * 2 * PI - index * 0.9).toFloat()
            paint.alpha = (150 + 105 * wave.coerceAtLeast(0f)).toInt()
            canvas.drawCircle(width / 2f + (index - 1) * radius * 3.4f, height / 2f - radius * wave, radius, paint)
        }
        if (isShown) postInvalidateOnAnimation()
    }

    private companion object { const val CYCLE_MS = 1_100L }
}
