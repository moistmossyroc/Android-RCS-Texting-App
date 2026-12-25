package app.rcstext.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Names next to each other with a line under the open one. */
class TabRow(context: Context, private val palette: Palette, names: List<String>, private val onOpen: (Int) -> Unit) {
    private val tabs = ArrayList<Pair<TextView, View>>()
    var open = 0
        private set

    val view: LinearLayout = with(context) {
        row().apply {
            names.forEachIndexed { index, name ->
                val title = label(name.uppercase(), 14, palette.text).apply { gravity = Gravity.CENTER; setPadding(0, dp(13), 0, dp(12)) }
                val line = View(context)
                tabs += title to line
                addView(column().apply {
                    addView(title, LinearLayout.LayoutParams(MATCH, WRAP))
                    addView(line, LinearLayout.LayoutParams(MATCH, dp(2)))
                    setOnClickListener { show(index) }
                }, stretch())
            }
        }
    }

    fun show(index: Int) {
        open = index
        tabs.forEachIndexed { tab, (title, line) ->
            title.setTextColor(if (tab == index) palette.highlight else palette.dimText)
            line.setBackgroundColor(if (tab == index) palette.highlight else palette.surface)
        }
        onOpen(index)
    }
}
