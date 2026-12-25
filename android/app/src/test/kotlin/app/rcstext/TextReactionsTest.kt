package app.rcstext

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.Reaction
import app.rcstext.utils.TextReaction
import app.rcstext.utils.foldReactions
import app.rcstext.utils.parseTextReaction
import app.rcstext.utils.textForReaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextReactionsTest {
    private val thumb = "\uD83D\uDC4D"
    private val heart = "\u2764\uFE0F"
    private var count = 0

    private fun message(text: String, isIncoming: Boolean = true, sender: String = "", status: DeliveryStatus = DeliveryStatus.SENT) = Message(
        id = "m${++count}", conversationId = "1", sentAt = count.toLong(), text = text, senderName = sender,
        isIncoming = isIncoming, isSystem = false, isRcs = false, status = status,
    )

    @Test fun recognisesWhatOtherPhonesSend() {
        assertEquals(TextReaction(thumb, false, "See you at 5"), parseTextReaction("Liked \u201CSee you at 5\u201D"))
        assertEquals(TextReaction(heart, true, "Hi"), parseTextReaction("Removed a heart from \u201CHi\u201D"))
        assertEquals(TextReaction(thumb, false, "Hi"), parseTextReaction("\u200A\u200B$thumb\u200B to \u201C\u200AHi\u200A\u201D\u200A"))
        assertEquals(TextReaction("\uD83C\uDF89", false, "Hi\nyou"), parseTextReaction("Reacted \uD83C\uDF89 to \u201CHi\nyou\u201D"))
        assertEquals(TextReaction(heart, false, null), parseTextReaction("Loved an image"))
    }

    @Test fun leavesOrdinaryTextsAlone() {
        listOf("Loved the movie", "I went to \"The Bar\"", "went to \u201CThe Bar\u201D", "Liked it", "", "5 to \u201C6\u201D").forEach { assertNull(it, parseTextReaction(it)) }
        val aboutAFilm = listOf(message("What did you think?"), message("Loved \u201CThe Matrix\u201D"))
        assertEquals(aboutAFilm, foldReactions(aboutAFilm, isGroup = false))
    }

    @Test fun whatWeSendIsReadBack() {
        val original = message("Dinner \u201Cat ours\u201D?\nBring wine")
        val sent = message(textForReaction(original, heart, isRemoval = false), isIncoming = false)
        val shown = foldReactions(listOf(original, sent), isGroup = false).single()
        assertEquals(listOf(Reaction(heart, 1, true)), shown.reactions)
        assertEquals(listOf(sent), shown.reactionTexts)
        val removed = message(textForReaction(original, heart, isRemoval = true), isIncoming = false)
        assertEquals(emptyList<Reaction>(), foldReactions(listOf(original, sent, removed), isGroup = false).single().reactions)
    }

    @Test fun countsEachPersonOnceWithTheirNewestReaction() {
        val chat = listOf(
            message("Hi", isIncoming = false), message("Liked \u201CHi\u201D", sender = "A"), message("Loved \u201CHi\u201D", sender = "A"),
            message("Loved \u201CHi\u201D", sender = "B"),
        )
        assertEquals(listOf(Reaction(heart, 2, false)), foldReactions(chat, isGroup = true).single().reactions)
    }

    @Test fun doesNotCountWhatGoogleAlreadyReported() {
        val known = message("Hi", isIncoming = false).copy(reactions = listOf(Reaction(thumb, 1, false)))
        assertEquals(listOf(Reaction(thumb, 1, false)), foldReactions(listOf(known, message("Liked \u201CHi\u201D")), isGroup = false).single().reactions)
    }

    @Test fun picksTheNewestMatchAndKeepsFailedOnesVisible() {
        val chat = listOf(message("Ok"), message("Ok"), message("Liked \u201COk\u201D", isIncoming = false))
        assertEquals(listOf(0, 1), foldReactions(chat, isGroup = false).map { it.reactions.size })
        val failed = listOf(message("Ok"), message("Liked \u201COk\u201D", isIncoming = false, status = DeliveryStatus.FAILED))
        assertEquals(failed, foldReactions(failed, isGroup = false))
    }
}
