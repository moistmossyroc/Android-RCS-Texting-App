package app.rcstext

import app.rcstext.utils.AccentRule
import app.rcstext.utils.smsTexts
import app.rcstext.utils.splitForSms
import app.rcstext.utils.withoutAccents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsTextTest {
    /** Like Android: 160 plain characters fit in one SMS, or 70 as soon as one is unusual. */
    private fun count(text: String): Int {
        val limit = if (text.all { it.code < 128 }) 160 else 70
        return maxOf(1, (text.length + limit - 1) / limit)
    }

    @Test fun accentsGoButEmojiAndOtherAlphabetsStay() {
        assertEquals("cafe nino \"hi\" it's...", withoutAccents("caf\u00E9 ni\u00F1o \u201Chi\u201D it\u2019s\u2026"))
        val kept = "\u2764\uFE0F \uD83D\uDC4D\uD83C\uDFFD \uD55C\uAE00 1\uFE0F\u20E3"
        assertEquals(kept, withoutAccents(kept))
    }

    @Test fun accentsAreOnlyRemovedWhenAsked() {
        val long = "\u00E9" + "a".repeat(100)
        assertEquals(listOf(long), smsTexts(long, AccentRule.NEVER, false, ::count))
        assertEquals(listOf("e" + "a".repeat(100)), smsTexts(long, AccentRule.WHEN_SHORTER, false, ::count))
        assertEquals(listOf("\u00E9"), smsTexts("\u00E9", AccentRule.WHEN_SHORTER, false, ::count))
        assertEquals(listOf("e"), smsTexts("\u00E9", AccentRule.ALWAYS, false, ::count))
    }

    @Test fun splittingLosesNothingAndFits() {
        val words = (1..120).joinToString(" ") { "word$it" }
        val pieces = splitForSms(words, ::count)
        assertTrue(pieces.size > 1 && pieces.all { count(it) == 1 })
        assertEquals(words, pieces.joinToString(" "))
        val solid = "x".repeat(400)
        assertEquals(solid, splitForSms(solid, ::count).joinToString(""))
        assertEquals(listOf("short"), splitForSms("short", ::count))
    }

    @Test fun splittingNeverCutsAnEmojiInHalf() {
        val pieces = splitForSms("a" + "\uD83D\uDE00".repeat(90), ::count)
        assertTrue(pieces.size > 1 && pieces.none { it.last().isHighSurrogate() || it.first().isLowSurrogate() })
    }
}
