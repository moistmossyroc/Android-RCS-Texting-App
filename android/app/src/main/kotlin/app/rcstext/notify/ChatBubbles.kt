package app.rcstext.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.LocusId
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.ui.BubbleActivity
import app.rcstext.ui.ThreadActivity
import app.rcstext.utils.EventLog

/** Lets a chat float over other apps. Android draws the bubble, and the user decides in its settings whether it may. */
class ChatBubbles(private val context: Context) {
    private val shortcuts = context.getSystemService(ShortcutManager::class.java)
    val isAllowed: Boolean get() = context.getSystemService(NotificationManager::class.java).bubblePreference != NotificationManager.BUBBLE_PREFERENCE_NONE

    /** With [isOpen] the bubble opens at once, without an alert. Android only does that while this app is in use. */
    fun addTo(alert: Notification.Builder, chat: Conversation, isOpen: Boolean = false) {
        EventLog.catching("making a bubble") {
            val name = chat.name.ifEmpty { "Unknown" }
            val icon = Icon.createWithBitmap(context.app.avatars.pictureOf(chat, sizeDp = 96))
            // Android only takes a bubble for a chat it knows by a shortcut like this.
            shortcuts.pushDynamicShortcut(
                ShortcutInfo.Builder(context, chat.id).setShortLabel(name).setLongLabel(name).setIcon(icon).setLongLived(true).setLocusId(LocusId(chat.id))
                    .setPerson(Person.Builder().setName(name).setIcon(icon).setKey(chat.id).build())
                    .setIntent(ThreadActivity.intent(context, chat.id).setAction(Intent.ACTION_VIEW)).build(),
            )
            val open = PendingIntent.getActivity(context, chat.id.hashCode(), ThreadActivity.intent(context, chat.id, screen = BubbleActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            alert.setShortcutId(chat.id).setLocusId(LocusId(chat.id))
                .setBubbleMetadata(Notification.BubbleMetadata.Builder(open, icon).setDesiredHeight(HEIGHT_DP).setAutoExpandBubble(isOpen).setSuppressNotification(isOpen).build())
        }
    }

    /** For chats that were locked or deleted: their names would stay behind in the home screen's menu. */
    fun forget(chatIds: List<String>) { EventLog.catching("taking bubbles away") { shortcuts.removeLongLivedShortcuts(chatIds) } }

    private companion object { const val HEIGHT_DP = 640 }
}
