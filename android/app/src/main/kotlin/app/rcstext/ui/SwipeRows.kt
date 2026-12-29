package app.rcstext.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.swipeRestingPlace
import kotlin.math.abs

/** Stored by position, so new ones go at the end. */
enum class SwipeAction(val label: String, val icon: Int, val color: Int) {
    NOTHING("Nothing", 0, 0), READ("Mark as Read", R.drawable.ic_mark_read, 0xFF1976D2.toInt()), PIN("Pin or Unpin", R.drawable.ic_pin, 0xFF00897B.toInt()),
    MUTE("Mute or Unmute", R.drawable.ic_mute, 0xFF6D4C41.toInt()), CALL("Call", R.drawable.ic_call, 0xFF388E3C.toInt()), DELETE("Delete", R.drawable.ic_delete, 0xFFD32F2F.toInt())
}

/** What the list does with a chat that is pulled aside. Positions are those of the chats, without a header. */
interface SwipeTarget {
    fun isSwipeAllowed(): Boolean
    fun onSwipeButton(position: Int, action: SwipeAction)
    fun countMessages(position: Int, deliver: (Int) -> Unit)
    /** [row] is the one that is or was open. */
    fun onSwipeOpen(row: View, isOpen: Boolean, isLeft: Boolean)
}

/**
 * Pulls a chat aside and leaves it open next to a button. Nothing happens until that button is tapped. Tapping the row,
 * pushing it back or touching anything else closes it.
 */
