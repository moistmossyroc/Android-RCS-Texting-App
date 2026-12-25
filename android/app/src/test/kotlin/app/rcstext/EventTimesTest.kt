package app.rcstext

import app.rcstext.utils.findEventTimes
import app.rcstext.utils.findParcels
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class EventTimesTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val sent = LocalDateTime.of(2026, 12, 24, 15, 0).atZone(zone).toInstant().toEpochMilli() // a Thursday

    private fun found(text: String) = findEventTimes(text, sent, zone).map { event ->
        val at = Instant.ofEpochMilli(event.begin).atZone(if (event.isAllDay) ZoneOffset.UTC else zone).toLocalDateTime()
        text.substring(event.start, event.end) to if (event.isAllDay) at.toLocalDate().toString() else at.toString()
    }

    @Test fun findsDaysWithTimes() {
        assertEquals(listOf("tomorrow at 7pm" to "2026-12-25T19:00"), found("Dinner tomorrow at 7pm?"))
        assertEquals(listOf("Friday at 7" to "2026-12-25T19:00"), found("Friday at 7 works"))
        assertEquals(listOf("sat at 9:30" to "2026-12-26T09:30"), found("sat at 9:30 then"))
        assertEquals(listOf("5 pm on Thursday" to "2026-12-24T17:00"), found("See you 5 pm on Thursday"))
        assertEquals(listOf("Thursday at noon" to "2026-12-31T12:00"), found("Thursday at noon"))
        assertEquals(listOf("next Tuesday, 10:15 am" to "2026-12-29T10:15"), found("next Tuesday, 10:15 am"))
        assertEquals(listOf("1/5 at 3:30 PM" to "2027-01-05T15:30"), found("Your appointment is 1/5 at 3:30 PM."))
        assertEquals(listOf("tonight 8pm" to "2026-12-24T20:00", "Sunday 11 am" to "2026-12-27T11:00"), found("tonight 8pm or Sunday 11 am"))
    }

    @Test fun findsWholeDays() {
        assertEquals(listOf("January 5th" to "2027-01-05"), found("It is due January 5th"))
        assertEquals(listOf("Dec 30, 2027" to "2027-12-30"), found("until Dec 30, 2027"))
        assertEquals(listOf("12/31/26" to "2026-12-31"), found("Expires 12/31/26"))
    }

    @Test fun leavesTalkAlone() {
        listOf("see you tomorrow", "Friday was fun, 3 of us came", "about 1/2 of it", "you may 5 times", "Feb 31 at 5pm", "today I ran 5 miles", "Call 555-010-2000", "open 24/7", "tomorrow 13pm")
            .forEach { assertEquals(it, emptyList<Pair<String, String>>(), found(it)) }
    }

    @Test fun findsParcels() {
        fun urls(text: String) = findParcels(text).map { it.url }
        assertEquals(listOf("https://www.ups.com/track?tracknum=1Z999AA10123456784"), urls("UPS: 1Z999AA10123456784 is on its way"))
        assertEquals(listOf("https://tools.usps.com/go/TrackConfirmAction?tLabels=9400100000000000000000"), urls("Track 9400 1000 0000 0000 0000 00."))
        assertEquals(listOf("https://www.fedex.com/fedextrack/?trknbr=123456789012"), urls("Your FedEx package 123456789012"))
        assertEquals(emptyList<String>(), urls("Order 123456789012 is ready, call 5550102000"))
    }
}
