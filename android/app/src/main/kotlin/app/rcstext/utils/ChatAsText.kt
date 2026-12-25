package app.rcstext.utils

import app.rcstext.model.Message

/** A whole chat as plain text, for sharing or printing. Files are only named. */
fun chatAsText(name: String, messages: List<Message>): String = buildString {
    append(name).append("\n")
    messages.filter { it.isInExports }.forEach { message ->
        val sender = if (message.isSystem) "" else if (message.isIncoming) message.senderName.ifEmpty { name } + ": " else "Me: "
        val files = message.attachments.map { "[${it.kindLabel}${if (it.name.isEmpty()) "" else " ${it.name}"}]" }
        append("\n").append(fullTime(message.sentAt)).append("  ").append(sender).append((listOf(message.text) + files).filter { it.isNotEmpty() }.joinToString(" "))
    }
    append("\n")
}
