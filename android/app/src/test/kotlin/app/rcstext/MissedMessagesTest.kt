package app.rcstext

import app.rcstext.data.outdatedCopies
import app.rcstext.model.MessageTrace
import app.rcstext.utils.countOf
import app.rcstext.utils.daysLeft
import app.rcstext.utils.findMissing
import app.rcstext.utils.sentEarlierLines
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class MissedMessagesTest {
    private fun trace(id: String, at: Long, text: String = "ok", isIncoming: Boolean = true, hasFiles: Boolean = false) = MessageTrace(id, at, isIncoming, text, hasFiles)
    private fun missing(phone: List<MessageTrace>, stored: List<MessageTrace>) = findMissing(phone, stored).map { it.id }

    @Test fun `the same id or Google's copy counts as here`() {
        assertEquals(emptyList<String>(), missing(listOf(trace("sms:1", 0), trace("sms:2", 9_000)), listOf(trace("sms:1", 0), trace("g2", 10_500))))
    }

    @Test fun `sent twice and saved once is one missing`() {
        assertEquals(listOf("sms:2"), missing(listOf(trace("sms:1", 0), trace("sms:2", 40_000)), listOf(trace("g1", 500))))
    }

    @Test fun `the nearest in time belong together`() {
        // Taking them in order would call sms:2 the known one.
        assertEquals(listOf("sms:1"), missing(listOf(trace("sms:1", 0), trace("sms:2", 30_000)), listOf(trace("g2", 30_200))))
    }

    @Test fun `another direction, text or time is another message`() {
        val phone = listOf(trace("sms:1", 0))
        assertEquals(listOf("sms:1"), missing(phone, listOf(trace("a", 0, isIncoming = false), trace("b", 0, text = "no"), trace("c", 200_000))))
    }

    @Test fun `files match files`() {
        assertEquals(emptyList<String>(), missing(listOf(trace("mms:1", 0, "", hasFiles = true)), listOf(trace("g", 1_000, "[attachment] photo"))))
        assertEquals(listOf("mms:1"), missing(listOf(trace("mms:1", 0, "", hasFiles = true)), listOf(trace("g", 1_000, ""))))
    }

    @Test fun `a stored message with its own phone id stands for no other`() {
        assertEquals(listOf("sms:2"), missing(listOf(trace("sms:1", 0), trace("sms:2", 5_000)), listOf(trace("sms:1", 0))))
    }

    @Test fun `when it was sent`() {
        val zone = ZoneId.of("America/Los_Angeles")
        fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 10).atZone(zone).toInstant().toEpochMilli()
        assertEquals(listOf("sent 4:10 PM"), sentEarlierLines(at(23, 16), at(23, 18), zone))
        assertEquals(listOf("sent Dec 21", "4:10 PM"), sentEarlierLines(at(21, 16), at(23, 18), zone))
    }

    @Test fun `counts and days`() {
        assertEquals("1 message", countOf(1, "message"))
        assertEquals("1,204 messages", countOf(1204, "message"))
        assertEquals(30, daysLeft(0, 30, 1000))
        assertEquals(1, daysLeft(0, 30, 31 * 86_400_000L))
    }

    @Test fun `only daily copies are cleaned up`() {
        val days = (1..9).map { "messages-2026-12-0$it.zip" }
        assertEquals(listOf("messages-2026-12-02.zip", "messages-2026-12-01.zip"), outdatedCopies(days + listOf("media", "my-notes.zip", "messages-old.txt")))
    }
}