class SwipeRows(
    private val rows: RecyclerView.Adapter<*>, private val settings: AppSettings, private val palette: Palette, private val target: SwipeTarget,
) : RecyclerView.ItemDecoration(), RecyclerView.OnItemTouchListener {
    private enum class Touch { IGNORED, UNDECIDED, ON_OPEN_ROW, PULLING }

    private lateinit var list: RecyclerView
    private val fill = Paint()
    private val line = Paint()
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private var slop = 0
    private var buttonWidth = 0f

    private var row: View? = null // open, or being pulled
    private var isClosing = false
    private var countText = ""
    private var touch = Touch.IGNORED
    private var candidate: View? = null
    private var startX = 0f
    private var startY = 0f
    private var startOffset = 0f
    private var speed: VelocityTracker? = null
    private var animation: ObjectAnimator? = null

    fun attachTo(recycler: RecyclerView) {
        list = recycler
        slop = ViewConfiguration.get(list.context).scaledTouchSlop
        buttonWidth = list.context.dp(BUTTON_DP).toFloat()
        line.strokeWidth = 1f
        text.textSize = list.context.dp(14).toFloat()
        list.addItemDecoration(this)
        list.addOnItemTouchListener(this)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) { if (dy != 0) close() }
        })
        // A row's view can stand for another chat after a change.
        rows.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = closeAtOnce()
            override fun onItemRangeChanged(start: Int, count: Int) = closeAtOnce()
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) = closeAtOnce()
            override fun onItemRangeInserted(start: Int, count: Int) = closeAtOnce()
            override fun onItemRangeRemoved(start: Int, count: Int) = closeAtOnce()
            override fun onItemRangeMoved(from: Int, to: Int, count: Int) = closeAtOnce()
        })
        list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) = Unit
            override fun onChildViewDetachedFromWindow(view: View) { if (view === row) closeAtOnce() }
        })
    }

    // ---- touching

    override fun onInterceptTouchEvent(list: RecyclerView, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                touch = Touch.IGNORED
                if (!target.isSwipeAllowed()) return false
                val under = rowAt(event.y)
                if (under != null && under === row && under.translationX != 0f) {
                    touch = Touch.ON_OPEN_ROW
                    startPull(under, event)
                    return true
                }
                close()
                if (under == null || list.scrollState != RecyclerView.SCROLL_STATE_IDLE) return false
                candidate = under
                touch = Touch.UNDECIDED
            }
            MotionEvent.ACTION_MOVE -> if (touch == Touch.UNDECIDED) {
                val x = event.x - startX
                val y = event.y - startY
                if (abs(y) > slop) touch = Touch.IGNORED
                else if (abs(x) > slop && actionFor(x) != SwipeAction.NOTHING) {
                    val pulled = candidate ?: return false
                    startX = event.x
                    touch = Touch.PULLING
                    startPull(pulled, event)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touch = Touch.IGNORED
        }
        return false
    }

    override fun onTouchEvent(list: RecyclerView, event: MotionEvent) {
        val pulled = row ?: return
        speed?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (touch == Touch.ON_OPEN_ROW && abs(event.x - startX) > slop) touch = Touch.PULLING
                if (touch != Touch.PULLING) return
                val wanted = startOffset + event.x - startX
                // Pushing an open row back closes it, without going on to the other side.
                val offset = if (startOffset > 0) wanted.coerceAtLeast(0f) else if (startOffset < 0) wanted.coerceAtMost(0f) else wanted
                moveTo(pulled, if (actionFor(offset) == SwipeAction.NOTHING) 0f else offset)
            }
            MotionEvent.ACTION_UP -> {
                val isOnButton = if (startOffset > 0) event.x < startOffset else event.x > pulled.width + startOffset
                if (touch == Touch.PULLING) letGo(pulled) else if (isOnButton && abs(event.y - startY) <= slop) press(pulled) else close()
                endTouch()
            }
            MotionEvent.ACTION_CANCEL -> { close(); endTouch() }
        }
    }

    override fun onRequestDisallowInterceptTouchEvent(isDisallowed: Boolean) = Unit

    private fun startPull(pulled: View, event: MotionEvent) {
        if (row !== pulled) {
            putBack() // another one that is still on its way
            row = pulled
            countText = ""
            positionOf(pulled)?.let { position -> target.countMessages(position) { count ->
                if (row === pulled) { countText = if (count == 1) "1 message" else "%,d messages".format(count); list.invalidate() }
            } }
        }
        animation?.cancel()
        isClosing = false
        startOffset = pulled.translationX
        speed?.recycle()
        speed = VelocityTracker.obtain().apply { addMovement(event) }
    }

    private fun endTouch() {
        touch = Touch.IGNORED
        candidate = null
        speed?.recycle()
        speed = null
    }

    private fun letGo(pulled: View) {
        val velocity = speed?.run { computeCurrentVelocity(1000); xVelocity } ?: 0f
        val rest = swipeRestingPlace(pulled.translationX, velocity, buttonWidth)
        if (rest == 0f) return close()
        target.onSwipeOpen(pulled, isOpen = true, isLeft = rest < 0)
        slide(pulled, rest)
    }

    private fun press(pulled: View) {
        val action = actionFor(startOffset)
        val position = positionOf(pulled)
        close()
        if (position != null) target.onSwipeButton(position, action)
    }

    private fun actionFor(offset: Float) = if (offset > 0) settings.swipeRight else if (offset < 0) settings.swipeLeft else SwipeAction.NOTHING

    /** By height only: an open row leaves the place under its button. */
    private fun rowAt(y: Float): View? = (0 until list.childCount).map(list::getChildAt)
        .firstOrNull { y >= it.top && y < it.bottom && list.getChildViewHolder(it).bindingAdapter === rows }

    private fun positionOf(view: View): Int? = list.getChildViewHolder(view).bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }

    // ---- moving

    private fun moveTo(view: View, offset: Float) {
        view.translationX = offset
        list.invalidate()
    }

    private fun slide(view: View, rest: Float) {
        animation?.cancel()
        isClosing = rest == 0f
        animation = ObjectAnimator.ofFloat(view, View.TRANSLATION_X, view.translationX, rest).apply {
            duration = SLIDE_MS
            interpolator = if (rest == 0f) DecelerateInterpolator() else OvershootInterpolator(0.9f)
            addUpdateListener { list.invalidate() }
            if (rest == 0f) addListener(object : AnimatorListenerAdapter() {
                private var isCancelled = false
                override fun onAnimationCancel(animator: Animator) { isCancelled = true }
                override fun onAnimationEnd(animator: Animator) { if (!isCancelled && row === view) row = null }
            })
            start()
        }
    }

    fun close() {
        val open = row ?: return
        if (isClosing) return
        target.onSwipeOpen(open, isOpen = false, isLeft = false)
        slide(open, 0f)
    }

    private fun closeAtOnce() {
        if (row == null) return
        if (touch == Touch.PULLING || touch == Touch.ON_OPEN_ROW) touch = Touch.IGNORED
        putBack()
    }

    private fun putBack() {
        val open = row ?: return
        animation?.cancel()
        row = null
        isClosing = false
        moveTo(open, 0f)
        target.onSwipeOpen(open, isOpen = false, isLeft = false)
    }

    // ---- drawing, behind the rows

    override fun onDraw(canvas: Canvas, list: RecyclerView, state: RecyclerView.State) {
        val view = row ?: return
        val offset = view.translationX
        val action = actionFor(offset)
        if (action.icon == 0) return
        if (palette.tiles != null) return drawBehindTile(canvas, view, action)
        val top = view.top.toFloat()
        val bottom = view.bottom.toFloat()
        val start = if (offset > 0) view.left.toFloat() else view.right + offset
        val end = if (offset > 0) view.left + offset else view.right.toFloat()
        canvas.save()
        canvas.clipRect(start, top, end, bottom)
        fill.color = action.color
        canvas.drawRect(start, top, end, bottom, fill)
        drawButton(canvas, view, action)
        canvas.restore()
        line.color = palette.text
        line.alpha = minOf(LINE_ALPHA, abs(offset).toInt())
        canvas.drawLine(view.left.toFloat(), top, view.right.toFloat(), top, line)
        canvas.drawLine(view.left.toFloat(), bottom - 1, view.right.toFloat(), bottom - 1, line)
    }

    /** The whole place of the tile, which covers what isn't pulled free yet. */
    private fun drawBehindTile(canvas: Canvas, view: View, action: SwipeAction) {
        val radius = list.context.dp(TILE_RADIUS_DP).toFloat()
        fill.color = action.color
        fill.isAntiAlias = true
        canvas.save()
        // Never past the far side of the tile, where its own round corners would let the color through.
        val middle = view.width / 2f
        if (view.translationX > 0) canvas.clipRect(view.left.toFloat(), view.top.toFloat(), view.left + view.translationX + middle, view.bottom.toFloat())
        else canvas.clipRect(view.right + view.translationX - middle, view.top.toFloat(), view.right.toFloat(), view.bottom.toFloat())
        canvas.drawRoundRect(view.left.toFloat(), view.top.toFloat(), view.right.toFloat(), view.bottom.toFloat(), radius, radius, fill)
        drawButton(canvas, view, action)
        canvas.restore()
    }

    private fun drawButton(canvas: Canvas, view: View, action: SwipeAction) {
        val offset = view.translationX
        val size = list.context.dp(26)
        val center = (if (offset > 0) view.left + buttonWidth / 2 else view.right - buttonWidth / 2).toInt()
        val middle = (view.top + view.bottom) / 2
        list.context.getDrawable(action.icon)?.mutate()?.apply {
            setTint(readableTextColor(action.color))
            setTintMode(PorterDuff.Mode.SRC_IN)
            setBounds(center - size / 2, middle - size / 2, center + size / 2, middle + size / 2)
            draw(canvas)
        }
        if (offset > 0) {
            text.color = readableTextColor(action.color)
            canvas.drawText(countText, view.left + buttonWidth, middle - (text.ascent() + text.descent()) / 2, text)
        }
    }

    private companion object { const val BUTTON_DP = 76; const val SLIDE_MS = 240L; const val LINE_ALPHA = 38 }
}
