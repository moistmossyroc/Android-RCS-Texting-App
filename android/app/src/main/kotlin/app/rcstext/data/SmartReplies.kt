package app.rcstext.data

import android.content.Context
import app.rcstext.model.Message
import app.rcstext.utils.EventLog
import app.rcstext.utils.answerable
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.smartreply.SmartReply
import com.google.mlkit.nl.smartreply.TextMessage

/** Short answers that fit the newest messages, thought up on this phone. English only, that is all Google's kit knows. Waits, so not on the main thread. */
fun suggestReplies(context: Context, messages: List<Message>): List<String> {
    val recent = answerable(messages, System.currentTimeMillis())
    if (recent.isEmpty()) return emptyList()
    return runCatching {
        MlKitStart.ensure(context)
        val talk = recent.map { if (it.isIncoming) TextMessage.createForRemoteUser(it.text, it.sentAt, it.senderName.ifEmpty { "them" }) else TextMessage.createForLocalUser(it.text, it.sentAt) }
        SmartReply.getClient().use { client -> Tasks.await(client.suggestReplies(talk)).suggestions.map { it.text } }
    }.onFailure { EventLog.addError("suggesting replies", it) }.getOrDefault(emptyList())
}
