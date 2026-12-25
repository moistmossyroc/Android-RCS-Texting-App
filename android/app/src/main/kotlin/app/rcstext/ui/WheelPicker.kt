package app.rcstext.ui

import android.content.Context
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/** A list that turns like a wheel. Whatever stops in the middle is chosen. */
class WheelPicker(context: Context, private val palette: Palette, private val names: List<String>, start: Int, private val onChosen: (Int) -> Unit) : RecyclerView(context) {
    var chosen = start
        private set
    private val rowHeight = context.dp(ROW_DP)

    init {
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        overScrollMode = OVER_SCROLL_NEVER
        setPadding(0, rowHeight * (ROWS / 2), 0, rowHeight * (ROWS / 2))
        adapter = Names()
        LinearSnapHelper().attachToRecyclerView(this)
        addOnScrollListener(object : OnScrollListener() { override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = shape() })
        (layoutManager as LinearLayoutManager).scrollToPositionWithOffset(start, 0)
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> shape() }
    }

    /** Fades and shrinks rows away from the middle, and notes which one is there. */
    private fun shape() {
        var nearest: Pair<Float, Int>? = null
        for (index in 0 until childCount) {
            val row = getChildAt(index)
            val away = abs((row.top + row.bottom) / 2f - height / 2f) / rowHeight
            row.alpha = (1f - away * 0.38f).coerceIn(0.12f, 1f)
            row.scaleX = (1f - away * 0.1f).coerceAtLeast(0.7f)
            row.scaleY = row.scaleX
            if (nearest == null || away < nearest.first) nearest = away to getChildAdapterPosition(row)
        }
        val position = nearest?.second ?: return
        if (position == NO_POSITION || position == chosen) return
        chosen = position
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onChosen(position)
    }

    private inner class Names : Adapter<Names.Row>() {
        inner class Row(val name: TextView) : ViewHolder(name)
        override fun getItemCount() = names.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Row(context.label("", 19, palette.text, singleLine = true).apply {
            gravity = Gravity.CENTER
            layoutParams = ViewGroup.LayoutParams(MATCH, rowHeight)
        }).also { row -> row.name.setOnClickListener { this@WheelPicker.smoothScrollBy(0, row.name.top + rowHeight / 2 - this@WheelPicker.height / 2) } }
        override fun onBindViewHolder(row: Row, position: Int) { row.name.text = names[position] }
    }

    companion object { const val ROW_DP = 44; const val ROWS = 5 }
}
