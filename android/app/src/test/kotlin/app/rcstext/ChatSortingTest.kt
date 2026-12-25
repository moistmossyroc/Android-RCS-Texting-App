package app.rcstext

import app.rcstext.model.Conversation
import app.rcstext.utils.ChatFilter
import app.rcstext.utils.SpamChoice
import app.rcstext.utils.SpamRules
import app.rcstext.utils.containsPhrase
import app.rcstext.utils.findLinks
import app.rcstext.utils.isCodeSender
import app.rcstext.utils.isSpam
import app.rcstext.utils.needsReply
import app.rcstext.utils.siteName
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSortingTest {
    private val chat = Conversation("1", "Ann", isGroup = false, isRcs = true, isUnread = false, isReadOnly = false, lastMessageAt = 0, preview = "")
    private val words = SpamRules(isOn = true, words = listOf("gift card", "you\u2019ve won"), isEveryoneUnknown = false)
    private fun spam(text: String, rules: SpamRules = words, choice: SpamChoice = SpamChoice.NONE, isUnknown: Boolean = true, hasWritten: Boolean = false) =
        isSpam(rules, choice, isUnknown, hasWritten, listOf(text))

    @Test fun findsSpam() {
        assertEquals(true, spam("Get your free GIFT  CARD now"))
        assertEquals("straight apostrophe", true, spam("You've won!"))
        assertEquals("part of a longer word", false, spam("gift cards"))
        assertEquals("a contact", false, spam("gift card", isUnknown = false))
        assertEquals("answered before", false, spam("gift card", hasWritten = true))
        assertEquals("a code always comes through", false, spam("gift card: your verification code is 482913"))
        assertEquals("filter off", false, spam("gift card", words.copy(isOn = false)))
        assertEquals(true, spam("Hi, is this Sam?", words.copy(isEveryoneUnknown = true)))
    }

    @Test fun userDecidesLast() {
        assertEquals(true, spam("hello", words.copy(isOn = false), SpamChoice.SPAM, isUnknown = false, hasWritten = true))
        assertEquals(false, spam("gift card", choice = SpamChoice.NOT_SPAM))
    }

    @Test fun matchesWholeWords() {
        assertEquals(false, containsPhrase("anything", " "))
        assertEquals("signs are no pattern", true, containsPhrase("Win \$\$\$ (today)", "\$\$\$ (today)"))
    }

    @Test fun knowsCodeSenders() {
        val code = "Your verification code is 482913"
        assertEquals(true, isCodeSender(listOf(code, code, "Welcome!")))
        assertEquals("a shop that sent one code", false, isCodeSender(listOf(code, "Sale today", "Your order shipped")))
        assertEquals(false, isCodeSender(emptyList()))
    }

    @Test fun findsWhoWaits() {
        val now = 100 * 86_400_000L
        val hour = 3_600_000L
        fun waits(chat: Conversation = this.chat, isIncoming: Boolean = true, at: Long = now - hour, isFamiliar: Boolean = true, answeredAt: Long = 0) =
            needsReply(chat, isIncoming, at, isFamiliar, answeredAt, now)
        assertEquals(true, waits())
        assertEquals("I had the last word", false, waits(isIncoming = false))
        assertEquals("said no reply needed", false, waits(answeredAt = now))
        assertEquals("wrote again since", true, waits(answeredAt = now - 2 * hour))
        assertEquals("long ago", false, waits(at = now - 31 * 24 * hour))
        assertEquals("a shop", false, waits(isFamiliar = false))
        assertEquals("a group", false, waits(chat.copy(isGroup = true)))
        assertEquals("muted", false, waits(chat.copy(isMuted = true)))
    }

    @Test fun filters() {
        val spam = chat.copy(isSpam = true, isUnread = true, folders = listOf("Work"))
        assertEquals(false, ChatFilter.ALL.fits(spam, false))
        assertEquals(false, ChatFilter(ChatFilter.Kind.UNREAD).fits(spam, false))
        assertEquals(true, ChatFilter(ChatFilter.Kind.SPAM).fits(spam, false))
        assertEquals(true, ChatFilter(ChatFilter.Kind.FOLDER, "Work").fits(spam, false))
        assertEquals(false, ChatFilter.ALL.fits(chat.copy(isCodes = true), keepCodesOut = true))
    }

    @Test fun findsLinks() {
        assertEquals(listOf("https://a.com/x?y=1", "www.b.org"), findLinks("See https://a.com/x?y=1, or (www.b.org)."))
        assertEquals("brackets that belong to it", listOf("https://en.wikipedia.org/wiki/Moss_(plant)"), findLinks("(https://en.wikipedia.org/wiki/Moss_(plant))"))
        assertEquals(emptyList<String>(), findLinks("no links, just me@www.x and http://"))
        assertEquals("a.com", siteName("https://www.A.com/x"))
        assertEquals("b.org", siteName("www.b.org?q"))
    }
}
