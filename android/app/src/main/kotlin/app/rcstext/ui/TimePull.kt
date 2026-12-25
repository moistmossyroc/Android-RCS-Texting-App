package app.rcstext.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.app
import app.rcstext.model.Message
import app.rcstext.utils.mixColors
import app.rcstext.utils.receivedTime
import app.rcstext.utils.sentEarlierLines
import kotlin.math.abs

/**
 * Pull the chat to the left to see when every message came, like in Textra. A message that was on its way for longer
 * also shows when it was sent. Letting go puts everything back.
 */
class TimePull(private val context: Context, private val palette: Palette, private val rows: MessageAdapter, private val isAllowed: () -> Boolean) :
    RecyclerView.ItemDecoration(), RecyclerView.OnItemTouchListener {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val room = context.dp(ROOM_DP).toFloat()
    private val main = text(13, mixColors(palette.dimText, palette.text, 0.6f))
    private val small = text(10, palette.dimText)
    private var list: RecyclerView? = null
    private var pulled = 0f // how far, 0 to room
    private var startX = 0f
    private var startY = 0f
    private var isUndecided = false
    private var animation: ValueAnimator? = null

    private fun text(sizeSp: Int, textColor: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = sizeSp * context.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.RIGHT
        typeface = context.app.settings.typeface()
    }

    fun attachTo(recycler: RecyclerView) {
        list = recycler
        recycler.addItemDecoration(this)
        recycler.addOnItemTouchListener(this)
        recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) = place(view)
            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
    }

    /** Only the user's own bubbles are in the way of the times. */
    private fun place(row: View) {
        val body = rows.bodyOf(row) ?: return
        body.translationX = if (rows.messageAt(row)?.let { !it.isIncoming && !it.isSystem } == true) -pulled else 0f
    }

    private fun pullTo(distance: Float) {
        val recycler = list ?: return
        pulled = distance.coerceIn(0f, room)
        for (index in 0 until recycler.childCount) place(recycler.getChildAt(index))
        recycler.invalidate()
    }

    override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                isUndecided = isAllowed() && list.scrollState == RecyclerView.SCROLL_STATE_IDLE
            }
            MotionEvent.ACTION_MOVE -> if (isUndecided) {
                val x = startX - event.x
                if (abs(event.y - startY) > slop) isUndecided = false
                else if (x > slop) {
                    isUndecided = false
                    startX = event.x
                    animation?.cancel()
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(list: RecyclerView, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> pullTo(startX - event.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> letGo()
        }
    }

    private fun letGo() {
        animation = ValueAnimator.ofFloat(pulled, 0f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { pullTo(it.animatedValue as Float) }
            start()
        }
    }

    override fun onRequestDisallowInterceptTouchEvent(isDisallowed: Boolean) = Unit

    override fun onDrawOver(canvas: Canvas, list: RecyclerView, state: RecyclerView.State) {
        if (pulled == 0f) return
        val alpha = (pulled / room * 255).toInt()
        main.alpha = alpha
        small.alpha = alpha
        // Comes in from the edge along with the finger.
        val x = list.width - context.dp(8) + (room - pulled) / 2
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index)
            val message = rows.messageAt(row)?.takeIf { !it.isSystem } ?: continue
            val body = rows.bodyOf(row) ?: continue
            drawTimes(canvas, message, x, row.top + (body.parent as View).top + body.top + body.height / 2f)
        }
    }

    private fun drawTimes(canvas: Canvas, message: Message, x: Float, middle: Float) {
        val lines = listOf(receivedTime(message.sentAt) to main) +
            if (message.sentEarlierAt == 0L) emptyList() else sentEarlierLines(message.sentEarlierAt, message.sentAt).map { it to small }
        var y = middle - lines.sumOf { (_, paint) -> paint.fontSpacing.toDouble() }.toFloat() / 2
        lines.forEach { (line, paint) ->
            canvas.drawText(line, x, y - paint.ascent(), paint)
            y += paint.fontSpacing
        }
    }

    private companion object { const val ROOM_DP = 72 }
}
