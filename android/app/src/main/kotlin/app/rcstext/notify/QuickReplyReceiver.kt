package app.rcstext.notify

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.rcstext.app
import app.rcstext.utils.copyText

/** Sends a reply typed straight into the notification. */
class QuickReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == COPY) return context.copyText(intent.getStringExtra(EXTRA_TEXT).orEmpty(), intent.getBooleanExtra(EXTRA_SECRET, false))
        if (intent.action == SEND_AS_SMS) {
            context.app.repository.sendCopyAsSms(intent.getStringExtra(EXTRA_MESSAGE).orEmpty())
            return context.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_NOTIFICATION, 0))
        }
        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION) ?: return
        if (intent.action == MARK_READ) context.app.repository.markRead(listOf(conversationId))
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_TEXT)?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) context.app.repository.send(conversationId, text)
        context.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_NOTIFICATION, 0))
    }

    companion object {
        const val COPY = "app.rcstext.COPY"
        const val SEND_AS_SMS = "app.rcstext.SEND_AS_SMS"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SECRET = "secret"
        const val MARK_READ = "app.rcstext.MARK_READ"
        const val EXTRA_CONVERSATION = "conversation"
        const val EXTRA_NOTIFICATION = "notification"
        const val REPLY_TEXT = "reply"
    }
}
