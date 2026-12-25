package app.rcstext

import app.rcstext.utils.swipeRestingPlace
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeRestTest {
    private fun rest(offset: Float, velocity: Float = 0f) = swipeRestingPlace(offset, velocity, 100f)

    @Test fun opensNextToItsButton() {
        assertEquals(100f, rest(40f), 0f)
        assertEquals("pulled far", 100f, rest(700f, 2000f), 0f)
        assertEquals(-100f, rest(-40f, -500f), 0f)
    }

    @Test fun closes() {
        assertEquals("hardly moved", 0f, rest(30f), 0f)
        assertEquals("on its way back", 0f, rest(-60f, 500f), 0f)
        assertEquals("pushed back a little", -100f, rest(-90f, 100f), 0f)
        assertEquals(0f, rest(0f, 900f), 0f)
    }
}
