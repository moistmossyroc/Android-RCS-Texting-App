package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Attachment
import app.rcstext.model.Message
import app.rcstext.model.SavedFile
import app.rcstext.utils.copyText
import app.rcstext.utils.countOf
import app.rcstext.utils.findLinks
import app.rcstext.utils.shortTime
import app.rcstext.utils.siteName
import app.rcstext.utils.withScheme

/** The photos, videos, links and files of one chat, newest first. */
class ChatMediaActivity : Activity(), ShowsChat {
    override val shownChatId: String? get() = chatId
    private lateinit var palette: Palette
    private lateinit var list: RecyclerView
    private lateinit var note: TextView
    private lateinit var tabs: TabRow
    private var chatId = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chatId = intent.getStringExtra(EXTRA_CONVERSATION) ?: return finish()
        palette = currentPalette()
        list = RecyclerView(this)
        note = label("", 15, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(12), dp(24), dp(12)) }
        tabs = TabRow(this, palette, listOf("Photos", "Links", "Files"), ::load)
        val content = column().apply {
            addView(tabs.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(note, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(FrameLayout(context).apply { addView(list) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, pageToolbar(palette, "Media"), content)
        tabs.show(savedInstanceState?.getInt(OPEN_TAB) ?: 0)
    }

    override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); if (::tabs.isInitialized) state.putInt(OPEN_TAB, tabs.open) }

    private fun load(tab: Int) {
        list.adapter = null
        note.text = "Looking\u2026"
        fun <T> show(found: T, draw: (T) -> Unit) { if (tabs.open == tab && !isDestroyed) draw(found) }
        when (tab) {
            0 -> app.repository.load({ it.picturesIn(chatId) }) { show(it, ::showPictures) }
            1 -> app.repository.load({ store -> store.messagesWithLinks(chatId).flatMap { message -> findLinks(message.text).map { it to message } } }) { show(it, ::showLinks) }
            else -> app.repository.load({ it.otherFilesIn(chatId) }) { show(it, ::showFiles) }
        }
    }

    private fun countLine(count: Int, thing: String) { note.text = if (count == 0) "No ${thing}s in this chat" else countOf(count, thing) }

    private fun showPictures(pictures: List<Attachment>) {
        if (pictures.isEmpty()) note.text = "No photos or videos in this chat" else note.text = "${countOf(pictures.count { it.isImage }, "photo")}, ${countOf(pictures.count { it.isVideo }, "video")}"
        list.layoutManager = pictureLayout()
        list.adapter = PictureGrid(this, palette, pictures) { showFileActions(pictures[it]) }
    }

    private fun showLinks(links: List<Pair<String, Message>>) {
        countLine(links.size, "link")
        showEntries(links.map { (link, message) ->
            val site = siteName(link)
            val from = if (message.isIncoming) message.senderName.substringBefore(' ') else "You"
            ListEntry(
                site, listOf(from, shortTime(message.sentAt, System.currentTimeMillis())).filter { it.isNotEmpty() }.joinToString(" \u2022 ") + "\n" + link.substringAfter("://"), isSelected = false,
                drawAvatar = { it.showInCircle(site.take(1).uppercase(), 18f, palette) },
                onHold = { showLinkActions(link, message) }, onTap = { openLink(withScheme(link)) },
            )
        })
    }

    private fun showLinkActions(link: String, message: Message) = showActions(siteName(link), listOf(
        BarAction(R.drawable.ic_select, "Open") { openLink(withScheme(link)) },
        BarAction(R.drawable.ic_message_line, "Go to its message") { goTo(message) },
        BarAction(R.drawable.ic_copy, "Copy") { copyText(link); showToast("Copied") },
        BarAction(R.drawable.ic_share, "Share") { openSafely(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
    ))

    private fun showFiles(files: List<SavedFile>) {
        countLine(files.size, "file")
        showEntries(files.map { fileEntry(it, palette) })
    }

    private fun showEntries(entries: List<ListEntry>) {
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = EntryAdapter(palette).apply { show(entries) }
    }

    private fun goTo(message: Message) = startActivity(ThreadActivity.intent(this, chatId, message).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))

    companion object {
        private const val EXTRA_CONVERSATION = "conversation"
        private const val OPEN_TAB = "tab"
        fun intent(context: Context, conversationId: String): Intent =
            Intent(context, ChatMediaActivity::class.java).putExtra(EXTRA_CONVERSATION, conversationId)
    }
}
