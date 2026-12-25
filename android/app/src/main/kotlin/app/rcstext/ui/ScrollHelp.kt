package app.rcstext.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.utils.dayName
import app.rcstext.utils.readableTextColor

/** Lies over the messages: the day at the top while scrolling, and a way back down once the newest are out of sight. */
class ScrollHelp(activity: Activity, palette: Palette, private val list: RecyclerView, private val messages: MessageAdapter, onDate: () -> Unit) {
    private val layout = list.layoutManager as LinearLayoutManager
    private var newCount = 0
    private val hideDate = Runnable { fade(date, false) }

    private val date: TextView = with(activity) {
        label("", 13, palette.text).apply {
            background = roundedShape(palette.surface, dp(14).toFloat()).apply { setStroke(dp(1), 0x66808080) }
            setPadding(dp(14), dp(5), dp(14), dp(6))
            elevation = dp(3).toFloat()
            visibility = View.GONE
            setOnClickListener { onDate() }
        }
    }
    private val zoom: TextView = with(activity) {
        label("", 20, palette.text).apply {
            background = roundedShape(palette.surface, dp(18).toFloat()).apply { setStroke(dp(1), 0x66808080) }
            setPadding(dp(18), dp(8), dp(18), dp(9))
            elevation = dp(4).toFloat()
            visibility = View.GONE
        }
    }
    private val hideZoom = Runnable { fade(zoom, false) }

    /** While the text size is being changed. */
    fun showZoom(percent: Int) {
        zoom.text = "$percent%"
        fade(zoom, true)
        list.removeCallbacks(hideZoom)
        list.postDelayed(hideZoom, ZOOM_STAYS_MS)
    }

    private val badge: TextView = with(activity) {
        label("", 11, readableTextColor(palette.highlight)).apply {
            gravity = Gravity.CENTER
            minWidth = dp(18)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = roundedShape(palette.highlight, dp(9).toFloat())
        }
    }
    private val down: FrameLayout = with(activity) {
        FrameLayout(this).apply {
            clipChildren = false
            visibility = View.GONE
            addView(iconButton(R.drawable.ic_expand, "Go to the newest message", palette.text, ::goDown).apply {
                background = ovalShape(palette.surface).apply { setStroke(dp(1), 0x66808080) }
                elevation = dp(4).toFloat()
            }, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
            addView(badge.apply { elevation = dp(5).toFloat() }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END))
        }
    }
    val view: FrameLayout = with(activity) {
        FrameLayout(this).apply {
            addView(list)
            addView(date, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
            addView(zoom, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            addView(down, FrameLayout.LayoutParams(dp(54), dp(54), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(8)) })
        }
    }

    init {
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0 && view.scrollState != RecyclerView.SCROLL_STATE_IDLE) showDate()
                showDown()
            }
            override fun onScrollStateChanged(view: RecyclerView, state: Int) {
                view.removeCallbacks(hideDate)
                if (state == RecyclerView.SCROLL_STATE_IDLE) view.postDelayed(hideDate, DATE_STAYS_MS)
            }
        })
    }

    private fun showDate() {
        val message = messages.currentList.getOrNull(layout.findFirstVisibleItemPosition()) ?: return
        date.text = dayName(message.sentAt, System.currentTimeMillis())
        fade(date, true)
    }

    /** They came in while the user was reading further up. */
    fun noteNew(count: Int) {
        newCount += count
        showDown()
    }

    private fun showDown() {
        if (!list.canScrollVertically(1)) newCount = 0
        val below = messages.itemCount - 1 - layout.findLastVisibleItemPosition()
        badge.text = if (newCount > 99) "99+" else "$newCount"
        badge.visibility = if (newCount > 0) View.VISIBLE else View.GONE
        fade(down, layout.findLastVisibleItemPosition() >= 0 && (below >= FAR_BELOW || newCount > 0))
    }

    /** From far away it jumps most of the distance: scrolling past years of messages would take forever. */
    private fun goDown() {
        val last = messages.itemCount - 1
        list.stopScroll()
        if (last - layout.findLastVisibleItemPosition() > SCROLLABLE) list.scrollToPosition(last - SCROLLABLE)
        list.post { list.smoothScrollToPosition(last) }
    }

    private fun fade(view: View, isShown: Boolean) {
        if (view.tag == isShown || view.tag == null && !isShown) return
        view.tag = isShown
        if (isShown) { if (view.visibility != View.VISIBLE) view.alpha = 0f; view.visibility = View.VISIBLE }
        view.animate().alpha(if (isShown) 1f else 0f).setDuration(140).withEndAction { if (view.tag == false) view.visibility = View.GONE }.start()
    }

    private companion object { const val DATE_STAYS_MS = 1200L; const val ZOOM_STAYS_MS = 700L; const val FAR_BELOW = 6; const val SCROLLABLE = 25 }
}
