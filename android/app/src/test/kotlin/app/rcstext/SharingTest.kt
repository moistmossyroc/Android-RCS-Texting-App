package app.rcstext

import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.utils.ContactCard
import app.rcstext.utils.SkinTone
import app.rcstext.utils.chatAsText
import app.rcstext.utils.readContactCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharingTest {
    @Test fun readsContactCards() {
        val card = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Moss;Robin;;;\r\nFN:Robin\r\n  Moss\r\nitem1.TEL;TYPE=CELL:+1 555\\-0100\r\nTEL:5550101\r\nEMAIL:robin@example.org\r\nEND:VCARD\r\n"
        assertEquals(ContactCard("Robin Moss", listOf("+1 555-0100", "5550101"), listOf("robin@example.org")), readContactCard(card))
        assertEquals("Zo\u00EB L", readContactCard("BEGIN:VCARD\nFN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:Zo=C3=\n=AB L\nEND:VCARD")?.name)
        assertEquals("without a full name", "Robin Moss", readContactCard("BEGIN:VCARD\nN:Moss;Robin\nEND:VCARD")?.name)
        assertNull(readContactCard("hello"))
    }

    @Test fun tintsOnlyHands() {
        assertEquals("\uD83D\uDC4D\uD83C\uDFFD", SkinTone.MEDIUM.applyTo("\uD83D\uDC4D"))
        assertEquals("\u270C\uD83C\uDFFF", SkinTone.DARK.applyTo("\u270C\uFE0F"))
        assertEquals("\u2764\uFE0F", SkinTone.DARK.applyTo("\u2764\uFE0F"))
        assertEquals("\uD83D\uDC4D", SkinTone.NONE.applyTo("\uD83D\uDC4D"))
    }

    @Test fun writesOneLineForEachMessage() {
        fun message(text: String, isIncoming: Boolean) = Message("1", "c", 0, text, "", isIncoming, false, true, DeliveryStatus.RECEIVED)
        val lines = chatAsText("Robin", listOf(message("Hi", true), message("Yo", false))).trim().lines()
        assertEquals(4, lines.size)
        assertTrue(lines[2].endsWith("  Robin: Hi") && lines[3].endsWith("  Me: Yo"))
    }
}
