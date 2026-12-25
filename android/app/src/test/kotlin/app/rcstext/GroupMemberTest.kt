package app.rcstext

import app.rcstext.model.GroupMember
import app.rcstext.model.Message
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.sentBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMemberTest {
    private val ann = GroupMember("5550100001", "Ann Lee", 7)
    private val bob = GroupMember("5550100002", "(555) 010-0002")

    @Test fun findsTheSenderByNameOrNumber() {
        val members = listOf(ann, bob)
        assertEquals(ann, members.sentBy("ann lee "))
        assertEquals(bob, members.sentBy("+1 555-010-0002"))
        assertNull(members.sentBy("Someone"))
        assertNull(members.sentBy(""))
    }

    @Test fun neverGuessesBetweenTwoPeopleWithOneName() =
        assertNull(listOf(ann, ann.copy(address = "5550100003")).sentBy("Ann Lee"))

    @Test fun onlyAnIncomingMessageWithNothingInItIsEmpty() {
        val empty = Message("1", "c", 0, "", "Ann Lee", isIncoming = true, isSystem = false, isRcs = false, status = DeliveryStatus.RECEIVED)
        assertTrue(empty.isEmptyIncoming)
        assertFalse(empty.copy(text = "hi").isEmptyIncoming)
        assertFalse(empty.copy(isIncoming = false).isEmptyIncoming)
        assertFalse(empty.copy(isSystem = true).isEmptyIncoming)
    }
}
