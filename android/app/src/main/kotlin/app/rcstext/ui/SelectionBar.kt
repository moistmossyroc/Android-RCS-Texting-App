package app.rcstext.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.rcstext.R
import app.rcstext.utils.readableTextColor

class BarAction(val icon: Int, val description: String, val onClick: () -> Unit)

/** Covers [toolbar] while something is selected. Back, or the cross, ends the selection. */
class SelectionBar(private val activity: Activity, private val palette: Palette, toolbar: View, private val onClose: () -> Unit) {
    private val bar = activity.row().apply {
        background = barGradient(palette.highlight)
        isClickable = true // so taps don't reach the toolbar underneath
        visibility = View.GONE
    }
    private val backCallback = OnBackInvokedCallback { onClose() }

    val view: View = FrameLayout(activity).apply {
        addView(toolbar, ViewGroup.LayoutParams(MATCH, MATCH))
        addView(bar, ViewGroup.LayoutParams(MATCH, MATCH))
    }

    fun show(count: Int, onSelectAll: () -> Unit, actions: List<BarAction>) = with(activity) {
        val wasOpen = bar.visibility == View.VISIBLE
        val isOpen = count > 0
        if (isOpen && !wasOpen) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        if (!isOpen && wasOpen) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
        bar.visibility = if (isOpen) View.VISIBLE else View.GONE
        // The strip behind the clock takes the bar's color too.
        val screen = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val color = if (isOpen) palette.highlight else palette.accent
        if (screen is FrostedScreen) screen.barColor = color else screen?.background = barGradient(color)
        bar.removeAllViews()
        if (!isOpen) return@with
        val onBar = readableTextColor(palette.highlight)
        fun add(action: BarAction) = bar.addView(iconButton(action.icon, action.description, onBar, action.onClick), LinearLayout.LayoutParams(dp(42), MATCH))
        add(BarAction(R.drawable.ic_close, "Stop selecting", onClose))
        add(BarAction(R.drawable.ic_select_all, "Select all", onSelectAll))
        bar.addView(label("$count Selected", 18, onBar, singleLine = true).apply { setPadding(dp(8), 0, 0, 0) }, stretch())
        actions.forEach(::add)
    }
}

/** The tint behind a selected row. */
fun Palette.selectedColor(): Int = accent and 0x00FFFFFF or 0x40000000
