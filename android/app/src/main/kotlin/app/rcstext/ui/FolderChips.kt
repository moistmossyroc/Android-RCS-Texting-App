package app.rcstext.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.utils.ChatFilter

fun LinearLayout.addChip(palette: Palette, name: String, isChosen: Boolean, onTap: () -> Unit): View = context.label(name, 14, if (isChosen) palette.onAccent else palette.text, singleLine = true).apply {
    gravity = Gravity.CENTER
    setPadding(dp(14), 0, dp(14), 0)
    background = roundedShape(if (isChosen) palette.accent else palette.surface, dp(17).toFloat())
    isSelected = isChosen
    setOnClickListener { onTap() }
}.also { addView(it, LinearLayout.LayoutParams(WRAP, dp(34)).apply { marginEnd = dp(8) }) }

private fun View.dp(value: Int) = context.dp(value)

/** One row above the chats to narrow the list down. */
class FolderChips(private val palette: Palette, private val onPick: (ChatFilter) -> Unit, private val onHold: (ChatFilter) -> Unit, private val onAdd: () -> Unit) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var chips: List<Pair<ChatFilter, Int>> = emptyList()
    private var chosen = ChatFilter.ALL
    private var row: LinearLayout? = null

    /** With how many chats each one has, 0 to leave the number out. */
    fun show(newChips: List<Pair<ChatFilter, Int>>, newChosen: ChatFilter) {
        if (chips == newChips && chosen == newChosen) return
        chips = newChips
        chosen = newChosen
        draw()
    }

    private fun draw() {
        val shown = row ?: return
        shown.removeAllViews()
        chips.forEach { (filter, count) ->
            val chip = chip(shown, filter.label + if (count > 0) "  $count" else "", filter == chosen) { onPick(filter) }
            chip.setOnLongClickListener { onHold(filter); true }
        }
        chip(shown, "+", isChosen = false, onAdd).contentDescription = "New folder"
    }

    private fun chip(into: LinearLayout, name: String, isChosen: Boolean, onTap: () -> Unit): View = into.addChip(palette, name, isChosen, onTap)

    override fun getItemCount() = 1
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = with(parent.context) {
        val scroller = HorizontalScrollView(this).apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(8), dp(8), dp(8))
            addView(row().also { row = it })
        }
        draw()
        object : RecyclerView.ViewHolder(scroller) {}
    }
}
