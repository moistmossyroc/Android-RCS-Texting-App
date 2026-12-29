package app.rcstext.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import app.rcstext.R
import app.rcstext.app

/** In the second theme color, like Textra's. The track stays visible when off. */
fun Switch.tint(palette: Palette) {
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    thumbTintList = ColorStateList(states, intArrayOf(palette.highlight, if (palette.isLight) 0xFFFAFAFA.toInt() else 0xFFBDBDBD.toInt()))
    trackTintList = ColorStateList(states, intArrayOf(palette.highlight and 0x00FFFFFF or 0x80000000.toInt(), 0x80808080.toInt()))
    trackTintMode = android.graphics.PorterDuff.Mode.SRC_IN
}

/** Builds a settings page the way Textra lays one out: colored section titles, the value on the right, the hint below. */
class SettingsPage(private val activity: Activity, private val pageTitle: String) {
    private val settings = activity.app.settings
    private val palette = settings.palette(activity.resources.configuration)
    private val rows = activity.column()
    /** Where rows go: straight onto the page, or onto the tile of their section. */
    private var group = rows
    private val byTitle = HashMap<String, View>()

    fun add(view: View) = group.addView(view, LinearLayout.LayoutParams(MATCH, WRAP))

    /** A round button on the lower edge of what was added last. It takes no room of its own. */
    fun addOnEdge(button: View) = with(activity) {
        val size = dp(EDGE_BUTTON_DP)
        button.elevation = dp(6).toFloat() // also puts it above the rows that follow, for drawing and for taps
        rows.clipChildren = false
        rows.addView(button, LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.END; topMargin = -size / 2; bottomMargin = -size / 2; marginEnd = dp(16) })
    }

    fun section(name: String, hasLine: Boolean = true) = with(activity) {
        if (rows.childCount > 0 && hasLine && palette.tiles == null) {
            rows.addView(View(this).apply { setBackgroundColor(palette.surface) }, LinearLayout.LayoutParams(MATCH, dp(1)).apply { topMargin = dp(8) })
        }
        rows.addView(label(name, 15, palette.highlight).apply { setPadding(dp(if (palette.tiles == null) 16 else 26), dp(16), dp(16), dp(8)) })
        startTile()
    }

    private fun startTile() = with(activity) {
        group = column().apply { background = groupTile(palette) ?: return; clipToOutline = true }
        rows.addView(group, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(10), 0, dp(10), dp(4)) })
    }

    /** Returns the hint's view, for hints that are filled in later. */
    fun row(title: String, value: String = "", summary: String = "", atEnd: View? = null, onHold: (() -> Unit)? = null, onClick: (() -> Unit)? = null): TextView = with(activity) {
        val hint = label(summary, 14, palette.dimText).apply { visibility = if (summary.isEmpty()) View.GONE else View.VISIBLE }
        if (group === rows) startTile() // rows without a title above them
        group.addView(row().apply {
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(column().apply { addView(label(title, 17, palette.text)); addView(hint) }, stretch())
            if (value.isNotEmpty()) addView(label(value, 17, palette.text).apply { setPadding(dp(16), 0, 0, 0) })
            atEnd?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(16) }) }
            if (onClick != null) {
                background = rippleRow(palette)
                setOnClickListener { onClick() }
            }
            if (onHold != null) setOnLongClickListener { onHold(); true }
            byTitle.putIfAbsent(title, this)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        hint
    }

    fun switch(title: String, isOn: Boolean, summary: String = "", save: (Boolean) -> Unit) {
        val toggle = Switch(activity).apply {
            isChecked = isOn
            isClickable = false // the whole row is the button
            tint(palette)
        }
        row(title, summary = summary, atEnd = toggle) { save(!isOn); activity.recreate() }
    }

    /** With [preview], the list shows what each option looks like. */
    fun <T> choice(
        title: String, options: List<T>, current: T, name: (T) -> String, summary: String = "", shortName: (T) -> String = name,
        preview: (T) -> View = { activity.label(name(it), 17, palette.text) }, save: (T) -> Unit,
    ) = row(title, shortName(current), summary) {
        activity.choosePreviewed(title, options, current, preview) { save(it); activity.recreate() }
    }

    fun themeColors(title: String, accent: Int, highlight: Int, onClick: () -> Unit) = row(title, atEnd = FrameLayout(activity).apply {
        addView(dot(accent, 28), FrameLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = activity.dp(6); bottomMargin = activity.dp(4) })
        addView(dot(highlight, 14), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END))
    }, onClick = onClick)

    /** [save] gets 0 for "back to the default". */
    fun color(title: String, current: Int, save: (Int) -> Unit) = row(title, atEnd = dot(current, 28)) {
        val tabs = listOf(ColorTab(title, ColorPick(current)))
        ColorDialog(activity, title, tabs, { activity.themePreview(it[0].color, palette.highlight) }, { save(0); activity.recreate() }) { picks ->
            picks[0]?.let { save(it.color); activity.recreate() }
        }.show()
    }

    fun bubbleColors(colors: BubbleColors, onClick: () -> Unit) = row("Bubble Colors", atEnd = bubbles(colors, "Hi!", "Yo"), onClick = onClick)

    fun bubbles(colors: BubbleColors, received: String, sent: String, shape: BubbleShape = settings.bubbleShape): View = activity.row().apply {
        addView(context.previewBubble(received, 16, colors, shape, isIncoming = true))
        addView(context.previewBubble(sent, 16, colors, shape, isIncoming = false))
    }

    /** [header] replaces the title, for pages with buttons up there. */
    fun show(header: View? = null) = with(activity) {
        val toolbar = header ?: pageToolbar(palette, pageTitle)
        rows.setPadding(0, 0, 0, dp(24))
        // The id lets Android keep the scroll position when a change redraws the page.
        val scroll = ScrollView(this).apply { id = R.id.settings_scroll; addView(rows) }
        setScreen(palette, toolbar, scroll)
        takeWantedSetting()?.let(byTitle::get)?.let { pointOut(it, scroll) }
    }

    /** For someone who came from the search: scrolls to the row and lights it up for a moment. */
    private fun pointOut(row: View, scroll: ScrollView) = scroll.post {
        val place = Rect().also { row.getDrawingRect(it); scroll.offsetDescendantRectToMyCoords(row, it) }
        scroll.scrollTo(0, (place.top - scroll.height / 3).coerceAtLeast(0))
        val light = ColorDrawable(palette.accent)
        row.foreground = light
        ValueAnimator.ofInt(0, 110, 0, 110, 0).apply {
            duration = 1_600
            addUpdateListener { light.alpha = it.animatedValue as Int }
            doAtEnd { row.foreground = null }
        }.start()
    }

    private fun ValueAnimator.doAtEnd(action: () -> Unit) = addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) = action() })

    private companion object { const val EDGE_BUTTON_DP = 56 }

    private fun dot(color: Int, sizeDp: Int) = ImageView(activity).apply {
        setImageDrawable(ovalShape(color).apply { setSize(activity.dp(sizeDp), activity.dp(sizeDp)) })
    }
}
