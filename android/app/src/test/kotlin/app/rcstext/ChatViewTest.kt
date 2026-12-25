package app.rcstext

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.Reaction
import app.rcstext.utils.dayName
import app.rcstext.utils.isJoined
import app.rcstext.utils.monthGrid
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatViewTest {
    private val noon = LocalDateTime.of(2026, 12, 22, 12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun message(second: Int, sender: String = "Ann", isIncoming: Boolean = true, status: DeliveryStatus = DeliveryStatus.RECEIVED) =
        Message("$second", "1", noon + second * 1000L, "x", sender, isIncoming, isSystem = false, isRcs = true, status = status)

    @Test fun joinsWhatBelongsTogether() {
        assertEquals(true, isJoined(message(0), message(60)))
        assertEquals("too long after", false, isJoined(message(0), message(121)))
        assertEquals("someone else in a group", false, isJoined(message(0), message(5, "Bo")))
        assertEquals("the other side", false, isJoined(message(0), message(5, isIncoming = false)))
        assertEquals("own ones have no name to compare", true, isJoined(message(0, "", false), message(5, "Me", false)))
        assertEquals("a failed one stands out", false, isJoined(message(0, "", false), message(5, "", false, DeliveryStatus.FAILED)))
        assertEquals("room for the reaction", false, isJoined(message(0).copy(reactions = listOf(Reaction("x", 1, true))), message(5)))
        assertEquals("a line in between", false, isJoined(message(0), message(5).copy(isRcs = false)))
        assertEquals(false, isJoined(null, message(5)))
    }

    @Test fun namesDays() {
        fun at(year: Int, month: Int, day: Int) = LocalDateTime.of(year, month, day, 9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val now = at(2026, 12, 24)
        assertEquals("Today", dayName(now - 3_600_000, now, ZoneOffset.UTC))
        assertEquals("Yesterday", dayName(at(2026, 12, 23), now, ZoneOffset.UTC))
        assertEquals("Tue, Dec 22", dayName(at(2026, 12, 22), now, ZoneOffset.UTC))
        assertEquals("Dec 22, 2023", dayName(at(2023, 12, 22), now, ZoneOffset.UTC))
    }

    @Test fun laysOutMonths() {
        val december = monthGrid(YearMonth.of(2026, 12)) // starts on a Tuesday
        assertEquals(listOf(null, null, LocalDate.of(2026, 12, 1)), december.take(3))
        assertEquals(35, december.size)
        assertEquals("starts on Sunday, fits exactly", 28, monthGrid(YearMonth.of(2026, 2)).size)
    }
}
