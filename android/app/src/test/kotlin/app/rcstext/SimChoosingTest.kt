package app.rcstext

import app.rcstext.bridge.BridgeEvent
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.model.GoogleSim
import app.rcstext.model.SimCard
import app.rcstext.model.SimStatus
import app.rcstext.utils.chooseSim
import app.rcstext.utils.matchGoogleSim
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimChoosingTest {
    private val physical = SimCard(3, 0, "Main", 0, "g1", SimStatus.READY)
    private val esim = SimCard(2, 1, "Data", 0, "g2", SimStatus.READY)
    private val missing = physical.copy(status = SimStatus.MISSING)

    @Test fun theChatsOwnChoiceComesFirst() {
        assertEquals(esim, chooseSim(listOf(physical, esim), listOf(2, 3, 3, 3), true).sim)
        assertEquals(physical, chooseSim(listOf(physical, esim), listOf(0, 3, 2, 2), true).sim)
        assertEquals(esim, chooseSim(listOf(physical, esim), listOf(0, 0, 0, 2), true).sim)
        assertEquals(physical, chooseSim(listOf(physical, esim), listOf(0, 0, 0, 0), true).sim)
    }

    @Test fun aMissingSimHoldsTheMessageInsteadOfSwapping() {
        val choice = chooseSim(listOf(missing, esim), listOf(3, 0, 2, 2), onlyChosen = true)
        assertTrue(choice.isBlocked)
        assertEquals(missing, choice.wanted)
        assertNull(choice.sim)
    }

    @Test fun swappingOnlyHappensWhenAllowed() {
        val choice = chooseSim(listOf(missing, esim), listOf(3), onlyChosen = false)
        assertEquals(missing, choice.wanted)
        assertEquals(esim, choice.sim)
        assertTrue(chooseSim(listOf(missing), listOf(3), onlyChosen = false).isBlocked)
    }

    @Test fun noServiceIsNotASwap() =
        assertEquals(3, chooseSim(listOf(physical.copy(status = SimStatus.NO_SERVICE), esim), listOf(3), false).sim?.id)

    @Test fun withoutKnownSimsNothingIsBlocked() = assertTrue(!chooseSim(emptyList(), listOf(3), true).isBlocked)

    @Test fun googleSimsAreMatchedByNameOrNumberButNeverGuessed() {
        val one = GoogleSim("g1", 3, "Carrier A")
        val two = GoogleSim("g2", 2, "Carrier B")
        assertEquals(one, matchGoogleSim(physical, listOf(one, two)))
        assertEquals(two, matchGoogleSim(esim, listOf(one, two.copy(name = "data"))) ?.copy(name = "Carrier B"))
        assertNull(matchGoogleSim(physical, listOf(one, two.copy(name = "Main"))))
        assertNull(matchGoogleSim(physical, listOf(two)))
        // The slot is not what Google counts by.
        assertNull(matchGoogleSim(physical, listOf(two.copy(number = 1))))
    }

    @Test fun theBridgeIsToldWhichSim() {
        assertEquals("g2", JSONObject(BridgeProtocol.send("t", "c", "x", null, "", "g2")).getString("sim"))
        val sims = BridgeProtocol.parse("""{"ev":"sims","list":[{"id":"g1","number":1,"name":"A"}]}""")
        assertEquals(BridgeEvent.Sims(listOf(GoogleSim("g1", 1, "A"))), sims)
        val failed = BridgeProtocol.parse("""{"ev":"sent","id":"t","ok":false,"error":"e","no_sim":true}""") as BridgeEvent.SendResult
        assertTrue(failed.isSimMissing)
    }
}
