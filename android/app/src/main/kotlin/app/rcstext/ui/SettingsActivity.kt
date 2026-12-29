package app.rcstext.ui

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import app.rcstext.notify.ChatsWidget
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.TRASH_DAYS
import app.rcstext.notify.PictureTextJob
import app.rcstext.model.MessageTrace
import app.rcstext.utils.countOf
import app.rcstext.utils.fullTime

/** The same sections, names and order as Textra's settings, followed by what only this app has. */
class SettingsActivity : Activity() {
    private val settings by lazy { app.settings }
    private var shownVersion = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownVersion = settings.version
        val page = SettingsPage(this, "Settings")
        page.addGeneral()
        page.section("Customize")
        page.row("Customize Look", summary = "Colors, font and bubble styles.") { open(LookSettingsActivity::class.java) }
        page.row("Themes", summary = "Ready-made looks, and your own.") { open(ThemesActivity::class.java) }
        page.row("Customize Notifications", summary = "Quick reply, buttons, vibration and privacy.") { open(NotificationSettingsActivity::class.java) }
        page.row("Home Screen Widget", summary = "Pinned and recent chats, and what is unread.") {
            val widgets = AppWidgetManager.getInstance(this)
            if (!widgets.isRequestPinAppWidgetSupported || !widgets.requestPinAppWidget(ComponentName(this, ChatsWidget::class.java), null, null)) showToast("Hold an empty spot on your home screen, then Widgets")
        }
        page.switch("Badge App Icon", settings.showBadge, "Let your launcher show new messages on the app icon.") {
            settings.showBadge = it
            app.notifier.applyAlertSettings(null)
        }
        page.section("Messaging")
        page.row("RCS", summary = "Read receipts, typing, photo size and colors.") { open(RcsSettingsActivity::class.java) }
        page.row("SMS", summary = "Character counter, accents and long texts.") { open(SmsSettingsActivity::class.java) }
        page.row("MMS", summary = "Auto save and picture size.") { open(MmsSettingsActivity::class.java) }
        page.addSims()
        page.addSending()
        page.section("Nuisance Control")
        page.row("Folders and Spam", summary = "Folders above the list, one-time codes and the spam filter.") { open(FilterSettingsActivity::class.java) }
        page.choice(
            "Unknown Contact Notifications", UnknownAlerts.entries, settings.unknownAlerts, { it.label },
            "What to do with notifications for contacts that are not in your address book.", { it.shortLabel },
        ) { settings.unknownAlerts = it }
        page.row("Blocklisted", summary = "A blocklisted chat is not shown in the chat list, and you are not notified when receiving messages. Google Messages still shows it.") {
            open(BlockedActivity::class.java)
        }
        page.section("Swipe Actions")
        page.choice("Swipe Right", SwipeAction.entries, settings.swipeRight, { it.label }, "Pull a chat aside, then tap the button that appears.") { settings.swipeRight = it }
        page.choice("Swipe Left", SwipeAction.entries, settings.swipeLeft, { it.label }, "Delete doesn't ask. You can undo it, and it stays in the trash for $TRASH_DAYS days.") { settings.swipeLeft = it }
        page.addMore()
        page.show(pageToolbar(currentPalette(), "Settings", BarAction(R.drawable.ic_search, "Search Settings") { open(SettingsSearchActivity::class.java) }))
    }

    private fun SettingsPage.addMore() {
        section("More Stuff")
        switch("Quick Compose", settings.quickCompose, "Start a message from the pull-down Notification Drawer.") {
            settings.quickCompose = it
            app.notifier.showQuickCompose()
        }
        switch("Suggest Replies", settings.suggestsReplies, "Up to three short answers above the text field. Thought up on this phone, in English only. A tap writes one, it is never sent by itself.") { settings.suggestsReplies = it }
        translationRows(this)
        switch("Mobile Contacts Only", settings.mobileContactsOnly, "When composing a new message, only show mobile contacts.") { settings.mobileContactsOnly = it }
    }

    override fun onStart() {
        super.onStart()
        if (shownVersion != settings.version) recreate() // the look was changed on the next page
    }

    private fun SettingsPage.addGeneral() {
        section("General")
        row("About", summary = AppVersion(this@SettingsActivity).details)
        row("Connection and Permissions", summary = "Pairing with Google Messages, notification access, battery and the log.") {
            open(SetupActivity::class.java)
        }
        row("Health", summary = "Whether messages come in on time, go out and are backed up, and the battery this app used.") { open(HealthActivity::class.java) }
        row("Changed Settings", summary = "Everything that isn't as it came, with a way back.") { open(ChangedSettingsActivity::class.java) }
        val saved = row("Saved on This Phone", summary = "Counting") { open(SavedActivity::class.java) }
        row("Backup", summary = "To your home computer, a folder, or one file.") { open(BackupActivity::class.java) }
        val words = row("Find Words in Pictures", if (settings.readsPictures) "On" else "Off", "Counting") {
            confirm(if (settings.readsPictures) "Stop reading pictures?" else "Read pictures?", "The words in your photos and screenshots can then be searched. They are read on this phone, while it charges, and stay on it.", if (settings.readsPictures) "Stop" else "Read") {
                settings.readsPictures = !settings.readsPictures
                PictureTextJob.schedule(this@SettingsActivity)
                recreate()
            }
        }
        app.repository.load({ it.pictureTextCounts() }) { (read, left) -> words.text = if (left == 0) "Search also looks in ${countOf(read, "picture")}." else "${countOf(read, "picture")} read, %,d to go. The rest follows while the phone charges.".format(left) }
        row("Chat Stats", summary = "Numbers about all your chats. Each chat has its own on its details page.") { startActivity(ChatStatsActivity.intent(this@SettingsActivity, null)) }
        row("Clean Up", summary = "Large files, copies, and what takes the most space.") { open(CleanUpActivity::class.java) }
        row("Trash", summary = "Deleted messages and chats, for $TRASH_DAYS days.") { open(TrashActivity::class.java) }
        row("Look for Missing Messages", summary = lastCheckLine()) { chooseCheck() }
        app.repository.load({ it.summary() to it.mediaSummary() }) { (messages, media) ->
            saved.text = "%,d messages, %,d of %,d photos and files (%s)".format(
                messages.messages, media.saved, media.total, Formatter.formatShortFileSize(this@SettingsActivity, media.savedBytes),
            )
            saved.visibility = View.VISIBLE
        }
    }

    private fun lastCheckLine(): String {
        val (time, found) = app.repository.lastCheck
        val hint = "Compares the SMS and MMS on this phone with this app. Runs once a day."
        return if (time == 0L) hint else "$hint Last time ${fullTime(time)}: " + when {
            found < 0 -> "${countOf(-found, "message")} may be missing, tap to look."
            found == 0 -> "nothing missing."
            else -> "${countOf(found, "message")} brought back."
        }
    }

    private fun chooseCheck() {
        val ranges = listOf("The last month" to 31L, "The last year" to 366L, "Everything on this phone" to 100_000L)
        choose("How far back?", ranges.map { it.first }, -1) { index ->
            showToast("Looking")
            val since = (System.currentTimeMillis() - ranges[index].second * 86_400_000L).coerceAtLeast(0)
            app.repository.findMissing(since) { missing -> if (!isDestroyed) showMissing(missing) }
        }
    }

    /** Says what they are before anything is added. */
    private fun showMissing(missing: List<MessageTrace>?) {
        if (missing == null) return showToast("That didn't work")
        if (missing.isEmpty()) { app.repository.noteCheck(0, isSure = true); recreate(); return showText("Nothing missing", "Every message is here.") }
        val text = "${countOf(missing.count { it.isIncoming }, "received message")} and ${countOf(missing.count { !it.isIncoming }, "sent message")}, from " +
            "${fullTime(missing.minOf { it.sentAt })} to ${fullTime(missing.maxOf { it.sentAt })}. They go into their chats at the time they were sent."
        confirm("${countOf(missing.size, "message")} missing", text, "Bring back") { app.repository.recover(missing) { count -> if (!isDestroyed) { recreate(); showToast("${countOf(count, "message")} brought back") } } }
    }

    private fun SettingsPage.addSims() {
        val sims = app.repository.sims
        section("SIM")
        if (!sims.canRead()) {
            row("Choose SIM", summary = "Tap to let this app see your SIMs.") { askForSims() }
            return
        }
        choice(
            "Send From", listOf(0) + sims.all.map { it.id }, settings.defaultSim, { id -> sims.find(id)?.let { "${it.number}  ${it.name}" } ?: "Whichever each chat uses" },
            "For every chat without a SIM of its own.", { sims.find(it)?.name ?: "Per chat" },
        ) { settings.defaultSim = it }
        sims.googleSims.filter { it.phone.isNotEmpty() }.forEach { sim ->
            val options = { showOwnNumberActions(sim.name, sim.phone) }
            row("Your Mobile Number", sim.name, readableNumber(sim.phone) + "\nHold to copy or share", onHold = options, onClick = options)
        }
        switch("Only Send From the Chosen SIM", settings.onlyChosenSim, "If it isn't available you are told, and nothing goes out from the other one.") { settings.onlyChosenSim = it }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        app.repository.sims.refresh()
        recreate()
    }

    private fun SettingsPage.addSending() {
        section("Sending")
        switch("Send using Enter", settings.sendWithEnter) { settings.sendWithEnter = it }
        choice("Send Delay", SEND_DELAYS, settings.sendDelaySeconds, ::sendDelayLabel, "Tap a message while it waits to take it back.") {
            settings.sendDelaySeconds = it
        }
        row("Signatures", summary = settings.signature) {
            askText("Signature", settings.signature) { settings.signature = it; recreate() }
        }
        row("Templates", summary = "Texts you send often. In a chat they are behind the plus.") { editTemplates() }
        switch("Play Sent Sound", settings.playSentSound) { settings.playSentSound = it }
        switch("Play Received Sound", settings.playReceivedSound, "For messages that come in while you have their chat open.") { settings.playReceivedSound = it }
        switch("Close Keyboard after Sending", settings.closeKeyboardAfterSending) { settings.closeKeyboardAfterSending = it }
    }

    private fun open(screen: Class<out Activity>) = startActivity(Intent(this, screen))
}

val SEND_DELAYS = List(10) { it }
fun sendDelayLabel(seconds: Int) = when (seconds) { 0 -> "No Delay"; 1 -> "1 second"; else -> "$seconds seconds" }
