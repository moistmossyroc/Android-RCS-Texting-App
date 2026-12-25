package app.rcstext.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.core.content.FileProvider
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.Message
import app.rcstext.utils.EventLog
import app.rcstext.utils.chatAsText
import app.rcstext.utils.readContactCard
import java.io.File
import kotlin.concurrent.thread

/** Puts the chat on the home screen. The phone's own question comes first. */
fun Activity.addToHomeScreen(chat: Conversation) {
    val shortcuts = getSystemService(ShortcutManager::class.java)
    if (!shortcuts.isRequestPinShortcutSupported) return showToast("Your home screen app doesn't take shortcuts")
    app.repository.load({ app.avatars.pictureOf(chat, sizeDp = 96) }) { picture ->
        val name = chat.name.ifEmpty { "Unknown" }
        shortcuts.requestPinShortcut(ShortcutInfo.Builder(this, chat.id).setShortLabel(name).setLongLabel(name).setIcon(Icon.createWithBitmap(picture))
            .setIntent(ThreadActivity.intent(this, chat.id).setAction(Intent.ACTION_VIEW)).build(), null)
    }
}

fun Activity.shareChat(chat: Conversation) = showActions("Share this chat", listOf(
    BarAction(R.drawable.ic_file, "As a text file") { makeAndShare(chat, "txt", "text/plain", since = 0) { messages, file -> file.writeText(chatAsText(chat.name, messages)) } },
    BarAction(R.drawable.ic_album, "As a PDF with photos") {
        val ranges = listOf("The last month" to 31L, "The last year" to 366L, "Everything" to 0L)
        choose("How far back?", ranges.map { it.first }, -1) { index ->
            val since = ranges[index].second.let { days -> if (days == 0L) 0 else System.currentTimeMillis() - days * 86_400_000L }
            makeAndShare(chat, "pdf", "application/pdf", since) { messages, file -> file.outputStream().buffered().use { ChatPdf(this, chat.name).write(messages, chat.isGroup, it) } }
        }
    },
))

/** On a thread of its own: a long chat takes a while, and the rest of the app goes on meanwhile. */
private fun Activity.makeAndShare(chat: Conversation, ending: String, mime: String, since: Long, write: (List<Message>, File) -> Unit) = app.repository.load({ store ->
    store.messages(chat.id, if (since == 0L) Int.MAX_VALUE else store.countSince(chat.id, since))
}) { messages ->
    if (messages.isEmpty()) return@load showToast("No messages in that time")
    showToast("Making the file")
    thread {
        val file = runCatching {
            val folder = File(cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
            File(folder, "Chat with ${chat.name.replace(Regex("[^\\p{L}\\p{N} +()-]"), "").trim().take(60)}.$ending").also { write(messages, it) }
        }.onFailure { EventLog.addError("making a file of a chat", it) }.getOrNull()
        runOnUiThread { if (!isDestroyed) { if (file == null) showToast("That didn't work") else shareMade(file, mime) } }
    }
}

private fun Activity.shareMade(file: File, mime: String) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
    try {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    } catch (_: ActivityNotFoundException) { showToast("No app can take this") }
}

fun Activity.showContactCard(attachment: Attachment) {
    val card = runCatching { readContactCard(File(mediaFolder(this), attachment.path).readText()) }.getOrNull() ?: return openElsewhere(attachment)
    showActions(card.name.ifEmpty { "Contact" }, (card.numbers + card.emails).map { address ->
        BarAction(if ('@' in address) R.drawable.ic_message_line else R.drawable.ic_call, readableNumber(address)) { showNumberActions(address) }
    } + BarAction(R.drawable.ic_group, "Add to contacts") { openElsewhere(attachment) })
}
