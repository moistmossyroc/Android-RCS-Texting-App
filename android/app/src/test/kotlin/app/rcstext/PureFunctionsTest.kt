package app.rcstext

import app.rcstext.bridge.BridgeEvent
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.model.ConnectionState
import app.rcstext.model.DeliveryStatus
import app.rcstext.bridge.PageKind
import app.rcstext.model.Message
import app.rcstext.model.Reaction
import app.rcstext.model.SyncProgress
import app.rcstext.utils.addressKey
import app.rcstext.utils.bubbleTime
import app.rcstext.utils.colorFor
import app.rcstext.utils.contactMatches
import app.rcstext.utils.deservesNotification
import app.rcstext.utils.fullTime
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.needsSeparator
import app.rcstext.utils.separatorTime
import app.rcstext.utils.sendLaterChoices
import app.rcstext.utils.findOwnNumbers
import app.rcstext.utils.initials
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.shortTime
import app.rcstext.utils.withoutOwnNumbers
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PureFunctionsTest {
    private fun at(year: Int, month: Int, day: Int, hour: Int): Long =
        ZonedDateTime.of(year, month, day, hour, 5, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun parsesAnIncomingRcsMessage() {
        val event = BridgeProtocol.parse(
            """{"ev":"msg","id":"9","conv":"3","ts":5000,"kind":"rcs","in":true,"status":"INCOMING_COMPLETE",
               "sender":"Ann","text":"hi","tmp":"","old":false,"name":"Ann"}""",
        ) as BridgeEvent.MessageReceived
        assertEquals("hi", event.message.text)
        assertEquals("3", event.message.conversationId)
        assertEquals(true, event.message.isRcs && event.message.isIncoming)
        assertEquals(DeliveryStatus.RECEIVED, event.message.status)
    }

    @Test fun parsesStatesAndSendResults() {
        assertEquals(BridgeEvent.State(ConnectionState.PHONE_SILENT, ""), BridgeProtocol.parse("""{"ev":"state","state":"phone_silent"}"""))
        assertNull((BridgeProtocol.parse("""{"ev":"sent","id":"a","ok":true}""") as BridgeEvent.SendResult).error)
        assertEquals("no", (BridgeProtocol.parse("""{"ev":"sent","id":"a","ok":false,"error":"no"}""") as BridgeEvent.SendResult).error)
        assertEquals(BridgeEvent.Ignored, BridgeProtocol.parse("""{"ev":"something new"}"""))
    }

    @Test fun commandsAreOneLineEvenWithLineBreaksInTheText() {
        val line = BridgeProtocol.send("tmp_1", "3", "two\nlines \"quoted\"", null, "", "")
        assertEquals(false, '\n' in line)
        assertEquals("two\nlines \"quoted\"", JSONObject(line).getString("text"))
    }

    @Test fun mapsGoogleDeliveryStatuses() {
        assertEquals(DeliveryStatus.READ, DeliveryStatus.fromGoogle("OUTGOING_DISPLAYED"))
        assertEquals(DeliveryStatus.DELIVERED, DeliveryStatus.fromGoogle("OUTGOING_DELIVERED"))
        assertEquals(DeliveryStatus.SENT, DeliveryStatus.fromGoogle("OUTGOING_COMPLETE"))
        assertEquals(DeliveryStatus.FAILED, DeliveryStatus.fromGoogle("OUTGOING_FAILED_GENERIC"))
        assertEquals(DeliveryStatus.SENDING, DeliveryStatus.fromGoogle("OUTGOING_SENDING"))
    }

    @Test fun matchesChatsHoweverNumbersAreWritten() {
        assertEquals(addressKey(listOf("+1 (555) 010-0123", "555-010-0199")), addressKey(listOf("5550100199", "+15550100123")))
        assertEquals("72975", addressKey(listOf("72975")))
        assertEquals("a@b.com", addressKey(listOf("A@B.com ")))
        val event = BridgeProtocol.parse("""{"ev":"conv","conv":{"id":"1","numbers":["+15550100123"]}}""")
        assertEquals("5550100123", (event as BridgeEvent.ConversationUpdated).conversation.addressKey)
    }

    @Test fun readsCookiesAndEmoji() {
        assertEquals(mapOf("SID" to "a", "OSID" to "b=="), BridgeProtocol.parseCookies("SID=a; OSID=b==; junk"))
        assertEquals(BridgeEvent.PairingEmoji("\uD83D\uDC36"), BridgeProtocol.parse("""{"ev":"emoji","emoji":"\uD83D\uDC36"}"""))
        val command = JSONObject(BridgeProtocol.pairWithGoogle(mapOf("SID" to "a"), "{}"))
        assertEquals("a", command.getJSONObject("cookies").getString("SID"))
    }

    @Test fun progressNeverClaimsToBeDoneEarly() {
        assertEquals("Work: 50%", SyncProgress("Work", 50_000, 100_000).label)
        assertEquals(99, SyncProgress("Work", 120, 100).percent)
        assertEquals(0, SyncProgress("Work", 5, 0).percent)
        assertEquals(BridgeEvent.ConversationListEnded(false), BridgeProtocol.parse("""{"ev":"convs_done","ok":false}"""))
    }

    @Test fun findsMySecondNumberAndLeavesItOut() {
        val mine = "5550000001"
        val keys = listOf("$mine,5551", "$mine,5552", "$mine,5553", "5554", "5555,5556")
        assertEquals(setOf(mine), findOwnNumbers(keys))
        assertEquals(emptySet<String>(), findOwnNumbers(listOf("5551", "5552,5553", "5554,5555")))
        val second = "5550000002"
        val bothSims = List(10) { "$mine,55$it" } + List(4) { "$second,66$it" } + List(3) { "777,88$it" }
        assertEquals(setOf(mine, second), findOwnNumbers(bothSims))
        assertEquals("5551", withoutOwnNumbers("$mine,5551", setOf(mine)))
        assertEquals("5551,5552", withoutOwnNumbers("$mine,5551,5552", setOf(mine)))
        assertEquals(mine, withoutOwnNumbers(mine, setOf(mine)))
    }

    @Test fun recognisesNumbersAndFindsContacts() {
        assertEquals(listOf(true, true, true, false, false, false), listOf("+1 (555) 010-0123", "72727", "a@b.co", "Ann", "12", "555x0100").map(::looksLikeAddress))
        assertEquals(true, contactMatches("Ann Lee", "+15550100123", "le"))
        assertEquals(true, contactMatches("Ann Lee", "+15550100123", "555-010"))
        assertEquals(false, contactMatches("Ann Lee", "+15550100123", "ee"))
        assertEquals(false, contactMatches("Ann Lee", "+15550100123", "bob 55"))
    }

    @Test fun sendLaterChoicesLieAhead() {
        val tuesdayNight = at(2026, 12, 22, 21)
        val choices = sendLaterChoices(tuesdayNight, ZoneOffset.UTC).toMap()
        assertEquals(true, choices.values.all { it > tuesdayNight })
        assertEquals(false, "Later tonight" in choices)
        assertEquals("Mon, Dec 28, 8:00 AM", fullTime(choices.getValue("Next Monday"), ZoneOffset.UTC))
        val monday = sendLaterChoices(at(2026, 12, 28, 7), ZoneOffset.UTC).toMap()
        assertEquals("Mon, Jan 4, 8:00 AM", fullTime(monday.getValue("Next Monday"), ZoneOffset.UTC))
    }

    @Test fun separatorsMarkDaysPausesAndTypeChanges() {
        fun message(time: Long, isRcs: Boolean = true) = Message("m", "1", time, "", "", true, false, isRcs, DeliveryStatus.RECEIVED)
        val evening = message(at(2026, 12, 22, 20))
        assertEquals(true, needsSeparator(null, evening, ZoneOffset.UTC))
        assertEquals(false, needsSeparator(evening, message(evening.sentAt + 60_000), ZoneOffset.UTC))
        assertEquals(true, needsSeparator(evening, message(evening.sentAt + 60_000, isRcs = false), ZoneOffset.UTC))
        assertEquals(true, needsSeparator(evening, message(evening.sentAt + 3_600_000), ZoneOffset.UTC))
        assertEquals("Tuesday, Dec 22 \u2022 8:05 PM", separatorTime(evening.sentAt, evening.sentAt, ZoneOffset.UTC))
        assertEquals("Tuesday, Dec 22, 2026 \u2022 8:05 PM", separatorTime(evening.sentAt, at(2027, 1, 2, 8), ZoneOffset.UTC))
    }

    @Test fun reactionsSurviveBeingStored() {
        val reactions = listOf(Reaction("\uD83D\uDC4D", 2, true), Reaction("\u2764\uFE0F", 1, false))
        assertEquals(reactions, Reaction.decode(Reaction.encode(reactions)))
        assertEquals(emptyList<Reaction>(), Reaction.decode(""))
    }

    @Test fun readsAttachments() {
        val event = BridgeProtocol.parse(
            """{"ev":"msgs","conv":"9","tag":"history","next_id":"","list":[{"id":"5","conv":"9","files":[""" +
                """{"id":"m1","key":"AQ==","mime":"image/png","size":7},{"id":"m2","preview":true,"mime":"video/mp4"}]}]}""",
        ) as BridgeEvent.Messages
        val (photo, video) = event.messages.single().attachments
        assertEquals(PageKind.HISTORY, event.kind)
        assertEquals(null, event.next)
        assertEquals("gm:m1", photo.source)
        assertEquals("AQ==", photo.key)
        assertEquals(listOf(true, "m2", 1), listOf(video.isPreview, video.sourceId, video.position))
        assertEquals("Photo", event.messages.single().previewText)
    }

    @Test fun onlyNewIncomingMessagesNotify() {
        val now = at(2026, 12, 22, 20)
        fun message(minutesAgo: Int, isIncoming: Boolean = true) = Message(
            id = "1", conversationId = "1", sentAt = now - minutesAgo * 60_000L, text = "", senderName = "",
            isIncoming = isIncoming, isSystem = false, isRcs = true, status = DeliveryStatus.RECEIVED,
        )
        assertEquals(true, deservesNotification(message(minutesAgo = 1), now))
        assertEquals(false, deservesNotification(message(minutesAgo = 60), now))
        assertEquals(false, deservesNotification(message(minutesAgo = 1, isIncoming = false), now))
    }

    @Test fun formatsTimes() {
        val now = at(2026, 12, 22, 20)
        assertEquals("7:05 PM", shortTime(at(2026, 12, 22, 19), now, ZoneOffset.UTC))
        assertEquals("Sun", shortTime(at(2026, 12, 20, 19), now, ZoneOffset.UTC))
        assertEquals("Mar 4", shortTime(at(2026, 3, 4, 19), now, ZoneOffset.UTC))
        assertEquals("Mar 4, 2024", shortTime(at(2024, 3, 4, 19), now, ZoneOffset.UTC))
        assertEquals("7:05 PM", bubbleTime(at(2026, 12, 22, 19), now, ZoneOffset.UTC))
        assertEquals("Sun, 7:05 PM", bubbleTime(at(2026, 12, 20, 19), now, ZoneOffset.UTC))
    }

    @Test fun picksInitialsAndColors() {
        assertEquals("JD", initials("Jane Q Doe"))
        assertEquals("M", initials("Mom"))
        assertEquals("#", initials("+1 555 0100"))
        assertEquals(-1, readableTextColor(0xFF1976D2.toInt()))
        assertEquals(0xFF111111.toInt(), readableTextColor(0xFFF9A825.toInt()))
        assertEquals(colorFor("a", intArrayOf(1, 2, 3)), colorFor("a", intArrayOf(1, 2, 3)))
    }

    @Test fun theTimeWheelsGiveTheRightMoment() {
        val day = java.time.LocalDate.of(2026, 12, 23)
        assertEquals(listOf("Today", "Tomorrow", "Fri, Dec 25"), app.rcstext.utils.wheelDays(day, 3))
        fun at(days: Int, hour: Int, minute: Int, isPm: Boolean) = java.time.Instant.ofEpochMilli(app.rcstext.utils.wheelTime(day, days, hour, minute, isPm, ZoneOffset.UTC)).toString()
        assertEquals("2026-12-23T00:05:00Z", at(0, 0, 5, false)) // 12:05 AM
        assertEquals("2026-12-23T12:00:00Z", at(0, 0, 0, true)) // noon
        assertEquals("2027-01-01T23:59:00Z", at(9, 11, 59, true))
    }

    @Test fun colorsSurviveTheTripThroughHsv() {
        listOf(0xFF1976D2, 0xFFD32F2F, 0xFF388E3C, 0xFFF9A825, 0xFF000000, 0xFFFFFFFF, 0xFF808080).map { it.toInt() }.forEach { color ->
            assertEquals(color, app.rcstext.utils.toColor(app.rcstext.utils.toHsv(color)))
        }
    }

    @Test fun textStaysReadableOnTheWholeGradient() {
        val levels = listOf(0x00, 0x33, 0x66, 0x99, 0xCC, 0xFF)
        for (red in levels) for (green in levels) for (blue in levels) {
            val color = 0xFF000000.toInt() or (red shl 16) or (green shl 8) or blue
            val onColor = app.rcstext.utils.readableTextColor(color)
            app.rcstext.utils.gradientColors(color).forEach { assertEquals(onColor, app.rcstext.utils.readableTextColor(it)) }
        }
    }
}
