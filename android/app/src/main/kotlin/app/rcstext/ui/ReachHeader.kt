package app.rcstext.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** A tall title above the first chat, so the list starts within reach of a thumb. It scrolls away with the list. */
class ReachHeader(private val palette: Palette, private val title: CharSequence, private val smallTitle: View, private val onUnread: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var unreadCount = 0
    private var syncText = ""
    private var unreadView: TextView? = null
    private var syncView: TextView? = null

    fun show(unreadCount: Int, syncText: String) {
        this.unreadCount = unreadCount
        this.syncText = syncText
        draw()
    }

    /** Looks like a button only while there is something to open. */
    private fun draw() {
        syncView?.text = syncText
        unreadView?.apply {
            text = if (unreadCount == 0) "All caught up" else "$unreadCount unread"
            isClickable = unreadCount > 0
            background = if (unreadCount == 0) null else roundedShape(palette.onAccent and 0xFFFFFF or 0x30000000, context.dp(18).toFloat())
        }
    }

    override fun getItemCount() = 1
    override fun getItemViewType(position: Int) = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = with(parent.context) {
        val view = column().apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, (resources.displayMetrics.heightPixels * SHARE_OF_SCREEN).toInt())
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), dp(40))
            val span = parent.findSpan()
            if (barsFade && span != null) joinBar(span, palette) else background = fadingGradient(palette.accent, palette.background, SOLID_SHARE)
            addView(label(title, 38, palette.onAccent), LinearLayout.LayoutParams(WRAP, WRAP))
            unreadView = label("", 16, palette.onAccent).apply {
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(7), dp(18), dp(7))
                setOnClickListener { onUnread() }
            }
            addView(unreadView, LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(0, dp(6), 0, dp(4)) })
            syncView = label("", 14, palette.onAccent).apply { gravity = Gravity.CENTER }
            addView(syncView, LinearLayout.LayoutParams(WRAP, WRAP))
            draw()
        }
        object : RecyclerView.ViewHolder(view) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = draw()

    fun attachTo(list: RecyclerView) {
        smallTitle.alpha = 0f
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = fade(view)

            /** Never stays half open. */
            override fun onScrollStateChanged(view: RecyclerView, state: Int) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return
                val header = headerIn(view) ?: return
                val top = header.top - view.paddingTop
                if (top == 0 || top + header.height <= 0) return
                view.smoothScrollBy(0, if (-top < header.height / 2) top else top + header.height)
            }
        })
    }

    private fun headerIn(list: RecyclerView): View? = (list.layoutManager as LinearLayoutManager).findViewByPosition(0)

    private fun fade(list: RecyclerView) {
        val shown = headerIn(list)?.let { ((it.bottom - list.paddingTop).toFloat() / it.height).coerceIn(0f, 1f) } ?: 0f
        smallTitle.alpha = ((0.45f - shown) / 0.3f).coerceIn(0f, 1f)
        (headerIn(list) as? ViewGroup)?.let { header -> for (index in 0 until header.childCount) header.getChildAt(index).alpha = ((shown - 0.4f) / 0.5f).coerceIn(0f, 1f) }
    }

    private companion object { const val SHARE_OF_SCREEN = 0.3f; const val SOLID_SHARE = 0.6f }
}
