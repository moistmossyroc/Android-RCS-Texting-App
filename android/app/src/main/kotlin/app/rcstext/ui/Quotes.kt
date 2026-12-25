package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.rcstext.R
import app.rcstext.model.Message
import app.rcstext.model.Quote

/** The answered message in short: who wrote it in bold, then how it starts. */
fun quoteText(quote: Quote): CharSequence = SpannableStringBuilder().apply {
    if (quote.sender.isNotEmpty()) append(quote.sender + "\n", StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    append(quote.text.replace('\n', ' '))
}

fun Context.quoteLabel(palette: Palette): TextView = label("", 13, palette.dimText).apply {
    maxLines = 3
    ellipsize = TextUtils.TruncateAt.END
    setPadding(dp(10), dp(5), dp(10), dp(5))
    background = roundedShape(palette.surface, dp(8).toFloat())
}

/** Above the text field while an answer to one message is being written. */
class ReplyStrip(activity: Activity, palette: Palette) {
    var target: Message? = null
        private set
    private val text = activity.quoteLabel(palette)
    val view: View = activity.row().apply {
        visibility = View.GONE
        setPadding(activity.dp(12), activity.dp(6), activity.dp(4), 0)
        addView(text, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(activity.iconButton(R.drawable.ic_close, "Don't reply to it", palette.dimText) { show(null, "") }, LinearLayout.LayoutParams(activity.dp(44), activity.dp(44)))
    }

    /** [sender] is the name of the person when the message came in. */
    fun show(message: Message?, sender: String, isLinked: Boolean = true) {
        target = message
        view.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) text.text = quoteText(Quote(message.id, "Reply to " + (if (message.isIncoming) sender else "yourself") + if (isLinked) "" else ", quoted in the text", message.previewText))
    }

    /** Hands it over for sending. */
    fun take(): Message? = target.also { show(null, "") }
}
