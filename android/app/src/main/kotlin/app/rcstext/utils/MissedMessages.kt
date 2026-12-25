package app.rcstext.utils

import app.rcstext.model.MessageTrace
import kotlin.math.abs

private const val SAME_MESSAGE_MS = 120_000L

/**
 * Which of the phone's own messages aren't in this app. Every stored message stands for one on the phone at most, the
 * nearest in time first, so a text that was sent twice and saved once counts as one missing.
 */
fun findMissing(onPhone: List<MessageTrace>, stored: List<MessageTrace>): List<MessageTrace> {
    val storedIds = stored.mapTo(HashSet()) { it.id }
    val phoneIds = onPhone.mapTo(HashSet()) { it.id }
    val unknown = onPhone.filter { it.id !in storedIds }
    val free = stored.filter { it.id !in phoneIds }.groupBy(::contentKey)
    val pairs = unknown.flatMap { phone ->
        free[contentKey(phone)].orEmpty().filter { abs(it.sentAt - phone.sentAt) <= SAME_MESSAGE_MS }.map { phone to it }
    }.sortedBy { (phone, known) -> abs(phone.sentAt - known.sentAt) }
    val found = HashSet<String>()
    val used = HashSet<String>()
    pairs.forEach { (phone, known) -> if (phone.id !in found && known.id !in used) { found += phone.id; used += known.id } }
    return unknown.filter { it.id !in found }
}

/** Files can't be compared, and Google words an attachment that isn't loaded yet in its own way. */
private fun contentKey(message: MessageTrace): Pair<Boolean, String> =
    message.isIncoming to if (message.hasFiles || message.text.startsWith("[attachment]")) "\u0000file" else message.text.trim()
