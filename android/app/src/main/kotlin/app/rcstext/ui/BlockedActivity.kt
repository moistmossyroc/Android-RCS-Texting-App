package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app

/** Chats that are hidden from the list and never alert. New messages are still saved in them. */
class BlockedActivity : Activity() {
    private lateinit var adapter: EntryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = app.settings.palette(resources.configuration)
        adapter = EntryAdapter(palette)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@BlockedActivity.adapter
        }
        setScreen(palette, pageToolbar(palette, "Blocklisted"), list)
        refresh()
    }

    private fun refresh(): Unit = app.repository.load({ it.blockedConversations() }) { chats ->
        if (chats.isEmpty()) showToast("No blocklisted chats")
        adapter.show(chats.map { chat ->
            ListEntry(
                chat.name, "Tap to view or unblock", isSelected = false,
                drawAvatar = { app.avatars.show(it, chat.name, app.settings.avatarColor(chat.id, chat.name), app.contacts.find(chat.addressKey)) },
                onTap = {
                    showActions(chat.name, listOf(
                        BarAction(R.drawable.ic_message_line, "View chat") { startActivity(ThreadActivity.intent(this, chat.id)) },
                        BarAction(R.drawable.ic_done, "Unblock") { app.repository.setBlocked(listOf(chat.id), false); refresh() },
                    ))
                },
            )
        })
    }
}
