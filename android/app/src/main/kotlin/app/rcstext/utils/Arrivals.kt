package app.rcstext.utils

import app.rcstext.model.Conversation
import app.rcstext.model.Message

/** More at once is a chat being loaded, not messages coming in. */
private const val MOST_ARRIVALS = 3

/**
 * How many messages at the end of [now] just came in or were just written. A sent message goes on under other ids, first
 * the phone's and then Google's, and must not count again.
 */
fun countArrivals(before: List<Message>, now: List<Message>): Int {
    if (before.isEmpty()) return 0
    val known = before.takeLast(MOST_ARRIVALS * 10).mapTo(HashSet()) { it.id }
    val count = now.takeLastWhile { it.id !in known && (it.isIncoming || it.isUnsent && !it.isSentByPhone || it.conversationId == Conversation.NOTES_ID) }.size
    return if (count > MOST_ARRIVALS) 0 else count
}
