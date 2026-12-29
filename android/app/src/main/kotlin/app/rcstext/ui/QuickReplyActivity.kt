package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.MessageRepository
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.MessagePart
import app.rcstext.utils.foldReactions
import app.rcstext.utils.visibleOn

/** The end of a chat and a text field over whatever is open, like Textra's Quick Reply. It never marks a chat as read by itself. */
class QuickReplyActivity : Activity(), MessageRepository.Listener, MessageTaps {
    private lateinit var palette: Palette
    private lateinit var avatar: TextView
    private lateinit var name: TextView
    private lateinit var simName: TextView
    private lateinit var input: EditText
    private lateinit var chips: ReplyChips
    private lateinit var sendButton: ImageView
    private lateinit var list: RecyclerView
    private lateinit var adapter: MessageAdapter
    private var conversationId = ""
    private var chat: Conversation? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open(intent)
    }

    /** A message from someone else waits in its own alert while a reply is being written. */
    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        if (input.text.isEmpty()) { intent = newIntent; open(newIntent); onDataChanged() }
    }

    private fun open(from: Intent) {
        conversationId = from.getStringExtra(EXTRA_CONVERSATION) ?: return finish()
        if (ChatLock.isLocked(this, conversationId)) { startActivity(ThreadActivity.intent(this, conversationId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return finish() }
        chat = null
        val base = currentPalette()
        palette = app.settings.contactColor(conversationId).takeIf { it != 0 }?.let { base.copy(accent = it) } ?: base
        adapter = MessageAdapter(palette, app.settings.bubbleColors(conversationId, base), app.settings, app.repository.sims, Thumbnails(this), emptySet(), this)
        val panel = column().apply {
            background = panelBackground(palette, 18)
            clipToOutline = true
            isClickable = true // a tap on the panel must not close it
            addView(header(), LinearLayout.LayoutParams(MATCH, dp(56)))
            list = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context).apply { stackFromEnd = true }
                itemAnimator = null
                setPadding(dp(6), dp(4), dp(6), dp(6))
                adapter = this@QuickReplyActivity.adapter
            }
            addView(list, LinearLayout.LayoutParams(MATCH, dp(210)))
            chips = ReplyChips(this@QuickReplyActivity, palette) { input.setText(it); input.setSelection(it.length) }
            addView(chips.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(composer())
        }
        val root = FrameLayout(this).apply {
            setOnClickListener { finish() }
            addView(panel, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
            setOnApplyWindowInsetsListener { view, insets ->
                val around = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                view.setPadding(around.left, around.top, around.right, around.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun header(): View = row().apply {
        background = barBackground(palette.accent, palette.background)
        setPadding(dp(14), 0, dp(4), 0)
        avatar = label("", 14, palette.onAccent).apply { gravity = Gravity.CENTER }
        name = label("", 17, palette.onAccent, singleLine = true)
        simName = label("", 12, palette.onAccent, singleLine = true).apply { alpha = 0.8f }
        addView(avatar, LinearLayout.LayoutParams(dp(34), dp(34)))
        addView(column().apply { setPadding(dp(12), 0, 0, 0); addView(name); addView(simName) }, stretch())
        addView(iconButton(R.drawable.ic_mark_read, "Mark as read", palette.onAccent) { app.repository.markRead(listOf(conversationId)); dismissAlert(); finish() }, LinearLayout.LayoutParams(dp(44), MATCH))
        addView(iconButton(R.drawable.ic_message_line, "Open the chat", palette.onAccent, ::openChat), LinearLayout.LayoutParams(dp(44), MATCH))
        addView(iconButton(R.drawable.ic_close, "Close", palette.onAccent) { finish() }, LinearLayout.LayoutParams(dp(44), MATCH))
    }

    private fun composer(): View = row().apply {
        setPadding(dp(14), dp(2), dp(2), dp(4))
        input = EditText(context).apply {
            hint = "Reply"
            openKeyboardOnlyOnTap()
            textSize = app.settings.textSizeSp.toFloat()
            typeface = app.settings.typeface()
            setTextColor(palette.text)
            setHintTextColor(palette.dimText)
            background = null
            maxLines = 4
            whenTyped { chips.setWanted(it.isEmpty()) }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        val color = visibleOn(app.settings.sendButtonColor.takeIf { it != 0 } ?: palette.accent, palette.background)
        sendButton = iconButton(R.drawable.ic_send, "Send", color, ::send).apply { imageTintList = ColorStateList.valueOf(color) }
        addView(input, stretch())
        addView(sendButton, LinearLayout.LayoutParams(dp(50), dp(46)))
    }

    /** Held and explained by the usual alert when its SIM isn't there. */
    private fun send() {
        val text = input.text.toString().trim()
        val shown = chat ?: return
        if (text.isEmpty()) return
        if (shown.isReadOnly || shown.isImported && !app.repository.canUsePhone) return showToast("You can't reply to this chat")
        val signature = app.settings.signatureFor(conversationId)
        app.repository.send(conversationId, if (signature.isEmpty()) text else "$text\n$signature")
        app.repository.markRead(listOf(conversationId))
        dismissAlert()
        finish()
    }

    private fun dismissAlert() { chat?.let(app.notifier::dismiss) }
    private fun openChat() {
        startActivity(ThreadActivity.intent(this, conversationId).putShared(input.text.toString(), emptyList()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    override fun onStart() {
        super.onStart()
        app.repository.addListener(this)
        app.repository.onScreenShown(null)
        onDataChanged()
    }

    override fun onStop() {
        app.repository.removeListener(this)
        app.repository.onScreenHidden(null)
        super.onStop()
    }

    override fun onDataChanged() {
        val id = conversationId
        app.repository.loadSim(id) { choice -> simName.text = (choice.sim ?: choice.wanted)?.takeIf { app.repository.sims.all.size > 1 }?.let { "From ${it.name}" }.orEmpty(); simName.visibility = if (simName.text.isEmpty()) View.GONE else View.VISIBLE }
        app.repository.load({ store -> store.conversation(id)?.let { it to foldReactions(store.messages(id, SHOWN_MESSAGES), it.isGroup) } }) { found ->
            if (id != conversationId || isDestroyed) return@load
            val (conversation, messages) = found ?: return@load finish()
            chat = conversation
            name.text = conversation.name.ifEmpty { "Unknown" }
            app.avatars.show(avatar, name.text.toString(), app.settings.avatarColor(id, conversation.name), app.contacts.find(conversation.addressKey).takeIf { !conversation.isGroup }, palette.accent)
            adapter.setGroup(conversation.isGroup)
            val shown = messages + listOfNotNull(announced(messages))
            chips.follow(if (conversation.isReadOnly) emptyList() else shown)
            chips.setWanted(input.text.isEmpty())
            adapter.submitList(shown) { list.scrollToPosition(shown.size - 1) }
        }
    }

    /** The text from the alert, until the message itself has come in. */
    private fun announced(messages: List<Message>): Message? {
        val text = intent.getStringExtra(EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty() || messages.any { it.isIncoming && it.previewText.trim() == text }) return null
        return Message(
            id = "announced", conversationId = conversationId, sentAt = System.currentTimeMillis(), text = text, senderName = "", isIncoming = true,
            isSystem = false, isRcs = chat?.isRcs == true, simId = 0, status = DeliveryStatus.RECEIVED, attachments = emptyList(),
        )
    }

    override fun onTap(message: Message, part: MessagePart, bubble: View) = openChat()
    override fun onHold(message: Message, part: MessagePart?) = openChat()
    override fun onAttachment(message: Message, attachment: Attachment, picture: View) = openAttachment(attachment, picture)
    override fun onLink(url: String) = openLink(url)

    companion object {
        private const val EXTRA_CONVERSATION = "conversation"
        private const val EXTRA_TEXT = "text"
        private const val SHOWN_MESSAGES = 6
        fun intent(context: Context, conversationId: String, text: String): Intent = Intent(context, QuickReplyActivity::class.java)
            .putExtra(EXTRA_CONVERSATION, conversationId).putExtra(EXTRA_TEXT, text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
