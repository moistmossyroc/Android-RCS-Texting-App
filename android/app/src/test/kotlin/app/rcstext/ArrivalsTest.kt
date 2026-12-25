package app.rcstext

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.utils.countArrivals
import org.junit.Assert.assertEquals
import org.junit.Test

class ArrivalsTest {
    private fun message(id: String, isIncoming: Boolean) = Message(id, "chat", 0, id, "", isIncoming, isSystem = false, isRcs = true, status = DeliveryStatus.SENT)
    private val before = listOf(message("a", true), message("b", false))

    @Test fun countsWhatCameInAndWhatWasJustWritten() {
        assertEquals(1, countArrivals(before, before + message("c", true)))
        assertEquals(1, countArrivals(before, before + message("tmp_1", false)))
        assertEquals(2, countArrivals(before, before + message("c", true) + message("d", true)))
    }

    @Test fun leavesOutTheSameMessageUnderAnotherId() {
        assertEquals(0, countArrivals(before + message("tmp_1", false), before + message("tmp_phone_1", false)))
        assertEquals(0, countArrivals(before + message("tmp_1", false), before + message("google-7", false)))
        assertEquals(0, countArrivals(before, before))
    }

    @Test fun leavesOutAChatBeingLoaded() {
        assertEquals(0, countArrivals(emptyList(), before))
        assertEquals(0, countArrivals(before, before + List(4) { message("n$it", true) }))
    }
}
