package app.rcstext

import app.rcstext.model.Attachment
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.utils.areAlike
import app.rcstext.utils.fingersFor
import app.rcstext.utils.isCaptionOf
import app.rcstext.utils.quoteLine
import app.rcstext.utils.textSizeFor
import app.rcstext.utils.withQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyAndZoomTest {
    @Test fun holdsOnToTheNormalSize() {
        listOf(14.2f, 15f, 16f, 17f, 18f).forEach { assertEquals("at $it", 16, textSizeFor(it)) }
        assertEquals(17, textSizeFor(19.4f))
        assertEquals(15, textSizeFor(13.2f))
    }

    @Test fun startsWhereTheTextIs() = (10..32).forEach { assertEquals(it, textSizeFor(fingersFor(it))) }

    @Test fun neverSkipsASize() {
        val sizes = generateSequence(8f) { it + 0.05f }.takeWhile { it < 40 }.map(::textSizeFor).toList()
        assertEquals((10..32).toList(), sizes.distinct())
    }

    @Test fun quotesShortly() {
        assertEquals("Re: \"Lunch?\"\nSure", withQuote("Lunch?", "Sure"))
        assertEquals("Re: \"Dinner tomorrow at 7pm? Table is booked...\"", quoteLine("Dinner tomorrow at 7pm? Table is booked for four people"))
        assertEquals("Re: \"two lines\"", quoteLine("two\nlines"))
        val once = withQuote("Lunch?", "Sure")
        assertEquals(once, withQuote("Lunch?", once))
    }

    private fun sent(text: String, isRcs: Boolean, files: List<Attachment>) = Message("g1", "chat", 0, text, "", isIncoming = false, isSystem = false, isRcs = isRcs, status = DeliveryStatus.SENT, attachments = files)

    @Test fun knowsTheCaptionOfAPhoto() {
        val photo = listOf(Attachment("tmp_1", 0, "image/jpeg", "a.jpg", 1, "sent:a.jpg", path = "sent-a.jpg"))
        assertTrue(sent("Look", isRcs = true, emptyList()).isCaptionOf(photo))
        assertFalse(sent("Look", isRcs = true, photo).isCaptionOf(photo))
        assertFalse(sent("", isRcs = true, emptyList()).isCaptionOf(photo))
        assertFalse(sent("Look", isRcs = true, emptyList()).isCaptionOf(emptyList()))
        assertFalse(sent("Look", isRcs = false, emptyList()).isCaptionOf(photo))
    }

    @Test fun tellsPicturesApart() {
        val one = IntArray(256) { it }
        assertTrue(areAlike(one, IntArray(256) { (it + 4).coerceAtMost(255) }))
        assertFalse(areAlike(one, IntArray(256) { 255 - it }))
    }
}
