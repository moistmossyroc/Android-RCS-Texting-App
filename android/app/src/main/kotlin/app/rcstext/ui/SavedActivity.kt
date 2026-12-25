package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Attachment
import app.rcstext.model.SavedChat
import app.rcstext.model.SavedFile
import app.rcstext.model.SavedKind
import app.rcstext.utils.shortTime

/** Everything this app keeps on the phone: photos, videos, other files, and how much each chat holds. */
class SavedActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var list: RecyclerView
    private lateinit var note: TextView
    private lateinit var tabs: TabRow

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = currentPalette()
        list = RecyclerView(this)
        note = label("", 15, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(12), dp(24), dp(12)) }
        tabs = TabRow(this, palette, SavedKind.entries.map { it.label } + "Chats", ::load)
        val content = column().apply {
            addView(tabs.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(note, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(FrameLayout(context).apply { addView(list) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, pageToolbar(palette, "Saved on This Phone"), content)
        tabs.show(savedInstanceState?.getInt(OPEN_TAB) ?: intent.getIntExtra(OPEN_TAB, 0))
    }

    override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); state.putInt(OPEN_TAB, tabs.open) }

    private fun load(tab: Int) {
        list.adapter = null
        note.text = "Looking\u2026"
        val kind = SavedKind.entries.getOrNull(tab)
        if (kind == null) app.repository.load({ it.savedChats() }) { if (tabs.open == tab && !isDestroyed) showChats(it) }
        else app.repository.load({ it.savedFiles(kind) }) { if (tabs.open == tab && !isDestroyed) showFiles(kind, it) }
    }

    private fun counted(count: Int, thing: String) = "%,d $thing".format(count) + if (count == 1) "" else "s"
    private fun sizeOf(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun showFiles(kind: SavedKind, files: List<SavedFile>) {
        note.text = if (files.isEmpty()) "Nothing here yet" else "%,d saved, %s".format(files.size, sizeOf(files.sumOf { it.attachment.size }))
        val isGrid = kind != SavedKind.OTHER
        list.layoutManager = if (isGrid) pictureLayout() else LinearLayoutManager(this)
        list.adapter = if (isGrid) PictureGrid(this, palette, files.map { it.attachment }) { showFileActions(files[it].attachment, files[it]) }
        else EntryAdapter(palette).apply { show(files.map { fileEntry(it, palette) }) }
    }

    private fun showChats(chats: List<SavedChat>) {
        note.text = "${counted(chats.sumOf { it.messageCount }, "message")} in ${counted(chats.size, "chat")}"
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = EntryAdapter(palette).apply { show(chats.map(::chatEntry)) }
    }

    private fun chatEntry(saved: SavedChat): ListEntry {
        val chat = saved.chat
        val files = if (saved.fileCount == 0) "" else ", ${counted(saved.fileCount, "file")} (${sizeOf(saved.fileBytes)})"
        return ListEntry(
            chat.name.ifEmpty { "Unknown" }, counted(saved.messageCount, "message") + files, isSelected = false,
            drawAvatar = { app.avatars.show(it, chat.name, app.settings.avatarColor(chat.id, chat.name), app.contacts.find(chat.addressKey).takeIf { !chat.isGroup }) },
            onHold = { if (saved.fileCount > 0) startActivity(ChatMediaActivity.intent(this, chat.id)) }, onTap = { startActivity(ThreadActivity.intent(this, chat.id)) },
        )
    }

    companion object {
        private const val OPEN_TAB = "tab"
        fun chatsIntent(context: Context): Intent = Intent(context, SavedActivity::class.java).putExtra(OPEN_TAB, SavedKind.entries.size)
    }
}

/** Behind holding a saved photo or file. With [saved], it also leads to the message it came with. */
fun Activity.showFileActions(attachment: Attachment, saved: SavedFile? = null) {
    if (attachment.path.isEmpty()) return openAttachment(attachment)
    val title = attachment.kindLabel + saved?.chatName?.takeIf { it.isNotEmpty() }?.let { " from $it" }.orEmpty()
    showActions(title, listOfNotNull(
        BarAction(R.drawable.ic_select, "Open") { openAttachment(attachment) },
        saved?.let { BarAction(R.drawable.ic_message_line, "Go to its message") {
            app.repository.load({ store -> store.message(attachment.messageId) }) { message ->
                if (!isDestroyed) startActivity(ThreadActivity.intent(this, it.conversationId, message))
            }
        } },
        BarAction(R.drawable.ic_share, "Share") { shareFile(attachment) },
        if (attachment.isImage || attachment.isVideo) BarAction(R.drawable.ic_album, "Save to gallery") { MessageActions(this).saveToGallery(listOf(attachment)) } else null,
    ))
}

fun Activity.fileEntry(file: SavedFile, palette: Palette): ListEntry {
    val details = listOf(file.chatName, Formatter.formatShortFileSize(this, file.attachment.size), shortTime(file.sentAt, System.currentTimeMillis()))
    return ListEntry(
        file.attachment.name.ifEmpty { file.attachment.kindLabel }, details.filter { it.isNotEmpty() }.joinToString(" \u2022 "), isSelected = false,
        drawAvatar = { it.showInCircle(file.attachment.name.substringAfterLast('.', "").take(4).uppercase().ifEmpty { "FILE" }, 11f, palette) },
        onHold = { showFileActions(file.attachment, file) }, onTap = { openAttachment(file.attachment) },
    )
}

/** In place of a contact's picture. */
fun TextView.showInCircle(shown: String, sizeSp: Float, palette: Palette) {
    tag = null // a picture still loading must not take its place
    text = shown
    textSize = sizeSp
    setTextColor(palette.onAccent)
    background = ovalShape(palette.accent)
}
