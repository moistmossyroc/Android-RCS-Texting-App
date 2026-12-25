package app.rcstext.utils

import app.rcstext.model.Message

private const val ANSWERED_LATEST_MS = 2 * 24 * 3_600_000L
private const val LOOKS_AT = 10

/** The end of a chat when its newest message is one a person might answer in a few words, else nothing. */
fun answerable(messages: List<Message>, now: Long): List<Message> {
    val newest = messages.lastOrNull() ?: return emptyList()
    if (!newest.isIncoming || newest.isSystem || newest.text.isBlank() || now - newest.sentAt > ANSWERED_LATEST_MS || findCode(newest.text) != null) return emptyList()
    return messages.takeLast(LOOKS_AT).filter { !it.isSystem && it.text.isNotBlank() }
}
