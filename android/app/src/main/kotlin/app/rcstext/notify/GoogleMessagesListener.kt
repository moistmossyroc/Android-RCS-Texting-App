package app.rcstext.notify

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.rcstext.app
import app.rcstext.utils.EventLog
import app.rcstext.utils.isPairingNotice

/** The wake-up: Android runs this when Google Messages posts a notification, even if our app is closed. */
class GoogleMessagesListener : NotificationListenerService() {
    override fun onListenerConnected() {
        running = this
        EventLog.add("notification listener ready")
        hidePairingNotice()
    }

    override fun onListenerDisconnected() {
        running = null
        EventLog.add("notification listener disconnected")
    }

    override fun onDestroy() { running = null; super.onDestroy() }

    /** What Android puts in place of a text with a one-time code, in the phone's language. */
    private val hiddenText: String by lazy {
        val id = resources.getIdentifier("redacted_notification_message", "string", "android")
        if (id == 0) "Sensitive notification content hidden" else getString(id)
    }

    /** True when it was the notice about our own connection. One about a device we know nothing of stays. */
    private fun hideIfPairingNotice(posted: StatusBarNotification): Boolean {
        val extras = posted.notification.extras ?: return false
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (posted.packageName != GOOGLE_MESSAGES || !isPairingNotice(title, text)) return false
        if (!app.settings.hidePairingNotice || !app.repository.isPaired || !app.repository.wasJustConnected) return true
        if (posted.isClearable) cancelNotification(posted.key) else snoozeNotification(posted.key, SNOOZE_MS)
        EventLog.add("pairing notice hidden")
        return true
    }

    override fun onNotificationPosted(posted: StatusBarNotification) {
        if (hideIfPairingNotice(posted)) return
        if (posted.packageName != GOOGLE_MESSAGES || posted.notification.flags and IGNORED_FLAGS != 0) return
        val incoming = readMessage(posted.notification) ?: return
        val delay = System.currentTimeMillis() - posted.postTime
        if (!app.notifier.isNewFromGoogle(incoming.title, incoming.text, incoming.sentAt)) return
        EventLog.add("WAKE-UP: Google Messages notification, seen after $delay ms")

        val repository = app.repository
        if (incoming.text.isBlank()) { // still being downloaded, the real one follows
            EventLog.add("that one has no text yet")
            return repository.onWakeUp()
        }
        if (incoming.text == hiddenText) {
            EventLog.add("Android hid the text of that one")
            repository.showHiddenAlert(posted.postTime) { if (app.settings.hideGoogleNotifications) cancelNotification(posted.key) }
            return repository.onWakeUp()
        }
        repository.load({ store ->
            val chat = store.conversationTitled(incoming.title)
            Triple(chat, repository.sorter.isSpamAlert(chat, incoming.title, incoming.text), if (chat == null) store.isPrivateNamed(incoming.title) else store.isPrivate(chat.id))
        }) { (conversation, isSpam, isPrivate) ->
            if (isSpam) EventLog.add("spam, no alert")
            else if (conversation == null || (conversation.id != repository.openConversationId && !conversation.isSilent)) {
                val title = conversation?.name.orEmpty().ifEmpty { incoming.title } // maybe the user's own name for it
                app.notifier.show(
                    title, incoming.sender.takeIf { it.isNotEmpty() && it != incoming.title } ?: title, incoming.text, incoming.sentAt, conversation, isPrivate,
                )
            }
            if (app.settings.hideGoogleNotifications || isSpam || isPrivate) cancelNotification(posted.key)
        }
        repository.onWakeUp()
    }

    private class IncomingMessage(val title: String, val sender: String, val text: String, val sentAt: Long)

    @Suppress("DEPRECATION")
    private fun readMessage(notification: Notification): IncomingMessage? {
        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE) ?: "New message"
        val newest = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle
        if (newest == null) {
            if (notification.category != Notification.CATEGORY_MESSAGE) return null
            val text = extras.getCharSequence(Notification.EXTRA_TEXT) ?: return null
            return IncomingMessage(title.toString(), "", text.toString(), notification.`when`)
        }
        val sender = newest.getCharSequence("sender")
        if (sender == null && newest.get("sender_person") == null) return null // our own reply
        val text = newest.getCharSequence("text") ?: extras.getCharSequence(Notification.EXTRA_TEXT) ?: return null
        return IncomingMessage(
            title.toString(), sender?.toString().orEmpty(), text.toString(), newest.getLong("time", notification.`when`),
        )
    }

    companion object {
        @Volatile private var running: GoogleMessagesListener? = null // changed on the main thread only

        val isRunning: Boolean get() = running != null

        /** For a notice that was already there before we connected. */
        fun hidePairingNotice() {
            val listener = running ?: return
            runCatching { listener.activeNotifications?.forEach(listener::hideIfPairingNotice) }.onFailure { EventLog.addError("hiding the pairing notice", it) }
        }

        private const val SNOOZE_MS = 7 * 86_400_000L
        private const val GOOGLE_MESSAGES = "com.google.android.apps.messaging"
        private const val IGNORED_FLAGS = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT
    }
}
