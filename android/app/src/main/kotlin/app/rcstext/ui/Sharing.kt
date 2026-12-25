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
import app.rcstext.utils.chatAsText
import app.rcstext.utils.readContactCard
import java.io.File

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

/** As a text file, for mail or any other app. */
fun Activity.shareChat(chat: Conversation) = app.repository.load({ store ->
    val folder = File(cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
    File(folder, "Chat with ${chat.name.replace(Regex("[^\\p{L}\\p{N} +()-]"), "").trim().take(60)}.txt").apply { writeText(chatAsText(chat.name, store.messages(chat.id, Int.MAX_VALUE))) }
}) { file ->
    val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
    try {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    } catch (_: ActivityNotFoundException) { showToast("No app can take this") }
}

fun Activity.showContactCard(attachment: Attachment) {
    val card = runCatching { readContactCard(File(mediaFolder(this), attachment.path).readText()) }.getOrNull() ?: return openElsewhere(attachment)
    showActions(card.name.ifEmpty { "Contact" }, (card.numbers + card.emails).map { address ->
        BarAction(if ('@' in address) R.drawable.ic_message_line else R.drawable.ic_call, readableNumber(address)) { showNumberActions(address) }
    } + BarAction(R.drawable.ic_group, "Add to contacts") { openElsewhere(attachment) })
}
