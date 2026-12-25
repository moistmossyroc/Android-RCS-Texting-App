package app.rcstext.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Message
import app.rcstext.model.PinnedMessage
import app.rcstext.utils.fullTime

private const val HOUR_MS = 3_600_000L

/** 0 is for good. */
private val PIN_TIMES = listOf("1 hour" to HOUR_MS, "24 hours" to 24 * HOUR_MS, "7 days" to 7 * 24 * HOUR_MS, "30 days" to 30 * 24 * HOUR_MS, "Until I take it off" to 0L)

fun Activity.choosePinTime(message: Message) = choose("Keep it at the top for", PIN_TIMES.map { it.first }, -1) { index ->
    val length = PIN_TIMES[index].second
    app.repository.setPin(message.id, if (length == 0L) 0 else System.currentTimeMillis() + length)
}

fun Activity.takePinOff(pin: PinnedMessage) {
    app.repository.setPin(pin.message.id, null)
    showToast("Unpinned", "UNDO") { app.repository.setPin(pin.message.id, pin.until) }
}

/** Above the messages. A tap goes to the pinned one, and with several on to the next. */
class PinBar(private val activity: Activity, palette: Palette, private val onOpen: (Message) -> Unit) {
    var pins: List<PinnedMessage> = emptyList()
        private set
    private var shownAt = 0
    private val time = activity.label("", 11, palette.highlight, singleLine = true)
    private val text = activity.label("", 14, palette.text, singleLine = true)
    val view: View = with(activity) {
        row().apply {
            visibility = View.GONE
            setBackgroundColor(palette.surface)
            addView(row().apply {
                background = rippleRow(palette)
                setPadding(dp(14), 0, 0, 0)
                addView(ImageView(context).apply { setImageResource(R.drawable.ic_pin); imageTintList = ColorStateList.valueOf(palette.highlight) }, LinearLayout.LayoutParams(dp(18), dp(18)))
                addView(column().apply { setPadding(dp(12), dp(6), 0, dp(7)); addView(time); addView(text) }, stretch())
                setOnClickListener { open() }
            }, stretch())
            addView(iconButton(R.drawable.ic_close, "Unpin", palette.dimText) { pins.getOrNull(shownAt)?.let(::takePinOff) }, LinearLayout.LayoutParams(dp(46), dp(46)))
        }
    }

    fun show(newPins: List<PinnedMessage>) {
        if (newPins.map { it.message.id } != pins.map { it.message.id }) shownAt = 0
        pins = newPins
        draw()
    }

    private fun open() {
        val pin = pins.getOrNull(shownAt) ?: return
        onOpen(pin.message)
        shownAt = (shownAt + 1) % pins.size
        draw()
    }

    private fun draw() {
        val pin = pins.getOrNull(shownAt)
        view.visibility = if (pin == null) View.GONE else View.VISIBLE
        if (pin == null) return
        time.text = listOfNotNull("Pinned", "${shownAt + 1} of ${pins.size}".takeIf { pins.size > 1 }, "until ${fullTime(pin.until)}".takeIf { pin.until > 0 }).joinToString(" \u2022 ")
        text.text = pin.message.previewText.replace('\n', ' ')
    }
}
