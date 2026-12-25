package app.rcstext

import app.rcstext.model.Attachment
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.MessagePart
import app.rcstext.model.parts
import app.rcstext.model.picked
import app.rcstext.model.pickedFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePartsTest {
    private fun message(id: String, text: String, files: Int) = Message(
        id = id, conversationId = "c", sentAt = 1, text = text, senderName = "", isIncoming = true, isSystem = false, isRcs = true, status = DeliveryStatus.RECEIVED,
        attachments = List(files) { Attachment(id, it, "image/jpeg", "", 0, "gm:$it") },
    )
    private val bundle = message("a", "look", 3)

    @Test fun everyFileAndTheTextIsAPart() {
        assertEquals(listOf(0, 1, 2, MessagePart.TEXT), bundle.parts().map { it.position })
        assertEquals("no text to select", 2, message("b", "", 2).parts().size)
        assertEquals("an empty message can still be selected", 1, message("b", "", 0).parts().size)
    }

    @Test fun onlyWhatWasPickedIsUsed() {
        val picked = pickedFrom(listOf(bundle, message("b", "other", 0)), setOf(MessagePart("a", 1))).single()
        assertFalse(picked.isWhole)
        assertEquals(listOf(1), picked.chosen.attachments.map { it.position })
        assertEquals("", picked.chosen.text)
        assertEquals("look", bundle.picked(MessagePart("a", MessagePart.TEXT)).chosen.text)
    }

    @Test fun allPartsAreTheWholeMessage() {
        assertTrue(pickedFrom(listOf(bundle), bundle.parts().toSet()).single().isWhole)
        assertTrue(message("b", "", 1).picked(MessagePart("b", 0)).isWhole)
        assertEquals(bundle, bundle.picked().chosen)
    }
}
