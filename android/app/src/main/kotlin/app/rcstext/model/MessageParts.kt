package app.rcstext.model

/** One thing in a message that can be selected by itself: a file, or its text. */
data class MessagePart(val messageId: String, val position: Int) {
    companion object { const val TEXT = -1 }
}

fun Message.parts(): List<MessagePart> =
    attachments.map { MessagePart(id, it.position) } + if (text.isNotEmpty() || attachments.isEmpty()) listOf(MessagePart(id, MessagePart.TEXT)) else emptyList()

/** The same message with only the parts that [isWanted] keeps. */
fun Message.keepParts(isWanted: (MessagePart) -> Boolean): Message = copy(
    text = if (isWanted(MessagePart(id, MessagePart.TEXT))) text else "",
    attachments = attachments.filter { isWanted(MessagePart(id, it.position)) },
)

/** A message of which some or all [parts] were chosen. */
class PickedMessage(val message: Message, val parts: Set<MessagePart>) {
    val isWhole: Boolean = parts.containsAll(message.parts())
    /** Only what was chosen. */
    val chosen: Message = if (isWhole) message else message.keepParts { it in parts }
}

/** [part] null is all of it. */
fun Message.picked(part: MessagePart? = null) = PickedMessage(this, if (part == null) parts().toSet() else setOf(part))

fun pickedFrom(messages: List<Message>, selected: Set<MessagePart>): List<PickedMessage> = messages.mapNotNull { message ->
    message.parts().filterTo(HashSet()) { it in selected }.takeIf { it.isNotEmpty() }?.let { PickedMessage(message, it) }
}
