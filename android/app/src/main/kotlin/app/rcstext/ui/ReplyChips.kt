package app.rcstext.ui

import android.app.Activity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import app.rcstext.app
import app.rcstext.data.suggestReplies
import app.rcstext.model.Message
import java.util.concurrent.Executors

/** Suggested answers above the text field. A tap only writes one there, sending stays with the user. */
class ReplyChips(private val activity: Activity, private val palette: Palette, private val onPicked: (String) -> Unit) {
    private val chips = activity.row().apply { setPadding(activity.dp(12), activity.dp(4), activity.dp(4), activity.dp(4)) }
    val view: View = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        addView(chips)
    }
    private var isWanted = false
    private var followed = ""

    /** Thinks again only when the newest message is another one. */
    fun follow(messages: List<Message>) {
        val newest = messages.lastOrNull()?.id.orEmpty()
        if (newest == followed) return
        followed = newest
        chips.removeAllViews()
        refresh()
        if (newest.isEmpty() || !activity.app.settings.suggestsReplies) return
        worker.execute {
            val found = suggestReplies(activity, messages)
            activity.runOnUiThread { if (!activity.isDestroyed && followed == newest) fill(found) }
        }
    }

    fun setWanted(isOn: Boolean) { isWanted = isOn; refresh() }

    private fun refresh() { view.visibility = if (isWanted && chips.childCount > 0) View.VISIBLE else View.GONE }

    private fun fill(texts: List<String>) = with(activity) {
        texts.forEach { text ->
            chips.addView(label(text, 15, palette.text).apply {
                background = roundedShape(palette.surface, dp(17).toFloat())
                foreground = rippleRow(palette)
                clipToOutline = true
                setPadding(dp(14), dp(7), dp(14), dp(7))
                contentDescription = "Write: $text"
                setOnClickListener { onPicked(text) }
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) })
        }
        refresh()
    }

    private companion object { val worker = Executors.newSingleThreadExecutor()!! }
}
