package app.rcstext.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import app.rcstext.R

private fun Activity.menuRow(item: BarAction, palette: Palette, onClick: () -> Unit): View = row().apply {
    minimumHeight = dp(52)
    setPadding(dp(18), 0, dp(24), 0)
    background = rippleRow(palette)
    if (item.icon != 0) addView(ImageView(context).apply {
        setImageResource(item.icon)
        imageTintList = ColorStateList.valueOf(palette.button)
    }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(18) })
    addView(label(item.description, 17, palette.text))
    setOnClickListener { onClick() }
}

/** The surface menus and dialogs share: a tile, or the screen's own color, with a thin edge. */
fun Activity.panelBackground(palette: Palette, radiusDp: Int) =
    roundedShape(palette.tiles?.tile ?: palette.background, dp(radiusDp).toFloat()).apply { setStroke(dp(1), palette.tiles?.edge ?: 0x66808080) }

/** The menu behind a \u22EE button. It grows out of the top right corner, where that button is. */
fun Activity.showMenu(items: List<BarAction>) {
    val palette = currentPalette()
    val popup = PopupWindow(this)
    val rows = column().apply {
        background = panelBackground(palette, 14)
        clipToOutline = true
        minimumWidth = dp(210)
        setPadding(0, dp(6), 0, dp(6))
    }
    items.forEachIndexed { index, item ->
        rows.addView(menuRow(item, palette) { popup.dismiss(); item.onClick() }.apply {
            alpha = 0f
            translationY = -dp(10).toFloat()
            animate().alpha(1f).translationY(0f).setStartDelay(40L + index * 28L).setDuration(170).setInterpolator(DecelerateInterpolator()).start()
        }, LinearLayout.LayoutParams(MATCH, WRAP))
    }
    val top = window.decorView.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
    popup.contentView = rows
    popup.setBackgroundDrawable(null)
    popup.elevation = dp(12).toFloat()
    popup.isFocusable = true
    popup.isOutsideTouchable = true
    popup.animationStyle = R.style.MenuMotion
    popup.inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
    popup.showAtLocation(window.decorView, Gravity.TOP or Gravity.END, dp(8), top + dp(4))
}

/** A short list of things to do with whatever [title] names. */
fun Activity.showActions(title: String, items: List<BarAction>) {
    val palette = currentPalette()
    lateinit var dialog: android.app.Dialog
    val rows = column()
    items.forEach { item -> rows.addView(menuRow(item, palette) { dialog.dismiss(); item.onClick() }, LinearLayout.LayoutParams(MATCH, WRAP)) }
    dialog = showDialog(title, rows)
}
