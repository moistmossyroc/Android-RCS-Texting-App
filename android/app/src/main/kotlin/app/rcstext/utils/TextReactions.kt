package app.rcstext.utils

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.Reaction

/**
 * SMS has no reactions, so phones send them as a text that quotes the message: Google Messages and Textra write
 * "<emoji> to “hello”", iPhones write "Liked “hello”". These functions write and recognise both.
 */
data class TextReaction(val emoji: String, val isRemoval: Boolean, /** Null when it is about a photo or file. */ val quote: String?)

private const val INVISIBLE = "\u200A\u200B\u200C\u2009"
private val NAMED = mapOf(
    "Loved" to "\u2764\uFE0F", "Liked" to "\uD83D\uDC4D", "Disliked" to "\uD83D\uDC4E", "Laughed at" to "\uD83D\uDE02",
    "Emphasized" to "\u203C\uFE0F", "Emphasised" to "\u203C\uFE0F", "Questioned" to "\u2753",
)
private val NAMED_REMOVALS = mapOf(
    "a heart" to "Loved", "a like" to "Liked", "a dislike" to "Disliked", "a laugh" to "Laughed at",
    "an exclamation" to "Emphasized", "a question mark" to "Questioned",
)
private val ADDED_BY_NAME = Regex("^(${NAMED.keys.joinToString("|")}) (.+)$", RegexOption.DOT_MATCHES_ALL)
private val REMOVED_BY_NAME = Regex("^Removed (${NAMED_REMOVALS.keys.joinToString("|")}) from (.+)$", RegexOption.DOT_MATCHES_ALL)
private val ADDED = Regex("^(?:Reacted )?(\\S{1,24}) to (.+)$", RegexOption.DOT_MATCHES_ALL)
private val REMOVED = Regex("^Removed (\\S{1,24}) from (.+)$", RegexOption.DOT_MATCHES_ALL)
private val QUOTE = Regex("^[\u201C\"](.*)[\u201D\"]$", RegexOption.DOT_MATCHES_ALL)
private val FILE = Regex("^an? (?:image|photo|picture|movie|video|audio message|voice message|attachment|file|sticker|GIF)$", RegexOption.IGNORE_CASE)

private fun visible(text: String) = text.filter { it !in INVISIBLE }.trim()

private fun looksLikeEmoji(text: String) =
    text.codePoints().anyMatch { it >= 0x203C } && text.codePoints().noneMatch(Character::isLetter)

fun parseTextReaction(text: String): TextReaction? {
    val plain = visible(text)
    fun build(emoji: String, isRemoval: Boolean, target: String): TextReaction? {
        val quote = QUOTE.find(target.trim())?.let { visible(it.groupValues[1]) }
        return if (quote.isNullOrEmpty() && !FILE.matches(target.trim())) null else TextReaction(emoji, isRemoval, quote)
    }
    ADDED_BY_NAME.find(plain)?.destructured?.let { (name, target) -> return build(NAMED.getValue(name), false, target) }
    REMOVED_BY_NAME.find(plain)?.destructured?.let { (name, target) ->
        return build(NAMED.getValue(NAMED_REMOVALS.getValue(name)), true, target)
    }
    REMOVED.find(plain)?.destructured?.let { (emoji, target) -> return if (looksLikeEmoji(emoji)) build(emoji, true, target) else null }
    ADDED.find(plain)?.destructured?.let { (emoji, target) -> return if (looksLikeEmoji(emoji)) build(emoji, false, target) else null }
    return null
}

/** The text to send. The invisible characters are part of Google's format, so other phones turn it back into a reaction. */
fun textForReaction(message: Message, emoji: String, isRemoval: Boolean): String {
    val file = message.attachments.firstOrNull()
    val target = when {
        message.text.isNotEmpty() -> "\u201C\u200A${message.text}\u200A\u201D"
        file?.isImage == true -> "an image"
        file?.isVideo == true -> "a movie"
        else -> "an attachment"
    }
    return if (isRemoval) "\u200ARemoved \u200C$emoji\u200C from $target\u200A" else "\u200A\u200B$emoji\u200B to $target\u200A"
}

/**
 * Puts reaction texts on the message they are about and leaves them out of the list. Only for showing: nothing stored
 * changes. A text whose message isn't here stays visible as it is. [messages] run from old to new.
 */
fun foldReactions(messages: List<Message>, isGroup: Boolean): List<Message> {
    val reactionsByTarget = HashMap<Int, MutableList<Pair<Message, TextReaction>>>()
    val folded = HashSet<Int>()
    val visibleTexts = arrayOfNulls<String>(messages.size)
    messages.forEachIndexed { index, message ->
        val reaction = message.takeIf(::canBeReaction)?.let { parseTextReaction(it.text) } ?: return@forEachIndexed
        val target = (index - 1 downTo 0).firstOrNull { earlier ->
            val candidate = messages[earlier]
            earlier !in folded && !candidate.isSystem && if (reaction.quote == null) candidate.attachments.isNotEmpty()
            else quotes(reaction.quote, visibleTexts[earlier] ?: visible(candidate.text).also { visibleTexts[earlier] = it })
        } ?: return@forEachIndexed
        folded += index
        reactionsByTarget.getOrPut(target) { ArrayList() } += message to reaction
    }
    if (folded.isEmpty()) return messages
    return messages.mapIndexedNotNull { index, message ->
        val found = reactionsByTarget[index]
        when {
            index in folded -> null
            found == null -> message
            else -> message.copy(reactions = combine(message.reactions, found, isGroup), reactionTexts = found.map { it.first })
        }
    }
}

private fun canBeReaction(message: Message) = !message.isSystem && message.attachments.isEmpty() && !message.isLocked &&
    message.status != DeliveryStatus.FAILED && message.status != DeliveryStatus.NOT_SENT && message.status != DeliveryStatus.SCHEDULED

/** Long messages can be quoted only in part, ending in dots. */
private fun quotes(quote: String, text: String): Boolean {
    if (text == quote) return true
    val start = if (quote.endsWith("\u2026")) quote.dropLast(1) else if (quote.endsWith("...")) quote.dropLast(3) else return false
    return start.length >= SHORTEST_PART && text.startsWith(start.trimEnd())
}

/** Everyone has one reaction at a time: the newest counts. Reactions Google already reported aren't counted twice. */
private fun combine(known: List<Reaction>, found: List<Pair<Message, TextReaction>>, isGroup: Boolean): List<Reaction> {
    val bySender = LinkedHashMap<String, String>()
    var reported = known
    found.forEach { (message, reaction) ->
        val sender = if (!message.isIncoming) ME else if (isGroup) message.senderName else "them"
        if (!reaction.isRemoval) bySender[sender] = reaction.emoji
        else if (bySender.remove(sender) == null && sender == ME) reported = reported.filterNot { it.isMine && it.emoji == reaction.emoji }
    }
    val added = bySender.entries.filterNot { (sender, emoji) ->
        reported.any { it.emoji == emoji && if (sender == ME) it.isMine else it.count > if (it.isMine) 1 else 0 }
    }
    val emojis = (reported.map { it.emoji } + added.map { it.value }).distinct()
    return emojis.map { emoji ->
        val old = reported.firstOrNull { it.emoji == emoji }
        val new = added.filter { it.value == emoji }
        Reaction(emoji, (old?.count ?: 0) + new.size, old?.isMine == true || new.any { it.key == ME })
    }
}

private const val ME = ""
private const val SHORTEST_PART = 5
