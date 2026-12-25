package app.rcstext

import app.rcstext.utils.StatsCounter
import app.rcstext.utils.barColorAt
import app.rcstext.utils.clearestOn
import app.rcstext.utils.contrast
import app.rcstext.utils.countWords
import app.rcstext.utils.durationLabel
import app.rcstext.utils.emojisIn
import app.rcstext.utils.glassShare
import app.rcstext.utils.inPieces
import app.rcstext.utils.isQuietAt
import app.rcstext.utils.longestStreak
import app.rcstext.utils.mixColors
import app.rcstext.utils.nextTimeAt
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.spokenText
import app.rcstext.utils.visibleOn
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtrasTest {
    private val colors = listOf(0xFF00897B, 0xFF1976D2, 0xFF5E35B1, 0xFFD32F2F, 0xFFF9A825, 0xFF455A64, 0xFF000000, 0xFFFFFFFF, 0xFF808080).map { it.toInt() }

    @Test fun buttonsAreAlwaysClear() {
        assertEquals(-1, clearestOn(0xFF000000.toInt()))
        assertEquals(0xFF111111.toInt(), clearestOn(-1))
        colors.forEach { assertTrue(contrast(clearestOn(it), it) >= 4.2) }
        colors.forEach { background -> colors.forEach { own -> assertTrue(contrast(visibleOn(own, background), background) >= 3) } }
    }

    @Test fun barsKeepTheirTextReadable() {
        colors.forEach { color ->
            assertEquals(color, barColorAt(color, 12 * 60))
            (0 until 24 * 60).forEach { assertEquals(readableTextColor(color), readableTextColor(barColorAt(color, it))) }
            assertEquals(barColorAt(color, 0), barColorAt(color, 24 * 60 - 1))
            val text = readableTextColor(color)
            val share = glassShare(color, text)
            assertTrue(share == 0f || contrast(mixColors(color, text, share), text) >= 3)
        }
    }

    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 5, day, hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test fun quietUntilTheMorning() {
        val morning = nextTimeAt(7 * 60, at(3, 23), ZoneOffset.UTC)
        assertEquals(at(4, 7), morning)
        assertEquals(at(3, 7), nextTimeAt(7 * 60, at(3, 2), ZoneOffset.UTC))
        assertTrue(isQuietAt(at(3, 23), morning, false))
        assertTrue(!isQuietAt(at(3, 23), -morning, true))
        assertTrue(isQuietAt(at(4, 8), -morning, true))
        assertTrue(!isQuietAt(at(4, 8), morning, false))
    }

    @Test fun countsAChat() {
        val counter = StatsCounter(LocalDate.of(2026, 5, 20), ZoneOffset.UTC)
        repeat(6) { counter.add("a", at(1 + it, 9), true, "Robin", "Good morning \uD83D\uDE02", 0); counter.add("a", at(1 + it, 9, 4), false, "", "Hi", 1) }
        counter.add("b", at(8, 9, 5), true, "Sam", "", 1)
        val stats = counter.result()!!
        assertEquals(13, stats.total)
        assertEquals(7, stats.files)
        assertEquals(6 * 4, stats.words)
        assertEquals(6, stats.longestStreak)
        assertEquals(4 * 60_000L, stats.yourAnswerMs)
        assertNull("the next morning is no answer", stats.theirAnswerMs)
        assertEquals("Robin" to 6, stats.senders.first())
        assertEquals("\uD83D\uDE02" to 6, stats.emojis.single())
        assertEquals(13, stats.hours[9])
        assertEquals(12, stats.months.size)
        assertEquals(13, stats.months.last().second)
        assertNull(StatsCounter(LocalDate.now()).result())
    }

    @Test fun findsWholeEmojis() {
        assertEquals(listOf("\uD83D\uDC4D", "\uD83D\uDC4D"), emojisIn("ok \uD83D\uDC4D\uD83C\uDFFD\uD83D\uDC4D"))
        assertEquals(1, emojisIn("\uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC67").size)
        assertEquals(listOf("\u2764\uFE0F"), emojisIn("\u2764\uFE0F!"))
        assertEquals(1, emojisIn("\uD83C\uDDFA\uD83C\uDDF8").size)
        assertEquals(emptyList<String>(), emojisIn("plain \u00E9 text"))
    }

    @Test fun smallThings() {
        assertEquals(3, countWords("  one two\nthree "))
        assertEquals(2, longestStreak(listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 3))))
        assertEquals("3 h 5 min", durationLabel(3 * 3_600_000L + 5 * 60_000))
        assertEquals(listOf("See a link now"), spokenText(listOf("Robin" to "See https://example.com/a?b=1 now")))
        assertEquals(listOf("Robin: Hi", "You: Yo"), spokenText(listOf("Robin" to "Hi", "Sam" to "", "You" to "Yo")))
        assertEquals(listOf("aaa bbb", "ccc"), inPieces("aaa bbb ccc", 8))
        assertEquals(listOf("aaaa", "aa"), inPieces("aaaaaa", 4))
    }
}
