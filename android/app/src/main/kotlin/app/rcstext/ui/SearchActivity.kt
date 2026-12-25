package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.model.SearchHit
import app.rcstext.utils.searchSnippet
import app.rcstext.utils.shortTime

/** Finds chats by name and messages by what they say. Everything is searched on the phone itself. */
class SearchActivity : Activity(), ShowsChat {
    override val shownChatId: String? get() = chatId
    private lateinit var adapter: EntryAdapter
    private lateinit var input: EditText
    private lateinit var filters: SearchFilters
    private var chatId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = app.settings.palette(resources.configuration)
        adapter = EntryAdapter(palette, Thumbnails(this))
        val pause = Runnable(::search)
        chatId = intent.getStringExtra(EXTRA_CHAT)
        input = searchField(palette, if (chatId == null) "Search chats and messages" else "Search in ${intent.getStringExtra(EXTRA_NAME)}") {
            it.removeCallbacks(pause)
            it.postDelayed(pause, TYPING_PAUSE_MS)
        }
        filters = SearchFilters(this, palette, chatId, ::search)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@SearchActivity.adapter
        }
        val content = column().apply {
            addView(input, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(12), dp(10), dp(12), dp(8)) })
            addView(filters.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, pageToolbar(palette, "Search"), content)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input.requestFocus()
        app.repository.readNewPictures()
    }

    private fun search() {
        val text = input.text.toString().trim()
        val filter = filters.filter
        if (text.length < 2 && (text.isNotEmpty() || !filter.isNarrowed)) return adapter.show(emptyList())
        app.repository.search(text, filter) { chats, messages ->
            if (!isDestroyed && text == input.text.toString().trim() && filter == filters.filter) adapter.show(chats.map(::chatEntry) + messages.map(::messageEntry))
        }
    }

    private fun chatEntry(chat: Conversation) = ListEntry(
        chat.name, "Chat", isSelected = false,
        drawAvatar = { app.avatars.show(it, chat.name, app.settings.avatarColor(chat.id, chat.name), app.contacts.find(chat.addressKey)) },
        onTap = { startActivity(ThreadActivity.intent(this, chat.id)) },
    )

    private fun messageEntry(hit: SearchHit) = ListEntry(
        hit.chatName, detailOf(hit), isSelected = false,
        drawAvatar = { app.avatars.show(it, hit.chatName, app.settings.avatarColor(hit.message.conversationId, hit.chatName), null) },
        picture = hit.file?.takeIf { it.isImage } ?: hit.message.attachments.firstOrNull { it.isOnPhone && (it.isImage || it.isVideo) },
        onTap = {
            val target = ThreadActivity.intent(this, hit.message.conversationId, hit.message)
            startActivity(if (chatId == null) target else target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)) // back to the chat it was opened from
        },
    )

    /** What matched stands out, so it is clear why a loose result is there. */
    private fun detailOf(hit: SearchHit): CharSequence {
        val (text, ranges) = searchSnippet(hit.text.ifBlank { hit.message.attachments.joinToString { it.kindLabel } }, hit.match.ranges)
        val line = SpannableStringBuilder(shortTime(hit.message.sentAt, System.currentTimeMillis())).append("  ").append(hit.file?.let { "In ${if (it.isAudio) "audio" else "a photo"}: " }.orEmpty())
        val start = line.length
        line.append(text)
        val color = currentPalette().highlight
        ranges.forEach { line.setSpan(ForegroundColorSpan(color), start + it.first, start + it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        return line
    }

    companion object {
        private const val TYPING_PAUSE_MS = 250L
        private const val EXTRA_CHAT = "chat"
        private const val EXTRA_NAME = "name"
        fun intent(context: Context, chatId: String, chatName: String): Intent = Intent(context, SearchActivity::class.java).putExtra(EXTRA_CHAT, chatId).putExtra(EXTRA_NAME, chatName)
    }
}
