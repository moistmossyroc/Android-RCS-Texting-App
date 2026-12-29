package app.rcstext.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.rcstext.app
import app.rcstext.utils.readableTextColor

/** [textColor] 0 means "whatever reads best on [color]". */
data class ColorPick(val color: Int, val textColor: Int = 0) {
    val shownTextColor: Int get() = if (textColor != 0) textColor else readableTextColor(color)
}

class ColorTab(val name: String, val pick: ColorPick, val hasTextColor: Boolean = false)

/** Swipe through colors with a live preview above. [onDone] gets one entry per tab, null where nothing was changed. */
class ColorDialog(
    private val activity: Activity, private val title: String, private val tabs: List<ColorTab>,
    private val preview: (List<ColorPick>) -> View, private val onReset: (() -> Unit)?, private val onDone: (List<ColorPick?>) -> Unit,
) {
    private val palette = activity.currentPalette()
    private val picks = tabs.map { it.pick }.toMutableList()
    private var open = 0
    private val previewFrame = FrameLayout(activity)
    private val tabViews = ArrayList<Pair<TextView, View>>()
    private val textDots = ArrayList<TextView>()
    private val carousel = ColorCarousel(activity, ColorShades.ALL, ColorShades.nearest(picks[0].color)) { index ->
        change(picks[open].copy(color = ColorShades.ALL[index]))
    }
    private val textSection = activity.column()

    fun show() = with(activity) {
        val content = column().apply {
            if (tabs.size > 1) addView(tabRow())
            addView(previewFrame.apply { setPadding(dp(16), dp(20), dp(16), dp(12)) })
            addView(label(if (tabs.any { it.hasTextColor }) "Bubble Color" else "Color", 16, palette.text).apply { setPadding(dp(20), 0, dp(20), 0) })
            addView(carousel, LinearLayout.LayoutParams(MATCH, dp(84)))
            addView(textSection)
        }
        textSection.addView(label("Text Color", 16, palette.text).apply { setPadding(dp(20), dp(8), dp(20), dp(8)) })
        textSection.addView(row().apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
            isBaselineAligned = false // the tick would push its dot out of line
            ColorShades.TEXT.forEach { color ->
                val dot = label("", 20, palette.highlight).apply {
                    gravity = Gravity.CENTER
                    background = ovalShape(color).apply { setStroke(dp(1), 0x66808080) }
                    contentDescription = "Text color"
                    setOnClickListener { change(picks[open].copy(textColor = color)) }
                }
                textDots += dot
                addView(dot, LinearLayout.LayoutParams(dp(42), dp(42)).apply { setMargins(dp(7), 0, dp(7), 0) })
            }
        })
        openTab(0)
        showDialog(this@ColorDialog.title, content, onReset) { onDone(picks.mapIndexed { index, pick -> pick.takeIf { it != tabs[index].pick } }) }
        Unit
    }

    private fun tabRow() = with(activity) {
        row().apply {
            tabs.forEachIndexed { index, tab ->
                val name = label(tab.name.uppercase(), 15, palette.text).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12)) }
                val line = View(context)
                tabViews += name to line
                addView(column().apply {
                    addView(name, LinearLayout.LayoutParams(MATCH, WRAP))
                    addView(line, LinearLayout.LayoutParams(MATCH, dp(2)))
                    setOnClickListener { openTab(index) }
                }, stretch())
            }
        }
    }

    private fun openTab(index: Int) {
        open = index
        tabViews.forEachIndexed { tab, (name, line) ->
            name.setTextColor(if (tab == index) palette.text else palette.dimText)
            line.setBackgroundColor(if (tab == index) palette.text else 0x44808080)
        }
        carousel.show(ColorShades.nearest(picks[index].color))
        textSection.visibility = if (tabs[index].hasTextColor) View.VISIBLE else View.GONE
        refresh()
    }

    private fun change(pick: ColorPick) {
        picks[open] = pick
        refresh()
    }

    private fun refresh() {
        previewFrame.removeAllViews()
        previewFrame.addView(preview(picks), FrameLayout.LayoutParams(MATCH, WRAP))
        val chosen = ColorShades.nearest(picks[open].shownTextColor, ColorShades.TEXT)
        textDots.forEachIndexed { index, dot -> dot.text = if (index == chosen) "\u2713" else "" }
    }
}

/** Received and sent bubbles, as they will look in a chat. */
fun Activity.showBubbleColorDialog(current: BubbleColors, onReset: () -> Unit, save: (isIncoming: Boolean, pick: ColorPick) -> Unit) {
    val tabs = listOf(
        ColorTab("Received", ColorPick(current.received, current.receivedText), hasTextColor = true),
        ColorTab("Sent", ColorPick(current.sent, current.sentText), hasTextColor = true),
    )
    ColorDialog(this, "Bubble Colors", tabs, { (received, sent) ->
        val colors = BubbleColors(received.color, sent.color, received.shownTextColor, sent.shownTextColor)
        val shape = app.settings.bubbleShape
        column().apply {
            addView(previewBubble("Make me beautiful", 17, colors, shape, true), LinearLayout.LayoutParams(WRAP, WRAP))
            addView(previewBubble("Me too!", 17, colors, shape, false), LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END; topMargin = dp(8) })
        }
    }, { onReset(); recreate() }) { picks ->
        picks.forEachIndexed { index, pick -> pick?.let { save(index == 0, it) } }
        recreate()
    }.show()
}

/** A small copy of a settings page in the colors being chosen. */
fun Activity.themePreview(accent: Int, highlight: Int): View = column().apply {
    val palette = currentPalette()
    background = roundedShape(palette.background, dp(6).toFloat()).apply { setStroke(dp(1), 0x66808080) }
    setPadding(dp(1), dp(1), dp(1), dp(10))
    addView(label("Messages", 17, readableTextColor(accent)).apply { background = barBackground(accent, palette.background); setPadding(dp(14), dp(10), dp(14), dp(10)) }, LinearLayout.LayoutParams(MATCH, WRAP))
    addView(label("General", 14, highlight).apply { setPadding(dp(14), dp(10), dp(14), dp(4)) })
    addView(label("This is how it looks", 15, palette.text).apply { setPadding(dp(14), 0, dp(14), 0) })
}
