package app.rcstext.data

import app.rcstext.model.Conversation
import app.rcstext.ui.AppSettings
import app.rcstext.utils.SpamChoice
import app.rcstext.utils.SpamRules
import app.rcstext.utils.isCodeSender
import app.rcstext.utils.isSpam
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.needsReply
import app.rcstext.utils.normalizeAddress
import app.rcstext.utils.parseTextReaction
import java.util.concurrent.ConcurrentHashMap

/** What the rules need to know about a chat: whether the user ever wrote there, and the latest texts that came in. */
class ChatFacts(val hasWritten: Boolean, val received: List<String>) { companion object { const val TEXTS = 10 } }

/** Works out which chats are spam, only send codes, or wait for an answer. Nothing of it is stored, so a changed rule counts at once. */
class ChatSorter(private val store: MessageStore, private val contacts: ContactBook, private val settings: AppSettings) {
    /** Kept until the chat gets another newest message. */
    private class Known(val newestId: String, val facts: ChatFacts)
    private val known = ConcurrentHashMap<String, Known>()

    private fun rules() = SpamRules(settings.isSpamFilterOn, settings.spamWords, settings.isEveryoneUnknownSpam)

    fun sort(chats: List<Conversation>): List<Conversation> {
        val rules = rules()
        val now = System.currentTimeMillis()
        val newest = store.newestMessages()
        val pictures = if (settings.showsListPhotos) store.firstPictures(newest.values.map { it.id }) else emptyMap()
        return chats.map { chat ->
            val last = newest[chat.id] ?: return@map chat.copy(isSpam = isSpam(rules, chat.spamChoice, isUnknown = false, hasWritten = false, emptyList()))
            val facts = known[chat.id]?.takeIf { it.newestId == last.id }?.facts ?: store.factsAbout(chat.id).also { known[chat.id] = Known(last.id, it) }
            val isUnknown = !chat.isGroup && contacts.isUnknown(chat.addressKey)
            val sorted = chat.copy(
                isSpam = isSpam(rules, chat.spamChoice, isUnknown, facts.hasWritten, facts.received),
                isCodes = isUnknown && !facts.hasWritten && isCodeSender(facts.received),
                newestPicture = if (chat.isPrivate) null else pictures[last.id],
            )
            sorted.copy(needsReply = needsReply(sorted, last.isIncoming && parseTextReaction(last.text) == null, last.sentAt, !isUnknown || facts.hasWritten, chat.answeredAt, now))
        }
    }

    /** For an alert, before its message is stored. [chat] is null when there is none yet, and then [title] says who it is from. */
    fun isSpamAlert(chat: Conversation?, title: String, text: String): Boolean {
        if (chat?.isGroup == true) return false
        val address = chat?.addressKey ?: normalizeAddress(title).takeIf { looksLikeAddress(title) } ?: return false
        val facts = chat?.let { store.factsAbout(it.id) }
        return isSpam(rules(), chat?.spamChoice ?: SpamChoice.NONE, contacts.isUnknown(address), facts?.hasWritten == true, listOf(text) + facts?.received.orEmpty())
    }
}
