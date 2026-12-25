package app.rcstext

import app.rcstext.model.ConnectionState
import app.rcstext.utils.SyncHealth
import app.rcstext.utils.TextDetail.Kind
import app.rcstext.utils.emojiCount
import app.rcstext.utils.emojiScale
import app.rcstext.utils.findCode
import app.rcstext.utils.findDetails
import app.rcstext.utils.isPairingNotice
import app.rcstext.utils.syncLine
import app.rcstext.utils.visibleOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDetailsTest {
    private fun found(text: String, kind: Kind) = findDetails(text).filter { it.kind == kind }.map { it.text }

    @Test fun findsPhoneNumbers() {
        listOf("555-010-0123", "(555) 010-0123", "+1 555 010 0123", "5550100123", "555.010.0123", "+44 20 7946 0958").forEach {
            assertEquals(it, listOf(it), found("call $it, ok?", Kind.PHONE))
        }
        assertEquals(listOf("555-010-0123"), found("Call 555-010-0123.", Kind.PHONE))
    }

    @Test fun leavesOtherNumbersAlone() {
        listOf("order 123456789012", "\$1234567890", "at 7:30 on 12/23/2026", "see you at 1230", "https://a.co/5550100123", "code 482913").forEach {
            assertEquals(it, emptyList<Any>(), findDetails(it))
        }
    }

    @Test fun findsAddresses() {
        listOf(
            "123 Main St", "123 main street", "4500 N Lincoln Ave", "77 5th Ave", "1600 Amphitheatre Pkwy, Mountain View, CA 94043",
            "12 Oak Tree Lane, Apt 4B, Springfield, IL 62704", "9 Elm Dr, Dover DE",
        ).forEach { assertEquals(it, listOf(it), found("meet at $it", Kind.ADDRESS)) }
        assertEquals(listOf("123 Main St"), found("I'm at 123 Main St and we can go", Kind.ADDRESS))
        assertEquals(listOf("123 Main St"), found("123 Main St. Come by at 5", Kind.ADDRESS).map { it.trimEnd('.') })
    }

    @Test fun everydayTextIsNoAddress() {
        listOf("20 minutes from the road", "2 of us on the way", "5 more in the street", "got 3 good ways to drive", "be there in 10 min st", "I have 2 dogs way back").forEach {
            assertEquals(it, emptyList<String>(), found(it, Kind.ADDRESS))
        }
    }

    @Test fun longTextIsQuick() {
        val started = System.nanoTime()
        findDetails("12 word ".repeat(2000)); findDetails("1".repeat(8000)); findDetails("5 a b c d ".repeat(1500))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1500)
    }

    @Test fun findsCodes() {
        assertEquals("482913", findCode("Your verification code is 482913. Don't share it."))
        assertEquals("482913", findCode("482913 is your Amazon OTP"))
        assertEquals("482913", findCode("G-482913 is your Google verification code"))
        assertEquals("482913", findCode("Your code: 482-913"))
        assertEquals("7K2P9Q", findCode("Use code 7K2P9Q to sign in"))
        assertEquals("4821", findCode("Your PIN is 4821. Questions? Call 555-010-0123"))
        assertNull(findCode("See you at 1230"))
        assertNull(findCode("What's the wifi password?"))
        assertNull(findCode("Pay \$4500 with your PIN"))
    }

    @Test fun countsEmoji() {
        val shrug = "\uD83E\uDD37\uD83C\uDFFB\u200D\u2642\uFE0F"
        assertEquals(1, emojiCount(shrug))
        assertEquals(3, emojiCount("$shrug \uD83D\uDE02\u2764\uFE0F"))
        assertEquals(1, emojiCount("\uD83C\uDDFA\uD83C\uDDF8"))
        assertEquals(2, emojiCount("1\uFE0F\u20E3\uD83D\uDE02"))
        listOf("", "ok \uD83D\uDE02", "12", "!").forEach { assertEquals(it, 0, emojiCount(it)) }
        assertTrue(emojiScale(shrug) > emojiScale("$shrug$shrug") && emojiScale("ok") == 1f)
    }

    @Test fun syncLineSaysWhatIsKnown() {
        val now = 1_800_000_000_000
        fun health(state: ConnectionState, paired: Boolean = true, live: Boolean = false, last: Long = now) = syncLine(state, paired, live, last, now).health
        assertEquals(SyncHealth.UP_TO_DATE, health(ConnectionState.IDLE))
        assertEquals(SyncHealth.STALE, health(ConnectionState.IDLE, last = now - 25 * 3_600_000L))
        assertEquals(SyncHealth.STALE, health(ConnectionState.IDLE, last = 0))
        assertEquals(SyncHealth.BUSY, health(ConnectionState.CONNECTED))
        assertEquals(SyncHealth.UP_TO_DATE, health(ConnectionState.CONNECTED, live = true))
        assertEquals(SyncHealth.PROBLEM, health(ConnectionState.PHONE_SILENT))
        assertEquals(SyncHealth.PROBLEM, health(ConnectionState.IDLE, paired = false))
    }

    @Test fun onlyThePairedNoticeIsHidden() {
        assertTrue(isPairingNotice("Device pairing", "Your messages are available on the device you've paired"))
        assertFalse(isPairingNotice("Device pairing", "Is this you? Tap the matching emoji"))
        assertFalse(isPairingNotice("Mom", "Your messages are available on the device you've paired"))
    }

    @Test fun iconColorsStandOut() {
        assertEquals(0xFFF9A825.toInt(), visibleOn(0xFFF9A825.toInt(), 0xFF000000.toInt()))
        assertTrue(visibleOn(0xFF333333.toInt(), 0xFF000000.toInt()) != 0xFF333333.toInt())
        assertTrue(visibleOn(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()) != -1)
    }
}
