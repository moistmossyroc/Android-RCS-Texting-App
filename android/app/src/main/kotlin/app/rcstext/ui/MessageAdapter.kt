package app.rcstext.ui

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.URLSpan
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.data.SimCards
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.GroupMember
import app.rcstext.model.Message
import app.rcstext.model.MessagePart
import app.rcstext.model.Quote
import app.rcstext.model.sentBy
import app.rcstext.utils.bubbleTime
import app.rcstext.utils.Joined
import app.rcstext.utils.isJoined
import app.rcstext.utils.emojiScale
import app.rcstext.utils.fullTime
import app.rcstext.utils.needsSeparator
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.separatorTime
import app.rcstext.utils.visibleOn

interface MessageTaps {
    /** [bubble] is where the tap was, so the popup can open right there. */
    fun onTap(message: Message, part: MessagePart, bubble: View)
    /** [part] null is the whole message. */
    fun onHold(message: Message, part: MessagePart?)
    /** [picture] is what was tapped. */
    fun onAttachment(message: Message, attachment: Attachment, picture: View)
    fun onLink(url: String)
    /** The quoted message above an answer. */
    fun onQuote(quote: Quote) = Unit
}

class MessageAdapter(
    private val palette: Palette,
    private val colors: BubbleColors,
    private val settings: AppSettings,
    private val sims: SimCards,
    private val thumbnails: Thumbnails,
    private val selected: Set<MessagePart>,
    private val taps: MessageTaps,
) : ListAdapter<Message, MessageAdapter.Row>(Differ) {
    class Row(
        root: View, val separator: TextView, val markSpace: View, val body: View, val sender: TextView, val files: LinearLayout,
        val bubble: LinearLayout, val text: TextView, val status: TextView, val fileStatus: TextView, val reactions: TextView, val quote: QuoteCard,
    ) : RecyclerView.ViewHolder(root) {
        var shownFiles: List<Attachment> = emptyList()
        var look: Look? = null
        var joined = Joined()
    }

    /** [bubbleColor] null draws no bubble. */
    data class Look(val bubbleColor: Int?, val textColor: Int, val scale: Float, val joined: Joined = Joined(), val textSize: Int = 0)

    /** Changes while two fingers are on the chat. */
    var textSize: Int = settings.textSizeSp
        set(value) { field = value; notifyDataSetChanged() }

    private var isGroup = false
    private var members: List<GroupMember> = emptyList()
    private val senderColors = HashMap<String, Int>()
    private val shape = settings.bubbleShape
    private val tailDp = if (shape.hasTail) TAIL_DP else 0

    fun setGroup(group: Boolean) {
        if (isGroup == group) return
        isGroup = group
        notifyDataSetChanged()
    }

    /** Who is in the group, for the messages of people with a color of their own. */
    fun setMembers(newMembers: List<GroupMember>) {
        if (members == newMembers) return
        members = newMembers
        senderColors.clear()
        notifyDataSetChanged()
    }

    private var list: RecyclerView? = null
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { list = recyclerView }

    /** A new neighbor changes how a bubble looks although its own message is the same. */
    override fun onCurrentListChanged(previousList: List<Message>, currentList: List<Message>) {
        val shown = list ?: return
        val stale = (0 until shown.childCount).mapNotNull { shown.getChildViewHolder(shown.getChildAt(it)) as? Row }
            .filter { row -> row.bindingAdapterPosition.let { it != RecyclerView.NO_POSITION && joinedAt(it) != row.joined } }.map { it.bindingAdapterPosition }
        // One more on both sides, for rows that wait just outside the screen.
        if (stale.isNotEmpty()) (stale.min() - 2).coerceAtLeast(0).let { first -> notifyItemRangeChanged(first, (stale.max() + 3).coerceAtMost(itemCount) - first) }
    }

    private fun joinedAt(position: Int): Joined {
        if (!settings.groupBubbles) return Joined()
        val message = getItem(position)
        return Joined(isJoined(currentList.getOrNull(position - 1), message), isJoined(message, currentList.getOrNull(position + 1)))
    }

    private fun colorOf(sender: String): Int = if (!isGroup) 0 else senderColors.getOrPut(sender) { members.sentBy(sender)?.color ?: 0 }

    /** Of the person who wrote it. */
    fun colorOf(message: Message): Int = colorOf(message.senderName).takeIf { it != 0 } ?: colors.received

    override fun getItemViewType(position: Int): Int = getItem(position).let {
        when { it.isSystem -> SYSTEM; it.isIncoming -> INCOMING; else -> OUTGOING }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row = with(parent.context) {
        val side = when (viewType) { INCOMING -> Gravity.START; OUTGOING -> Gravity.END; else -> Gravity.CENTER_HORIZONTAL }
        val textColor = when (viewType) { OUTGOING -> colors.sentText; INCOMING -> colors.receivedText; else -> palette.dimText }
        val separator = label("", 13, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(8)) }
        val sender = label("", 12, palette.dimText).apply { setPadding(dp(tailDp + 2), 0, 0, dp(2)) }
        val text = SnugTextView(this).apply {
            textSize = (if (viewType == SYSTEM) 13 else this@MessageAdapter.textSize).toFloat()
            typeface = settings.typeface()
            setTextColor(textColor)
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            setLinkTextColor(textColor)
        }
        val status = label("", 12, textColor).apply { alpha = 0.7f }
        val quote = QuoteCard(this, thumbnails).apply { visibility = View.GONE }
        val bubble = BubbleColumn(this, quote).apply {
            // A vertical column stretches its children, and a stretched text never asks for a new width when it gets shorter.
            listOf(text, status).forEach { addView(it, LinearLayout.LayoutParams(WRAP, WRAP)) }
            val tail = dp(tailDp)
            setPadding(dp(11) + if (viewType == INCOMING) tail else 0, dp(7), dp(11) + if (viewType == OUTGOING) tail else 0, dp(8))
        }
        val fileStatus = label("", 12, palette.dimText).apply { setPadding(dp(tailDp + 2), dp(1), dp(tailDp + 2), 0) }
        val reactions = label("", 14, palette.text).apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = roundedShape(if (palette.isLight) palette.surface else 0xFF424242.toInt(), dp(12).toFloat()).apply { setStroke(dp(2), palette.background) }
            elevation = dp(1).toFloat()
        }
        val files = column().apply { gravity = side; setPadding(if (viewType == INCOMING) dp(tailDp) else 0, 0, if (viewType == OUTGOING) dp(tailDp) else 0, 0) }
        val body = column().apply {
            gravity = side
            listOf(sender, files, bubble, fileStatus, reactions).forEach { view ->
                addView(view, LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    if (view === reactions) { topMargin = -dp(6); marginStart = dp(tailDp + 6); marginEnd = dp(tailDp + 6) }
                })
            }
        }
        val markSpace = View(this) // SelectionMarks draws here
        val root = column().apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
            addView(separator, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(row().apply {
                setPadding(0, dp(2), 0, dp(2))
                addView(markSpace, LinearLayout.LayoutParams(dp(40), dp(20)))
                addView(body, stretch())
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        Row(root, separator, markSpace, body, sender, files, bubble, text, status, fileStatus, reactions, quote).also(::listenTo)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun listenTo(row: Row) {
        var touchX = 0f
        var touchY = 0f
        row.text.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { touchX = event.x; touchY = event.y }
            false
        }
        var rowY = 0f
        row.itemView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) rowY = event.y
            false
        }
        row.quote.setOnClickListener {
            val message = row.message() ?: return@setOnClickListener
            if (selected.isEmpty()) message.quote?.let(taps::onQuote) else partViews(row.itemView, row).lastOrNull()?.let { taps.onTap(message, it.first, bubbleOf(row)) }
        }
        row.quote.setOnLongClickListener { row.message()?.let { taps.onHold(it, null) }; true }
        fun partFor(view: View): MessagePart? = when (view) {
            row.bubble, row.text -> partViews(row.itemView, row).lastOrNull()?.first
            row.itemView -> partAt(row, rowY)
            else -> null // a reaction or the status line belongs to all of it
        }
        listOf(row.itemView, row.bubble, row.text, row.reactions, row.fileStatus).forEach { view ->
            view.setOnLongClickListener { row.message()?.let { taps.onHold(it, partFor(view)) }; true }
            view.setOnClickListener {
                val message = row.message() ?: return@setOnClickListener
                val link = if (view === row.text && selected.isEmpty()) row.text.linkAt(touchX, touchY) else null
                when {
                    link != null -> taps.onLink(link)
                    // Next to a bubble there is nothing to tap, except while selecting.
                    view !== row.itemView || selected.isNotEmpty() -> (partFor(view) ?: partViews(row.itemView, row).lastOrNull()?.first)?.let { taps.onTap(message, it, bubbleOf(row)) }
                }
            }
        }
    }

    /** Every file and text of the row with where it is shown, the text last. */
    fun partViews(rowView: View, row: Row? = (rowView.parent as? RecyclerView)?.getChildViewHolder(rowView) as? Row): List<Pair<MessagePart, View>> {
        val message = row?.message() ?: return emptyList()
        val files = row.shownFiles.mapIndexedNotNull { index, file -> row.files.getChildAt(index)?.let { MessagePart(message.id, file.position) to it } }
        return if (row.bubble.visibility == View.VISIBLE) files + (MessagePart(message.id, MessagePart.TEXT) to row.bubble) else files
    }

    /** The part at the height of a tap next to it. */
    private fun partAt(row: Row, y: Float): MessagePart? = partViews(row.itemView, row).minByOrNull { (_, view) ->
        val bounds = Rect(0, 0, view.width, view.height).also { (row.itemView as ViewGroup).offsetDescendantRectToMyCoords(view, it) }
        maxOf(bounds.top - y, y - bounds.bottom, 0f)
    }?.first

    private fun RecyclerView?.rowOf(view: View) = this?.getChildViewHolder(view) as? Row
    /** What moves aside when the chat is pulled. */
    fun bodyOf(view: View): View? = (view.parent as? RecyclerView).rowOf(view)?.body
    fun messageAt(view: View): Message? = (view.parent as? RecyclerView).rowOf(view)?.message()

    fun bubbleOf(row: Row): View = if (row.bubble.visibility == View.VISIBLE) row.bubble else row.files

    private fun TextView.linkAt(x: Float, y: Float): String? {
        val shown = text as? Spanned ?: return null
        val line = layout?.getLineForVertical(y.toInt() - totalPaddingTop) ?: return null
        val inLine = x - totalPaddingLeft
        if (inLine > layout.getLineWidth(line)) return null
        val offset = layout.getOffsetForHorizontal(line, inLine)
        return shown.getSpans(offset, offset, URLSpan::class.java).firstOrNull()?.url
    }

    private fun Row.message(): Message? =
        bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let(::getItem)

    override fun onBindViewHolder(row: Row, position: Int) {
        val message = getItem(position)
        val previous = if (position > 0) getItem(position - 1) else null
        val hasSeparator = needsSeparator(previous, message)
        row.separator.showText(if (hasSeparator) separatorOf(message) else "")
        val showSender = isGroup && message.isIncoming && (hasSeparator || previous?.isIncoming != true || previous.senderName != message.senderName)
        row.sender.showText(if (showSender) message.senderName else "")
        row.markSpace.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        row.text.text = withLinks(message.text.trimEnd(), message.sentAt)
        val hasBubble = message.text.isNotEmpty() || message.attachments.isEmpty()
        row.bubble.visibility = if (hasBubble) View.VISIBLE else View.GONE
        row.joined = joinedAt(position)
        (row.body.parent as View).run { setPadding(0, context.dp(if (row.joined.above) 1 else 2), 0, context.dp(if (row.joined.below) 0 else 2)) }
        if (!message.isSystem) lookOf(message).let { look ->
            showQuote(row, message, look, hasBubble)
            paint(row, look.copy(joined = row.joined, textSize = textSize), message.isIncoming)
        }
        val status = statusOf(message, isRepeated = row.joined.below && getItem(position + 1).status == message.status)
        row.status.showText(if (hasBubble) status else "")
        row.fileStatus.showText(if (hasBubble) "" else status)
        row.fileStatus.setTextColor(if (message.status.isProblem) visibleOn(FAILED_COLOR, palette.background) else palette.dimText)
        if (row.shownFiles != message.attachments) showFiles(row, message.attachments)
        row.reactions.showText(message.reactions.joinToString("  ") { if (it.count > 1) "${it.emoji} ${it.count}" else it.emoji })
    }

    /** Inside the bubble, or above the photo when the answer is one. */
    private fun showQuote(row: Row, message: Message, look: Look, hasBubble: Boolean) {
        val quote = message.quote
        row.quote.visibility = if (quote == null) View.GONE else View.VISIBLE
        if (quote == null) return
        val home: LinearLayout = if (hasBubble) row.bubble else row.body as LinearLayout
        if (row.quote.parent !== home) with(row.itemView.context) {
            (row.quote.parent as? ViewGroup)?.removeView(row.quote)
            val room = LinearLayout.LayoutParams(WRAP, WRAP)
            if (hasBubble) room.setMargins(-dp(4), dp(1), -dp(4), dp(5)) else room.setMargins(dp(tailDp), 0, dp(tailDp), dp(3))
            home.addView(row.quote, if (hasBubble) 0 else 1, room)
        }
        val isOnBubble = hasBubble && look.bubbleColor != null
        val person = if (quote.isMine) palette.accent else colorOf(quote.sender).takeIf { it != 0 } ?: colors.received
        row.quote.show(quote, if (isOnBubble) look.bubbleColor!! else palette.background, if (isOnBubble) look.textColor else palette.text, person)
    }

    /** A row that is still moving must not take that along to its next message. */
    override fun onViewDetachedFromWindow(row: Row) {
        row.itemView.animate().cancel()
        row.body.animate().cancel()
        row.itemView.translationY = 0f
        row.body.translationX = 0f
        row.body.scaleX = 1f
        row.body.scaleY = 1f
    }

    private fun lookOf(message: Message): Look {
        if (message.status.isProblem) return Look(FAILED_COLOR, -1, 1f)
        val scale = if (settings.bigEmoji) emojiScale(message.text) else 1f
        if (scale > 1f) return Look(null, palette.dimText, scale)
        if (message.isIncoming) {
            val personColor = colorOf(message.senderName)
            return if (personColor != 0) Look(personColor, readableTextColor(personColor), scale) else Look(colors.received, colors.receivedText, scale)
        }
        // The SIM comes first: the color is there to notice that the other one was used.
        val simColor = simOf(message)?.let(settings::simBubbleColor) ?: 0
        return when {
            simColor != 0 -> Look(simColor, readableTextColor(simColor), scale)
            message.isRcs -> Look(colors.sentRcs, colors.sentRcsText, scale)
            else -> Look(colors.sent, colors.sentText, scale)
        }
    }

    private fun paint(row: Row, look: Look, isIncoming: Boolean) {
        if (row.look == look) return
        row.look = look
        row.bubble.background = look.bubbleColor?.let { BubbleDrawable(row.itemView.context, it, shape, isIncoming, look.joined) }
        row.text.textSize = look.textSize * look.scale
        listOf(row.text, row.status).forEach { it.setTextColor(look.textColor) }
        row.text.setLinkTextColor(look.textColor)
    }

    /** With two SIMs, their name is part of the line, in the SIM's color. */
    private fun separatorOf(message: Message): CharSequence {
        val time = separatorTime(message.sentAt, System.currentTimeMillis())
        if (message.conversationId == Conversation.NOTES_ID) return time
        val line = SpannableStringBuilder(time).append(if (message.isRcs) " \u2022 RCS" else " \u2022 SMS")
        val sim = simOf(message) ?: return line
        return line.append(" \u2022 ").append("${sim.number} ${sim.name}", ForegroundColorSpan(sim.color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun simOf(message: Message) = if (sims.all.size > 1) sims.find(message.simId) else null

    private fun TextView.showText(content: CharSequence) {
        text = content
        visibility = if (content.isEmpty()) View.GONE else View.VISIBLE
    }

    /** [isRepeated]: the last bubble of the group says the same. */
    private fun statusOf(message: Message, isRepeated: Boolean): String {
        val isWanted = if (message.isRcs) settings.showRcsStatus else settings.showSmsStatus
        val isFine = message.status == DeliveryStatus.SENT || message.status == DeliveryStatus.DELIVERED || message.status == DeliveryStatus.READ
        val delivery = when {
            message.isSystem || message.isIncoming || message.isImported || isFine && (!isWanted || isRepeated) -> ""
            message.status == DeliveryStatus.SCHEDULED -> "Sends ${fullTime(message.sentAt)}, tap to change"
            message.status == DeliveryStatus.SENT -> "\u2713 Sent"
            message.status == DeliveryStatus.DELIVERED || message.status == DeliveryStatus.READ ->
                "\u2713\u2713 ${message.status.label} ${bubbleTime(message.sentAt, System.currentTimeMillis())}"
            else -> message.status.label
        }
        return listOf(delivery, if (message.isLocked) "Locked" else "", if (message.remindAt > 0) "Reminder ${fullTime(message.remindAt)}" else "", if (message.isSyncOff) "Not synced" else "")
            .filter { it.isNotEmpty() }.joinToString(" \u2022 ")
    }

    private fun showFiles(row: Row, attachments: List<Attachment>) = with(row.itemView.context) {
        row.shownFiles = attachments
        row.files.removeAllViews()
        attachments.forEach { attachment ->
            val hasPicture = (attachment.isImage || attachment.isVideo) && attachment.isOnPhone
            val view = if (hasPicture) picture(attachment) else fileLabel(attachment)
            view.setOnClickListener {
                val message = row.message() ?: return@setOnClickListener
                if (selected.isEmpty() && !message.status.isProblem) taps.onAttachment(message, attachment, view) else taps.onTap(message, MessagePart(message.id, attachment.position), view)
            }
            view.setOnLongClickListener { row.message()?.let { taps.onHold(it, MessagePart(it.id, attachment.position)) }; true }
            val size = if (hasPicture) dp(PICTURE_DP) else WRAP
            row.files.addView(view, LinearLayout.LayoutParams(size, size).apply { bottomMargin = dp(3) })
        }
    }

    private fun Context.picture(attachment: Attachment) = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = roundedShape(palette.surface, dp(shape.radiusDp).toFloat())
        clipToOutline = true
        contentDescription = attachment.kindLabel
        if (attachment.isVideo) {
            foreground = getDrawable(R.drawable.ic_play)
            foregroundGravity = Gravity.CENTER
        }
        thumbnails.show(attachment, this, dp(PICTURE_DP))
    }

    private fun Context.fileLabel(attachment: Attachment): TextView {
        val status = when {
            attachment.path.isNotEmpty() || !attachment.isFromGoogle -> attachment.name
            attachment.sourceId.isEmpty() -> "not available"
            else -> "not saved yet, tap to get it"
        }
        val name = listOf(attachment.kindLabel, status).filter { it.isNotEmpty() }.joinToString(": ")
        return label(if (attachment.spokenText.isEmpty()) name else "$name\n\u201C${attachment.spokenText}\u201D", 14, palette.text).apply {
            background = roundedShape(palette.surface, dp(shape.radiusDp).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
    }

    private object Differ : DiffUtil.ItemCallback<Message>() {
        override fun areItemsTheSame(old: Message, new: Message) = old.id == new.id
        override fun areContentsTheSame(old: Message, new: Message) = old == new
    }

    private companion object { const val FAILED_COLOR = 0xFFC62828.toInt(); const val INCOMING = 0; const val OUTGOING = 1; const val SYSTEM = 2; const val PICTURE_DP = 230 }
}
