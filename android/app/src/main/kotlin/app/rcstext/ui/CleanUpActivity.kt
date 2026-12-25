package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.TRASH_DAYS
import app.rcstext.model.MessagePart
import app.rcstext.model.PickedMessage
import app.rcstext.model.SavedFile
import app.rcstext.utils.FileCopies
import app.rcstext.utils.countOf
import app.rcstext.utils.shortTime

private const val LARGE_BYTES = 5_000_000L

/** What takes up space, and ways to get some back. */
class CleanUpActivity : Activity() {
    private var copies: List<FileCopies>? = null
    private lateinit var copiesHint: TextView
    private lateinit var largeHint: TextView
    private lateinit var trashHint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = SettingsPage(this, "Clean Up")
        page.section("Loses Nothing")
        copiesHint = page.row("Copies", summary = "Looking\u2026") { confirmMerge() }
        page.section("Your Choice")
        largeHint = page.row("Large Videos and Files", summary = "Looking\u2026") { startActivity(Intent(this, LargeFilesActivity::class.java)) }
        page.row("Space per Chat", summary = "The largest first. Tap a chat to open it, hold it to see its photos.") { startActivity(SavedActivity.chatsIntent(this)) }
        trashHint = page.row("Trash", summary = "Looking\u2026") { startActivity(Intent(this, TrashActivity::class.java)) }
        page.show()
        findCopies()
    }

    override fun onStart() {
        super.onStart()
        app.repository.load({ it.largeFiles(LARGE_BYTES) to it.trashBytes() }) { (large, trash) ->
            largeHint.text = if (large.isEmpty()) "Nothing over ${sizeOf(LARGE_BYTES)}" else "${countOf(large.size, "file")} over ${sizeOf(LARGE_BYTES)}, ${sizeOf(large.sumOf { it.attachment.size })} together"
            trashHint.text = if (trash == 0L) "No photos or files in it" else "${sizeOf(trash)} of photos and files. Free again once the trash is emptied, by you or after $TRASH_DAYS days."
        }
    }

    private fun sizeOf(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun findCopies() = app.repository.findCopies { found ->
        copies = found
        copiesHint.text = if (found.isEmpty()) "No photo or file is stored twice" else "${countOf(found.sumOf { it.extra.size }, "file")} stored more than once, ${sizeOf(found.sumOf { it.bytes })}. Tap to store each only once."
    }

    private fun confirmMerge() {
        val found = copies?.takeIf { it.isNotEmpty() } ?: return
        confirm("Store each only once?", "Frees ${sizeOf(found.sumOf { it.bytes })}. Every message keeps its photo or file.", "Clean up") {
            copies = null
            copiesHint.text = "Cleaning up\u2026"
            app.repository.mergeCopies(found) { if (!isDestroyed) { showToast("${sizeOf(found.sumOf { it.bytes })} freed"); findCopies() } }
        }
    }
}

/** The largest first. Tap to choose, hold to open. */
class LargeFilesActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var adapter: EntryAdapter
    private lateinit var note: TextView
    private lateinit var emptyText: View
    private var files: List<SavedFile> = emptyList()
    private val chosen = LinkedHashSet<MessagePart>()
    private val clearOnBack = OnBackInvokedCallback { chosen.clear(); show() }
    private var isBackOurs = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = currentPalette()
        adapter = EntryAdapter(palette, Thumbnails(this))
        note = label("", 14, palette.dimText).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }
        emptyText = label("Nothing large here", 16, palette.dimText).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        val content = column().apply {
            addView(note)
            addView(FrameLayout(context).apply {
                addView(RecyclerView(context).apply { layoutManager = LinearLayoutManager(context); adapter = this@LargeFilesActivity.adapter; itemAnimator = null })
                addView(emptyText)
            }, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, pageToolbar(palette, "Large Files", BarAction(R.drawable.ic_delete, "Delete the chosen files", ::confirmDelete)), content)
        reload()
    }

    private fun reload() = app.repository.load({ it.largeFiles(LARGE_BYTES) }) { files = it; show() }
    private fun partOf(file: SavedFile) = MessagePart(file.attachment.messageId, file.attachment.position)
    private fun sizeOf(some: List<SavedFile>) = Formatter.formatShortFileSize(this, some.sumOf { it.attachment.size })

    private fun show() {
        chosen.retainAll(files.mapTo(HashSet(), ::partOf))
        val picked = files.filter { partOf(it) in chosen }
        note.text = if (picked.isEmpty()) "Tap to choose, hold to open." else "${countOf(picked.size, "file")} chosen, ${sizeOf(picked)}"
        emptyText.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        note.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        adapter.show(files.map(::entry))
        takeBack(chosen.isNotEmpty())
    }

    private fun takeBack(isNeeded: Boolean) {
        if (isNeeded == isBackOurs) return
        isBackOurs = isNeeded
        if (isNeeded) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, clearOnBack)
        else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(clearOnBack)
    }

    private fun entry(file: SavedFile): ListEntry {
        val part = partOf(file)
        val usual = fileEntry(file, palette)
        val isPicture = file.attachment.isImage || file.attachment.isVideo
        return ListEntry(
            sizeOf(listOf(file)), listOf(file.chatName, file.attachment.name.ifEmpty { file.attachment.kindLabel }, shortTime(file.sentAt, System.currentTimeMillis())).filter { it.isNotEmpty() }.joinToString(" \u2022 "),
            isSelected = part in chosen, drawAvatar = usual.drawAvatar, onHold = { openAttachment(file.attachment) }, picture = file.attachment.takeIf { isPicture },
        ) { if (!chosen.remove(part)) chosen += part; show() }
    }

    private fun confirmDelete() {
        val picked = files.filter { partOf(it) in chosen }
        if (picked.isEmpty()) return showToast("Tap the files you don't need first")
        confirm("Delete ${countOf(picked.size, "file")}?", "They go to the trash for $TRASH_DAYS days. Their ${sizeOf(picked)} are free again once the trash is emptied. Any text sent with them stays.", "Delete") {
            app.repository.load({ store -> picked.groupBy { it.attachment.messageId }.mapNotNull { (id, some) -> store.message(id)?.let { PickedMessage(it, some.mapTo(HashSet(), ::partOf)) } } }) { messages ->
                val undo = app.repository.delete(messages)
                files = files - picked.toSet()
                show()
                showToast("In the trash", "UNDO") { undo(); reload() }
            }
        }
    }
}
