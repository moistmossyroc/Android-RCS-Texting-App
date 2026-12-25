package app.rcstext

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.utils.SendWay
import app.rcstext.utils.answerable
import app.rcstext.utils.contrast
import app.rcstext.utils.photoColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LastTextraTest {
    private fun message(text: String, isIncoming: Boolean = true, sentAt: Long = 1_000, isSystem: Boolean = false) = Message(
        id = "$sentAt$text", conversationId = "c", sentAt = sentAt, text = text, senderName = "Robin", isIncoming = isIncoming, isSystem = isSystem, isRcs = true, status = DeliveryStatus.RECEIVED,
    )

    @Test fun suggestsOnlyForAFreshQuestion() {
        val talk = listOf(message("Hi", isIncoming = false), message("Lunch tomorrow?"))
        assertEquals(2, answerable(talk, 2_000).size)
        assertTrue("too old", answerable(talk, 1_000 + 3 * 24 * 3_600_000L).isEmpty())
        assertTrue("I wrote last", answerable(talk + message("Yes", isIncoming = false), 2_000).isEmpty())
        assertTrue("a code", answerable(listOf(message("Your verification code is 118844")), 2_000).isEmpty())
        assertTrue("only a photo", answerable(listOf(message("")), 2_000).isEmpty())
        assertEquals(10, answerable(List(30) { message("Hello $it") }, 2_000).size)
        assertTrue(answerable(emptyList(), 0).isEmpty())
    }

    @Test fun findsThePhotosColor() {
        fun picture(vararg parts: Pair<Int, Int>) = parts.flatMap { (color, count) -> List(count) { color } }.toIntArray()
        val blue = photoColor(picture(0xFF1040D0.toInt() to 40, 0xFFC8B8A8.toInt() to 60))
        assertTrue("blue wins over beige", (blue and 0xFF) > (blue shr 16 and 0xFF))
        assertTrue("white text reads on it", contrast(blue, -1) >= 3)
        val red = photoColor(picture(0xFFD01818.toInt() to 100))
        assertTrue((red shr 16 and 0xFF) > (red and 0xFF) && (red shr 16 and 0xFF) > (red shr 8 and 0xFF))
        assertEquals("grey has none", 0, photoColor(picture(0xFF808080.toInt() to 100)))
        assertEquals("a speck is not enough", 0, photoColor(picture(0xFF1040D0.toInt() to 2, 0xFF909090.toInt() to 98)))
    }

    @Test fun separateMessagesNeverCountAsRcs() {
        assertEquals("stored by position", 4, SendWay.EACH.ordinal)
        assertTrue(SendWay.EACH.isNeverRcs && !SendWay.EACH.isByPhone && !SendWay.RCS.isNeverRcs)
    }
}
