package app.rcstext.ui

import android.app.Activity
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.view.View
import androidx.core.content.FileProvider
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.copyToGallery
import app.rcstext.data.TRASH_DAYS
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.Message
import app.rcstext.model.PickedMessage
import app.rcstext.utils.fullTime
import java.io.File
import java.util.concurrent.Executors

/** Copying and picked files are handled here, off the main thread and one at a time. */
val fileThread = Executors.newSingleThreadExecutor()!!

fun Activity.openSafely(target: Intent) {
    try { startActivity(target) } catch (_: ActivityNotFoundException) { showToast("No app can open this") }
}

fun Activity.uriFor(file: Attachment): Uri = FileProvider.getUriForFile(this, "$packageName.files", File(mediaFolder(this), file.path))

fun Activity.shareFile(attachment: Attachment) = openSafely(Intent.createChooser(
    Intent(Intent.ACTION_SEND).setType(attachment.mimeType).putExtra(Intent.EXTRA_STREAM, uriFor(attachment)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
))

/** What a delete question must say. */
fun inTrash() = "You can put it back for $TRASH_DAYS days."

/** Photos and videos open in this app, out of the [picture] that was tapped. Only other files need another app. */
fun Activity.openAttachment(attachment: Attachment, picture: View? = null) {
    if (attachment.isImage || attachment.isVideo) {
        val growing = picture?.takeIf { app.settings.smoothMotion }?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }
        return startActivity(ViewerActivity.intent(this, attachment), growing)
    }
    if (attachment.path.isEmpty()) {
        app.repository.saveNow(attachment)
        return showToast(if (attachment.sourceId.isEmpty()) "Google Messages doesn't have this file" else "Saving it now")
    }
    when {
        attachment.isAudio -> playAudio(attachment)
        attachment.isContact -> showContactCard(attachment)
        else -> openElsewhere(attachment)
    }
}

