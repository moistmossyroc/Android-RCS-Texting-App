package app.rcstext.utils

import app.rcstext.model.Conversation

/** What the chat list can be narrowed down to. [folder] is only used by [Kind.FOLDER]. */
data class ChatFilter(val kind: Kind, val folder: String = "") {
    enum class Kind(val label: String) { ALL("All"), UNREAD("Unread"), NEEDS_REPLY("Needs reply"), FOLDER(""), CODES("Codes"), SPAM("Spam") }
    val label: String get() = if (kind == Kind.FOLDER) folder else kind.label

    fun fits(chat: Conversation, keepCodesOut: Boolean): Boolean = when (kind) {
        Kind.SPAM -> chat.isSpam
        Kind.ALL -> !chat.isSpam && !(keepCodesOut && chat.isCodes)
        Kind.UNREAD -> !chat.isSpam && chat.isUnread
        Kind.NEEDS_REPLY -> chat.needsReply
        Kind.FOLDER -> folder in chat.folders
        Kind.CODES -> chat.isCodes && !chat.isSpam
    }

    companion object { val ALL = ChatFilter(Kind.ALL) }
}

data class SpamRules(val isOn: Boolean, val words: List<String>, val isEveryoneUnknown: Boolean)

/** What the user said about a chat goes before every rule. */
enum class SpamChoice(val stored: Long) { NONE(0), SPAM(1), NOT_SPAM(2) }

/** Someone the user knows or ever wrote to is never spam, and neither is a one-time code. */
fun isSpam(rules: SpamRules, choice: SpamChoice, isUnknown: Boolean, hasWritten: Boolean, texts: List<String>): Boolean = when {
    choice != SpamChoice.NONE -> choice == SpamChoice.SPAM
    !rules.isOn || !isUnknown || hasWritten || texts.any { findCode(it) != null } -> false
    else -> rules.isEveryoneUnknown || texts.any { text -> rules.words.any { containsPhrase(text, it) } }
}

/** Whole words only, and any kind of space between them. */
fun containsPhrase(text: String, phrase: String): Boolean {
    val words = phrase.trim().split(SPACES).filter { it.isNotEmpty() }
    if (words.isEmpty()) return false
    val pattern = words.joinToString("""\s+""") { Regex.escape(it.replace('\u2019', '\'')) }
    return Regex("""(?<!\w)$pattern(?!\w)""", RegexOption.IGNORE_CASE).containsMatchIn(text.replace('\u2019', '\''))
}

private val SPACES = Regex("""\s+""")

/** A sender that mostly sends one-time codes. [texts] are its latest ones. */
fun isCodeSender(texts: List<String>): Boolean = texts.count { findCode(it) != null } * 2 > texts.size

private const val REPLY_WITHIN_MS = 30 * 86_400_000L

/** The other one had the last word. [answeredAt] is when the user said that it is fine that way. */
fun needsReply(chat: Conversation, isNewestIncoming: Boolean, newestAt: Long, isFamiliar: Boolean, answeredAt: Long, now: Long): Boolean =
    isNewestIncoming && isFamiliar && newestAt > answeredAt && now - newestAt < REPLY_WITHIN_MS &&
        !chat.isGroup && !chat.isNotes && !chat.isReadOnly && !chat.isSilent && !chat.isSpam && !chat.isCodes
