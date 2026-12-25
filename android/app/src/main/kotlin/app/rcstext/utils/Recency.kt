package app.rcstext.utils

import app.rcstext.model.Message

private const val RECENT_MS = 10 * 60_000L

/** Google reports old messages as if they had just arrived whenever a chat is loaded, so go by when they were sent. */
fun isRecent(message: Message, now: Long): Boolean = now - message.sentAt < RECENT_MS

fun deservesNotification(message: Message, now: Long): Boolean =
    message.isIncoming && !message.isSystem && isRecent(message, now)
