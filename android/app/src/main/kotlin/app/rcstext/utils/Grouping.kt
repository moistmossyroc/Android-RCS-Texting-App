package app.rcstext.utils

import app.rcstext.model.Message

private const val GROUP_GAP_MS = 2 * 60_000L

/** Whether a bubble hangs together with the one above and the one below it. */
data class Joined(val above: Boolean = false, val below: Boolean = false)

/** Two messages in a row from the same person, sent close together, read as one. */
fun isJoined(first: Message?, second: Message?): Boolean = first != null && second != null &&
    !first.isSystem && !second.isSystem && first.isIncoming == second.isIncoming &&
    (!first.isIncoming || first.senderName == second.senderName) &&
    first.reactions.isEmpty() && // they hang over the edge between the two
    !first.status.isProblem && !second.status.isProblem &&
    second.sentAt - first.sentAt < GROUP_GAP_MS && !needsSeparator(first, second)
