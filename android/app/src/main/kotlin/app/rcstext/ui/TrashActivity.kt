package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.TRASH_DAYS
import app.rcstext.model.TrashEntry
import app.rcstext.utils.countOf
import app.rcstext.utils.daysLeft
import app.rcstext.utils.fullTime

/** What was deleted in the last weeks. One line for everything that went in one go. */
class TrashActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var adapter: EntryAdapter
    private lateinit var emptyText: View
    private var entries: List<TrashEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = currentPalette()
        adapter = EntryAdapter(palette)
        emptyText = label("Nothing in the trash", 16, palette.dimText).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        val content = FrameLayout(this).apply {
            addView(RecyclerView(context).apply { layoutManager = LinearLayoutManager(context); adapter = this@TrashActivity.adapter })
            addView(emptyText)
        }
        setScreen(palette, pageToolbar(palette, "Trash", BarAction(R.drawable.ic_delete, "Empty the trash", ::confirmEmptying)), content)
        refresh()
    }

    private fun refresh(): Unit = app.repository.load({ it.trashEntries() }) { found ->
        entries = found
        emptyText.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        adapter.show(found.map { entry ->
            val name = entry.chatName.ifEmpty { "Unknown" }
            val content = listOfNotNull(countOf(entry.messageCount, "message"), countOf(entry.fileCount, "file").takeIf { entry.fileCount > 0 }).joinToString(", ")
            val left = daysLeft(entry.deletedAt, TRASH_DAYS, System.currentTimeMillis())
            ListEntry(
                if (entry.isWholeChat) "$name, whole chat" else name, "$content\nDeleted ${fullTime(entry.deletedAt)}, ${countOf(left, "day")} left", isSelected = false,
                drawAvatar = { app.avatars.show(it, name, app.settings.avatarColor("", name), null) }, onTap = { choose(entry, name) },
            )
        })
    }

    private fun choose(entry: TrashEntry, name: String) = showActions(name, listOf(
        BarAction(R.drawable.ic_sync, "Put back") { app.repository.restore(entry.batch) { showToast("Back where it was"); refresh() } },
        BarAction(R.drawable.ic_message_line, "Look inside") {
            if (ChatLock.isLocked(this, entry.conversationId)) ChatLock.ask(this, "Look into the locked chat") { lookInside(entry, name) } else lookInside(entry, name)
        },
        BarAction(R.drawable.ic_delete, "Delete for good") {
            confirm("Delete for good?", "This can't be undone. Google Messages keeps its own copy.", "Delete") { throwOut(listOf(entry.batch)) }
        },
    ))

    private fun lookInside(entry: TrashEntry, name: String) = app.repository.load({ it.trashedIn(entry.batch, SHOWN) }) { messages ->
        val lines = column().apply {
            setPadding(dp(20), 0, dp(20), dp(12))
            if (entry.messageCount > messages.size) addView(label("The last ${messages.size} of ${entry.messageCount}", 13, palette.dimText))
            messages.forEach { message ->
                addView(label((if (message.isIncoming) message.senderName.ifEmpty { name } else "You") + ", " + fullTime(message.sentAt), 12, palette.dimText).apply { setPadding(0, dp(10), 0, 0) })
                addView(label(message.previewText.ifEmpty { "Empty" }, 16, palette.text))
            }
        }
        showDialog(name, ScrollView(this).apply { addView(lines) }, cancelText = "CLOSE")
    }

    private fun confirmEmptying() {
        if (entries.isEmpty()) return showToast("The trash is empty")
        confirm("Empty the trash?", "${countOf(entries.sumOf { it.messageCount }, "message")} deleted for good. This can't be undone.", "Empty") { throwOut(entries.map { it.batch }) }
    }

    private fun throwOut(batches: List<Long>) = app.repository.throwOut(batches) { showToast("Deleted for good"); refresh() }

    private companion object { const val SHOWN = 200 }
}
