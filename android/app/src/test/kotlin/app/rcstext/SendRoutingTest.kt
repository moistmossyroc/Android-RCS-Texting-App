package app.rcstext

import app.rcstext.model.Attachment
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.utils.MmsPart
import app.rcstext.utils.RCS_PATIENCE_MS
import app.rcstext.utils.RcsDownPlan
import app.rcstext.utils.SMS_PATIENCE_MS
import app.rcstext.utils.SendFacts
import app.rcstext.utils.SendRoute
import app.rcstext.utils.SendWay
import app.rcstext.utils.chooseRoute
import app.rcstext.utils.findPlaceholder
import app.rcstext.utils.mmsPartName
import app.rcstext.utils.writeMms
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SendRoutingTest {
    private val sms = SendFacts(isRcs = false, isOnGoogle = true, isConnected = false, isBroken = false, waitedMs = 0, plan = RcsDownPlan.ASK, canUsePhone = true)
    private val rcs = sms.copy(isRcs = true)

    @Test fun smsGoesOutWithoutGoogle() {
        assertEquals(SendRoute.GOOGLE, chooseRoute(sms.copy(isConnected = true)))
        assertEquals("just connecting", SendRoute.WAIT, chooseRoute(sms))
        assertEquals(SendRoute.PHONE, chooseRoute(sms.copy(waitedMs = SMS_PATIENCE_MS)))
        assertEquals(SendRoute.PHONE, chooseRoute(sms.copy(isBroken = true)))
        assertEquals("Google doesn't know this chat", SendRoute.PHONE, chooseRoute(sms.copy(isOnGoogle = false, isConnected = true)))
    }

    @Test fun saysWhenAndroidRefusesSms() {
        val refused = sms.copy(canUsePhone = false)
        assertEquals(SendRoute.BLOCKED, chooseRoute(refused.copy(isBroken = true)))
        assertEquals(SendRoute.BLOCKED, chooseRoute(refused.copy(isOffline = true)))
        assertEquals("just connecting", SendRoute.WAIT, chooseRoute(refused))
        assertEquals("Google sends it", SendRoute.GOOGLE, chooseRoute(refused.copy(isConnected = true)))
        assertEquals("SMS was never asked for", SendRoute.WAIT, chooseRoute(refused.copy(isRcs = true, isBroken = true)))
    }

    @Test fun rcsNeverBecomesSmsUnasked() {
        assertEquals(SendRoute.WAIT, chooseRoute(rcs.copy(waitedMs = 3_600_000)))
        assertEquals(SendRoute.ASK, chooseRoute(rcs.copy(isBroken = true)))
        assertEquals(SendRoute.WAIT, chooseRoute(rcs.copy(isBroken = true, plan = RcsDownPlan.WAIT)))
        assertEquals(SendRoute.PHONE, chooseRoute(rcs.copy(isBroken = true, plan = RcsDownPlan.SMS)))
    }

    @Test fun offlineSmsDoesNotWait() {
        assertEquals("still says connected", SendRoute.PHONE, chooseRoute(sms.copy(isConnected = true, isOffline = true)))
        assertEquals("may be back in a moment", SendRoute.WAIT, chooseRoute(rcs.copy(isConnected = true, isOffline = true)))
        assertEquals(SendRoute.ASK, chooseRoute(rcs.copy(isOffline = true, waitedMs = RCS_PATIENCE_MS)))
    }

    @Test fun theChosenWayWins() {
        val connected = rcs.copy(isConnected = true)
        assertEquals(SendRoute.PHONE, chooseRoute(connected.copy(way = SendWay.SMS)))
        assertEquals(SendRoute.PHONE, chooseRoute(connected.copy(way = SendWay.MMS)))
        assertEquals("never as something else", SendRoute.BLOCKED, chooseRoute(connected.copy(way = SendWay.SMS, canUsePhone = false)))
        assertEquals(SendRoute.GOOGLE, chooseRoute(connected.copy(way = SendWay.RCS)))
        assertEquals(SendRoute.WAIT, chooseRoute(rcs.copy(way = SendWay.RCS, isBroken = true, plan = RcsDownPlan.SMS)))
        assertEquals("the chat isn't RCS any more", SendRoute.ASK, chooseRoute(connected.copy(isRcs = false, way = SendWay.RCS)))
    }

    private fun message(id: String, text: String = "hi", at: Long = 1_000_000, status: DeliveryStatus = DeliveryStatus.SENDING, isIncoming: Boolean = false, files: Int = 0) = Message(
        id = id, conversationId = "c", sentAt = at, text = text, senderName = "", isIncoming = isIncoming, isSystem = false, isRcs = true, status = status,
        attachments = List(files) { Attachment(id, it, "image/jpeg", "", 0, "gm:$it") },
    )

    @Test fun findsTheCopyThatWouldShowTwice() {
        val own = message("tmp_a")
        assertEquals(own, findPlaceholder(message("77", "hi ", 1_002_000), listOf(own)))
        assertEquals("said to have failed, but it did arrive", "tmp_b", findPlaceholder(message("77"), listOf(message("tmp_b", status = DeliveryStatus.FAILED)))?.id)
        assertEquals("same text twice: the nearest", "tmp_b", findPlaceholder(message("77", at = 1_009_000), listOf(own, message("tmp_b", at = 1_008_000)))?.id)
    }

    @Test fun findsThePhotoThatCameBackAsTwoMessages() {
        val photo = message("tmp_a", files = 1)
        assertEquals("the caption", "tmp_a", findPlaceholder(message("77", at = 1_005_800), listOf(photo))?.id)
        assertNull("the photo waits for its caption", findPlaceholder(message("78", text = "", at = 1_005_800, files = 1), listOf(photo)))
        assertEquals("the photo, once the caption was here", "tmp_a", findPlaceholder(message("78", text = "", files = 1), listOf(photo.copy(text = "")))?.id)
        assertEquals("a text that says the same goes first", "tmp_b", findPlaceholder(message("77"), listOf(photo, message("tmp_b", at = 1_009_000)))?.id)
        assertNull("only RCS is split", findPlaceholder(message("77").copy(isRcs = false), listOf(photo)))
        val second = message("tmp_b", text = "", at = 1_000_001, files = 1)
        assertNull("could be the first or the second", findPlaceholder(message("78", text = "", files = 1), listOf(photo, second)))
        assertEquals("sent later by itself", "tmp_b", findPlaceholder(message("78", text = "", at = 1_060_000, files = 1), listOf(photo, second.copy(sentAt = 1_050_000)))?.id)
    }

    @Test fun leavesOtherMessagesAlone() {
        val own = message("tmp_a")
        assertNull(findPlaceholder(message("77", "other"), listOf(own)))
        assertNull(findPlaceholder(message("77", isIncoming = true), listOf(own)))
        assertNull("older than ours", findPlaceholder(message("77", at = 100_000), listOf(own)))
        assertNull("not handed over yet", findPlaceholder(message("77"), listOf(message("tmp_a", status = DeliveryStatus.QUEUED))))
        assertNull(findPlaceholder(message("77", files = 1), listOf(own)))
        assertNull("the phone's copy of what Google sent", findPlaceholder(message("sms:5"), listOf(own)))
        assertEquals("tmp_phone_a", findPlaceholder(message("sms:5"), listOf(own, message("tmp_phone_a")))?.id)
    }

    /** Reads back just enough to know that every length is right. */
    private class Reader(val bytes: ByteArray) {
        var at = 0
        fun byte() = bytes[at++].toInt() and 0xFF
        fun number(): Int { var value = 0; while (true) { val next = byte(); value = value shl 7 or (next and 0x7F); if (next < 0x80) return value } }
        fun text(): String { val start = at; while (byte() != 0) Unit; return String(bytes, start, at - 1 - start) }
        fun valueLength(): Int = byte().let { if (it == 31) number() else it }
        fun take(count: Int) = bytes.copyOfRange(at, at + count).also { at += count }
    }

    @Test fun mmsReadsBack() {
        val photo = ByteArray(70_000) { (it % 251).toByte() }
        val parts = listOf(MmsPart("text/plain", mmsPartName(0, "text.txt"), "h\u00E9 \uD83D\uDE00".toByteArray()), MmsPart("image/jpeg", mmsPartName(1, "my ph\u00F8to.jpg"), photo))
        val read = Reader(writeMms("T1", listOf("+15550100001", "5550100002"), parts))
        assertEquals(listOf(0x8C, 0x80, 0x98), List(3) { read.byte() })
        assertEquals("T1", read.text())
        assertEquals(listOf(0x8D, 0x92, 0x89, 1, 0x81, 0x97), List(6) { read.byte() })
        assertEquals("+15550100001/TYPE=PLMN", read.text())
        assertEquals(0x97, read.byte())
        assertEquals("5550100002/TYPE=PLMN", read.text())
        assertEquals(listOf(0x8A, 0x80, 0x86, 0x81, 0x90, 0x81, 0x84), List(7) { read.byte() })
        read.take(read.valueLength())
        val count = read.number()
        val datas = List(count) { val headers = read.number(); val size = read.number(); read.take(headers); read.take(size) }
        assertEquals(3, count)
        assertArrayEquals(parts[0].data, datas[1])
        assertArrayEquals(photo, datas[2])
        assertEquals("nothing left over", read.bytes.size, read.at)
        assertEquals("p1-my_ph_to.jpg", parts[1].name)
    }
}
