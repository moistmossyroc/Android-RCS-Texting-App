package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.model.Message
import app.rcstext.model.Reminder
import app.rcstext.utils.fullTime

/** Asks when, and offers to take a reminder away that is there already. */
fun Activity.chooseReminder(message: Message, onDone: () -> Unit = {}) {
    fun pick(onlyUnanswered: Boolean? = null) = chooseTime(if (onlyUnanswered == true) "If there's no reply by" else "Remind me") { time ->
        app.repository.remind(message.id, time, onlyUnanswered)
        showToast(if (onlyUnanswered == true) "Reminder ${fullTime(time)}, unless they reply" else "Reminder ${fullTime(time)}")
        onDone()
    }
    if (message.remindAt == 0L) {
        if (message.isIncoming || message.conversationId == Conversation.NOTES_ID) return pick(onlyUnanswered = false)
        return showActions("Remind me", listOf(
            BarAction(R.drawable.ic_message_line, "If they don't reply") { pick(onlyUnanswered = true) },
            BarAction(R.drawable.ic_schedule, "In any case") { pick(onlyUnanswered = false) },
        ))
    }
    showActions("Reminder ${fullTime(message.remindAt)}", listOf(
        BarAction(R.drawable.ic_schedule, "Change time") { pick() },
        BarAction(R.drawable.ic_delete, "Remove") { app.repository.remind(message.id, 0); showToast("Reminder removed"); onDone() },
    ))
}

class RemindersActivity : Activity() {
    private lateinit var adapter: EntryAdapter
    private lateinit var emptyText: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = currentPalette()
        adapter = EntryAdapter(palette)
        emptyText = label("No reminders. Tap a message or note, then the clock.", 16, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0); visibility = View.GONE }
        val content = FrameLayout(this).apply {
            addView(RecyclerView(context).apply { layoutManager = LinearLayoutManager(context); adapter = this@RemindersActivity.adapter })
            addView(emptyText)
        }
        setScreen(palette, pageToolbar(palette, "Reminders"), content)
    }

    override fun onStart() { super.onStart(); refresh() }

    private fun refresh(): Unit = app.repository.load({ it.reminders() }) { found ->
        emptyText.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        adapter.show(found.map(::entry))
    }

    private fun entry(reminder: Reminder) = reminder.message.let { message ->
        ListEntry(
            fullTime(message.remindAt) + if (reminder.onlyUnanswered) ", if there's no reply" else "", if (ChatLock.isLocked(this, message.conversationId)) "Locked chat" else "${reminder.chatName}: ${message.previewText}", isSelected = false,
            drawAvatar = { app.avatars.show(it, reminder.chatName, app.settings.avatarColor(message.conversationId, reminder.chatName), null) },
            onHold = { chooseReminder(message, ::refresh) }, onTap = {
                showActions(reminder.chatName, listOf(
                    BarAction(R.drawable.ic_message_line, "Go to the message") { startActivity(ThreadActivity.intent(this, message.conversationId, message)) },
                    BarAction(R.drawable.ic_schedule, "Change or remove") { chooseReminder(message, ::refresh) },
                ))
            },
        )
    }
}