fun Activity.openElsewhere(attachment: Attachment) =
    openSafely(Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(attachment), attachment.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

/** What can be done with one or more messages, from the popup as well as the selection bar. */
class MessageActions(private val activity: Activity) {
    private fun filesOf(messages: List<Message>) = messages.flatMap { it.attachments }.filter { it.path.isNotEmpty() }
    private fun textOf(messages: List<Message>) = messages.map { it.text }.filter { it.isNotEmpty() }.joinToString("\n")

    fun copy(messages: List<Message>) =
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("messages", textOf(messages)))

    fun forward(messages: List<Message>) = activity.startActivity(
        Intent(activity, NewChatActivity::class.java).putShared(textOf(messages), filesOf(messages).map(activity::uriFor)),
    )

    fun share(messages: List<Message>) {
        val text = textOf(messages)
        val files = filesOf(messages)
        val uris = ArrayList(files.map(activity::uriFor))
        val send = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND)
            .setType(files.map { it.mimeType }.distinct().singleOrNull() ?: if (files.isEmpty()) "text/plain" else "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (text.isNotEmpty()) send.putExtra(Intent.EXTRA_TEXT, text)
        if (uris.size > 1) send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        uris.singleOrNull()?.let { send.putExtra(Intent.EXTRA_STREAM, it) }
        activity.startActivity(Intent.createChooser(send, null))
    }

    private fun deleteTitle(picked: List<PickedMessage>): String {
        val count = picked.sumOf { it.parts.size }
        val single = picked.singleOrNull()?.takeIf { !it.isWhole && count == 1 }?.chosen
        return when {
            single != null -> "Delete this ${single.attachments.firstOrNull()?.kindLabel?.lowercase() ?: "text"}?"
            picked.any { !it.isWhole } -> "Delete $count items?"
            picked.size == 1 -> "Delete this message?"
            else -> "Delete ${picked.size} messages?"
        }
    }

    fun confirmDelete(picked: List<PickedMessage>, onDeleted: () -> Unit) = with(activity) {
        val messages = picked.map { it.message }
        if (messages.any { it.isLocked }) return@with showToast("To delete locked messages, unlock them first")
        val what = if (picked.all { it.isWhole }) "Goes to the trash with any photos and files. " else "Goes to the trash. The rest of the message stays. "
        confirm(deleteTitle(picked), what + inTrash(), "Delete") {
            val undo = app.repository.delete(picked)
            onDeleted()
            showToast("In the trash", "UNDO", undo)
        }
    }

    fun showInfo(message: Message) = with(activity) {
        val lines = listOfNotNull(
            "Type: " + if (message.conversationId == Conversation.NOTES_ID) "Note, only in this app" else if (message.isRcs) "RCS" else if (message.attachments.isEmpty()) "SMS" else "MMS",
            app.repository.sims.find(message.simId)?.let { "SIM: ${it.number} ${it.name}" },
            "From: ${message.senderName}".takeIf { message.isIncoming && message.senderName.isNotEmpty() },
            "Sent: ${fullTime(message.sentEarlierAt)}".takeIf { message.sentEarlierAt > 0 },
            (if (message.isIncoming) "Received: " else "Sent: ") + fullTime(message.sentAt),
            "Status: ${message.status.label}".takeIf { message.status.label.isNotEmpty() },
            "Files: ${message.attachments.size}, ${Formatter.formatShortFileSize(this, message.attachments.sumOf { it.size })}"
                .takeIf { message.attachments.isNotEmpty() },
        )
        showText("Message info", lines.joinToString("\n"))
    }

    /** Everything that doesn't fit on the bar. */
    fun showMore(picked: List<PickedMessage>, onReact: (() -> Unit)?, onDone: () -> Unit) {
        val repository = activity.app.repository
        val messages = picked.map { it.message }
        val chosen = picked.map { it.chosen }
        val ids = messages.map { it.id }
        val single = messages.singleOrNull()
        val lock = !messages.all { it.isLocked }
        val turnOff = !messages.all { it.isSyncOff }
        val pictures = filesOf(chosen).filter { it.isImage || it.isVideo }
        val options = buildList {
            fun item(icon: Int, name: String, action: () -> Unit) = add(BarAction(icon, name) { onDone(); action() })
            if (onReact != null) item(R.drawable.ic_react, "React", onReact)
            if (chosen.any { it.text.isNotEmpty() }) item(R.drawable.ic_copy, "Copy") { copy(chosen) }
            if (chosen.any { it.text.isNotBlank() }) item(R.drawable.ic_speaker, "Read aloud") { activity.readAloud(chosen.sortedBy { it.sentAt }) }
            if (single != null && !single.isUnsent) item(R.drawable.ic_schedule, "Remind me") { activity.chooseReminder(single) }
            if (single != null && !single.isUnsent) item(R.drawable.ic_pin, "Pin to the top") { activity.choosePinTime(single) }
            item(R.drawable.ic_lock, if (lock) "Lock" else "Unlock") { repository.setLocked(ids, lock) }
            if (pictures.isNotEmpty()) item(R.drawable.ic_album, "Save to gallery") { saveToGallery(pictures) }
            if (single != null && !single.isIncoming) item(R.drawable.ic_send, "Send as new") { repository.send(single.conversationId, chosen.single().text, filesOf(chosen)) }
            item(if (turnOff) R.drawable.ic_sync_off else R.drawable.ic_sync, if (turnOff) "Don't sync" else "Sync") { repository.setMessagesSyncOff(ids, turnOff) }
            if (single != null) item(R.drawable.ic_info, "Show info") { showInfo(single) }
        }
        activity.showMenu(options)
    }

    fun saveToGallery(files: List<Attachment>) = with(activity) {
        fileThread.execute {
        val saved = files.count { copyToGallery(activity, it) }
        runOnUiThread { showToast(if (saved == files.size) "Saved to gallery" else "Saved $saved of ${files.size}") }
    }
    }

}
