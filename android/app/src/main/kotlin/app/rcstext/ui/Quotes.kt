package app.rcstext.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.model.Message
import app.rcstext.model.Quote
import app.rcstext.utils.mixColors
import app.rcstext.utils.visibleOn

/** The answered message in short: a stripe in the color of who wrote it, a small copy of its photo, the name and how it starts. */
@SuppressLint("ViewConstructor")
class QuoteCard(context: Context, private val thumbnails: Thumbnails) : LinearLayout(context) {
    private val stripe = Paint()
    private val name = context.label("", 13, 0, singleLine = true).apply { typeface = Typeface.create(typeface, Typeface.BOLD) }
    private val text = context.label("", 14, 0).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private val picture = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = roundedShape(0x33808080, context.dp(5).toFloat())
        clipToOutline = true
    }

    init {
        clipToOutline = true // the stripe follows the round corners
        setWillNotDraw(false)
        setPadding(context.dp(STRIPE_DP), 0, 0, 0)
        val textWidth = (resources.displayMetrics.widthPixels * 0.56f).toInt()
        name.maxWidth = textWidth
        text.maxWidth = textWidth
        addView(picture, LayoutParams(context.dp(PICTURE_DP), context.dp(PICTURE_DP)).apply { setMargins(context.dp(7), context.dp(6), 0, context.dp(6)); gravity = android.view.Gravity.CENTER_VERTICAL })
        addView(context.column().apply {
            setPadding(context.dp(8), context.dp(5), context.dp(11), context.dp(6))
            addView(name)
            addView(text)
        }, LayoutParams(WRAP, WRAP).apply { gravity = android.view.Gravity.CENTER_VERTICAL })
    }

    /** [under] is the color it lies on, a bubble or the screen. [person] is the color of who wrote the quoted message. */
    fun show(quote: Quote, under: Int, textColor: Int, person: Int) {
        val back = mixColors(under, textColor, 0.13f)
        val accent = visibleOn(person, back, target = textColor)
        background = roundedShape(back, context.dp(8).toFloat())
        stripe.color = accent
        invalidate()
        name.text = quote.sender
        name.setTextColor(accent)
        name.visibility = if (quote.sender.isEmpty()) View.GONE else View.VISIBLE
        text.text = quote.text.replace('\n', ' ')
        text.setTextColor(mixColors(textColor, back, 0.12f))
        picture.visibility = if (quote.picture == null) View.GONE else View.VISIBLE
        quote.picture?.let { thumbnails.show(it, picture, context.dp(PICTURE_DP)) }
        contentDescription = "Answer to ${quote.sender}: ${quote.text}"
    }

    override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, 0f, context.dp(STRIPE_DP).toFloat(), height.toFloat(), stripe)

    private companion object { const val PICTURE_DP = 38; const val STRIPE_DP = 4 }
}

/** What is in a bubble. Its quote is as wide as the bubble, and can make it wider, which MATCH_PARENT alone doesn't do. */
@SuppressLint("ViewConstructor")
class BubbleColumn(context: Context, private val card: View) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        clipToPadding = false // the card reaches a little into it
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (card.parent !== this || card.visibility == GONE) return
        val margins = card.layoutParams as MarginLayoutParams
        val room = measuredWidth - paddingLeft - paddingRight - margins.leftMargin - margins.rightMargin
        if (card.measuredWidth < room) card.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(card.measuredHeight, MeasureSpec.EXACTLY))
    }
}

/** Above the text field while an answer to one message is being written. */
class ReplyStrip(activity: Activity, private val palette: Palette, thumbnails: Thumbnails, private val onChange: () -> Unit) {
    var target: Message? = null
        private set
    private val card = QuoteCard(activity, thumbnails)
    val view: View = activity.row().apply {
        visibility = View.GONE
        setPadding(activity.dp(12), activity.dp(6), activity.dp(4), activity.dp(2))
        addView(card, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(activity.iconButton(R.drawable.ic_close, "Don't reply to it", palette.dimText) { show(null, "", 0) }, LinearLayout.LayoutParams(activity.dp(44), activity.dp(44)))
    }

    /** [sender] is the name of the person when the message came in, [person] the color of who wrote it. */
    fun show(message: Message?, sender: String, person: Int, isLinked: Boolean = true) {
        target = message
        view.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) {
            val title = "Reply to " + (if (message.isIncoming) sender else "yourself") + if (isLinked) "" else ", quoted in the text"
            val picture = message.attachments.firstOrNull { (it.isImage || it.isVideo) && it.isOnPhone }
            card.show(Quote(message.id, title, message.previewText, !message.isIncoming, picture), palette.background, palette.text, person)
        }
        onChange()
    }

    /** Hands it over for sending. */
    fun take(): Message? = target.also { show(null, "", 0) }
}
