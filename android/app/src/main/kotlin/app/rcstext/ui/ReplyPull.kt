package app.rcstext.ui

import android.content.Context
import android.graphics.Canvas
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.model.Message
import kotlin.math.abs

/** Pull a received message to the right and let go to answer that one. The other way shows the times, see [TimePull]. */
class ReplyPull(context: Context, palette: Palette, private val rows: MessageAdapter, private val canReply: (Message) -> Boolean, private val onReply: (Message) -> Unit) :
    RecyclerView.ItemDecoration(), RecyclerView.OnItemTouchListener {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val enough = context.dp(56).toFloat()
    private val iconSize = context.dp(24)
    private val icon = context.getDrawable(R.drawable.ic_reply)!!.mutate().apply { setTint(palette.text) }
    private var candidate: View? = null
    private var body: View? = null
    private var message: Message? = null
    private var startX = 0f
    private var startY = 0f
    private var isEnough = false

    fun attachTo(list: RecyclerView) {
        list.addItemDecoration(this)
        list.addOnItemTouchListener(this)
    }

    override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                candidate = if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE) list.findChildViewUnder(event.x, event.y) else null
            }
            MotionEvent.ACTION_POINTER_DOWN -> candidate = null // that is a pinch
            MotionEvent.ACTION_MOVE -> candidate?.let { row ->
                val x = event.x - startX
                if (abs(event.y - startY) > slop || x < -slop) candidate = null
                else if (x > slop) {
                    candidate = null
                    message = rows.messageAt(row)?.takeIf { it.isIncoming && canReply(it) } ?: return false
                    body = rows.bodyOf(row)?.also { it.animate().cancel() }
                    startX = event.x
                    isEnough = false
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(list: RecyclerView, event: MotionEvent) {
        val pulled = body ?: return
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val distance = (event.x - startX).coerceAtLeast(0f)
                pulled.translationX = if (distance < enough) distance else enough + (distance - enough) * 0.2f // it gets heavier
                if ((distance >= enough) != isEnough) {
                    isEnough = !isEnough
                    if (isEnough) list.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                list.invalidate()
            }
            MotionEvent.ACTION_UP -> letGo(list, isEnough)
            MotionEvent.ACTION_CANCEL -> letGo(list, false)
        }
    }

    private fun letGo(list: RecyclerView, isReply: Boolean) {
        val pulled = body ?: return
        val answered = message
        pulled.animate().translationX(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).setUpdateListener { list.invalidate() }
            .withEndAction { pulled.animate().setUpdateListener(null); if (body === pulled) body = null }.start()
        if (isReply && answered != null) onReply(answered)
    }

    override fun onRequestDisallowInterceptTouchEvent(isDisallowed: Boolean) = Unit

    override fun onDrawOver(canvas: Canvas, list: RecyclerView, state: RecyclerView.State) {
        val pulled = body?.takeIf { it.translationX > 0f } ?: return
        val row = list.findContainingItemView(pulled) ?: return
        val share = (pulled.translationX / enough).coerceAtMost(1f)
        val half = (iconSize / 2 * (0.6f + 0.4f * share)).toInt()
        val x = (pulled.translationX / 2).toInt()
        val y = (row.top + (pulled.parent as View).top + pulled.top + pulled.height / 2f).toInt()
        icon.setBounds(x - half, y - half, x + half, y + half)
        icon.alpha = if (isEnough) 255 else (share * 150).toInt()
        icon.draw(canvas)
    }
}
