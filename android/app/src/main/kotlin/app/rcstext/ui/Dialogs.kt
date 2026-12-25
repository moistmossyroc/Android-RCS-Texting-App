package app.rcstext.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import app.rcstext.R
import app.rcstext.app

fun Context.currentPalette(): Palette = app.settings.palette(resources.configuration)

/** The app's own dialog, in the chosen colors. Without [onOkay] there is only a cancel button. */
fun Activity.showDialog(title: String, content: View, onReset: (() -> Unit)? = null, okayText: String = "OKAY", cancelText: String = "CANCEL", onOkay: (() -> Unit)? = null): Dialog {
    val palette = currentPalette()
    val dialog = Dialog(this)
    fun button(text: String, color: Int, onClick: () -> Unit): TextView = label(text, 15, color).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = rippleRow(palette)
        setOnClickListener { onClick(); dialog.dismiss() }
    }
    val buttons = row().apply {
        setPadding(dp(8), dp(4), dp(12), dp(8))
        if (onReset != null) addView(button("DEFAULT", palette.dimText, onReset))
        addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) // a plain view would take all the height it can get
        addView(button(cancelText, palette.text) {})
        if (onOkay != null) addView(button(okayText, palette.highlight, onOkay))
    }
    dialog.setContentView(column().apply {
        background = panelBackground(palette, 16)
        clipToOutline = true
        addView(label(title, 20, palette.text).apply { setPadding(dp(20), dp(18), dp(20), dp(12)) })
        addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { height = WRAP })
        addView(buttons)
    })
    dialog.window?.apply {
        setBackgroundDrawable(null)
        setWindowAnimations(R.style.DialogMotion)
        setDimAmount(0.6f)
        setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), WRAP)
    }
    dialog.show()
    return dialog
}

private fun Activity.dialogText(text: String) = label(text, 16, currentPalette().text).apply { setPadding(dp(20), 0, dp(20), dp(12)) }

/** Asks before doing something that can't be undone. */
fun Activity.confirm(title: String, text: String, okayText: String, onOkay: () -> Unit) {
    showDialog(title, dialogText(text), okayText = okayText.uppercase(), onOkay = onOkay)
}

fun Activity.showText(title: String, text: String) {
    showDialog(title, dialogText(text), cancelText = "CLOSE")
}

/** A list where every option can show what it looks like. A tap chooses it at once. */
fun <T> Activity.choosePreviewed(
    title: String, options: List<T>, current: T?, preview: (T) -> View, footer: (() -> View)? = null, onChosen: (T) -> Unit,
) {
    val palette = currentPalette()
    lateinit var dialog: Dialog
    val rows = column()
    options.forEach { option ->
        rows.addView(row().apply {
            minimumHeight = dp(52)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            background = rippleRow(palette)
            addView(preview(option), stretch())
            if (option == current) addView(label("\u2713", 20, palette.highlight).apply { contentDescription = "Chosen" })
            setOnClickListener { dialog.dismiss(); onChosen(option) }
        })
    }
    footer?.let { rows.addView(it()) }
    dialog = showDialog(title, ScrollView(this).apply { addView(rows) })
}

/** An on/off line inside a dialog. */
fun Context.checkRow(palette: Palette, title: String, summary: String, isOn: Boolean, onChange: (Boolean) -> Unit): View = row().apply {
    val toggle = Switch(context).apply { isChecked = isOn; isClickable = false; tint(palette) }
    setPadding(dp(20), dp(10), dp(20), dp(10))
    background = rippleRow(palette)
    addView(column().apply { addView(label(title, 16, palette.text)); if (summary.isNotEmpty()) addView(label(summary, 13, palette.dimText)) }, stretch())
    addView(toggle, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
    setOnClickListener { toggle.toggle(); onChange(toggle.isChecked) }
}

fun Activity.choose(title: String, options: List<String>, selected: Int, onChosen: (Int) -> Unit) =
    choosePreviewed(title, options.indices.toList(), selected, { label(options[it], 17, currentPalette().text) }, onChosen = onChosen)

fun Activity.askText(title: String, current: String, onDone: (String) -> Unit) {
    val palette = currentPalette()
    val field = EditText(this).apply {
        setText(current)
        setSelection(current.length)
        setTextColor(palette.text)
        typeface = app.settings.typeface()
        backgroundTintList = ColorStateList.valueOf(palette.highlight)
    }
    val frame = column().apply { setPadding(dp(16), 0, dp(16), 0); addView(field) }
    showDialog(title, frame) { onDone(field.text.toString().trim()) }
        .window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    field.requestFocus()
}
