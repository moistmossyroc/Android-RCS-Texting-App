package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import app.rcstext.app
import app.rcstext.data.TRASH_DAYS

/** Folders, one-time codes and the spam filter. */
class FilterSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val page = SettingsPage(this, "Folders and Spam")
        page.section("Chat List")
        page.switch("Folders above the List", settings.showFolders, "All, Unread, Needs reply and your own folders. Hold a chat, then More, to put it in one.") { settings.showFolders = it }
        page.section("Codes")
        page.switch("Keep Codes out of All", settings.keepCodesOut, "Senders that only send one-time codes then only show under Codes and Unread. They still alert.") { settings.keepCodesOut = it }
        page.switch("Delete Codes after a Day", settings.deleteCodesSince > 0, "Only codes that come in from now on. They stay in the trash for $TRASH_DAYS days.") { settings.deleteCodesSince = if (it) System.currentTimeMillis() else 0 }
        page.section("Spam")
        page.switch("Spam Filter", settings.isSpamFilterOn, "Moves spam to its own folder, without an alert. Never your contacts, anyone you ever wrote to, or a one-time code.") { settings.isSpamFilterOn = it }
        if (settings.isSpamFilterOn) {
            page.switch("Everyone I Don't Know", settings.isEveryoneUnknownSpam, "Strict: also a first text from a delivery driver or a doctor's office.") { settings.isEveryoneUnknownSpam = it }
            if (!settings.isEveryoneUnknownSpam) page.row("Words", summary = settings.spamWords.joinToString(", ").ifEmpty { "None" }) {
                askText("Spam has these words, with commas between", settings.spamWords.joinToString(", ")) { typed ->
                    settings.spamWords = typed.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
                    recreate()
                }
            }
        }
        page.show()
    }
}
