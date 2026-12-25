package app.rcstext

import app.rcstext.ui.LookTheme
import app.rcstext.utils.BRIDGE_PATIENCE_MS
import app.rcstext.utils.BridgeFacts
import app.rcstext.utils.BridgeProblem
import app.rcstext.utils.LooseSearch
import app.rcstext.utils.findBridgeProblem
import app.rcstext.utils.gradientColors
import app.rcstext.utils.searchSnippet
import app.rcstext.utils.visibleOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LooseSearchTest {
    private fun ranked(typed: String, vararg texts: String) =
        texts.mapNotNull { text -> LooseSearch(typed).match(text)?.let { text to it.score } }.sortedByDescending { it.second }.map { it.first }

    @Test fun exactComesFirstAndLooseLast() {
        val expected = listOf("dinner tonight?", "tonight we have dinner", "dinners tonight", "diner tonight", "dinner on Friday")
        assertEquals(expected, ranked("dinner tonight", *expected.reversed().toTypedArray(), "see you at noon"))
    }

    @Test fun forgivesTypos() {
        listOf("tommorow" to "see you tomorrow", "resturant" to "the restaurant is closed", "teh" to null, "recieve" to "did you receive it", "cafe" to "at the Caf\u00E9")
            .forEach { (typed, text) -> if (text != null) assertNotNull(typed, LooseSearch(typed).match(text)) }
        assertNull(LooseSearch("cat").match("a car"))
        assertNull(LooseSearch("dinner at").match("look at this"))
        assertNull(LooseSearch("").match("anything"))
    }

    @Test fun marksWhatMatched() {
        val text = "Pick up MILK"
        assertEquals(listOf("MILK"), LooseSearch("milk").match(text)!!.ranges.map(text::substring))
        val long = "word ".repeat(60) + "milk please"
        val (cut, ranges) = searchSnippet(long, LooseSearch("milk").match(long)!!.ranges)
        assertEquals("milk", cut.substring(ranges.single()))
        assertTrue(cut.length < 60)
    }

    @Test fun hundredThousandMessagesAreQuick() {
        val search = LooseSearch("dinner tomorow")
        val texts = List(1000) { "This is message number $it about nothing in particular, written on a normal day" }
        val started = System.nanoTime()
        repeat(100) { texts.forEach(search::match) }
        val ms = (System.nanoTime() - started) / 1_000_000
        println("100k messages: $ms ms")
        assertTrue("$ms ms", ms < 4000)
    }

    private val healthy = BridgeFacts(wasPaired = true, isPaired = true, isSignedOut = false, canSeeAlerts = true, silentFor = 0, failingFor = 0, wasRestarted = false)
    private val long = BRIDGE_PATIENCE_MS + 1

    @Test fun findsWhatIsBroken() {
        assertNull(findBridgeProblem(healthy))
        assertEquals(BridgeProblem.SIGNED_OUT, findBridgeProblem(healthy.copy(isPaired = false)))
        assertEquals(BridgeProblem.SIGNED_OUT, findBridgeProblem(healthy.copy(isSignedOut = true, canSeeAlerts = false)))
        assertEquals(BridgeProblem.NO_ALERT_ACCESS, findBridgeProblem(healthy.copy(canSeeAlerts = false)))
        assertEquals(BridgeProblem.NOT_ANSWERING, findBridgeProblem(healthy.copy(silentFor = long)))
        assertEquals(BridgeProblem.NOT_CONNECTING, findBridgeProblem(healthy.copy(failingFor = long, wasRestarted = true)))
    }

    @Test fun noFalseAlarms() {
        assertNull("not restarted yet", findBridgeProblem(healthy.copy(failingFor = long)))
        assertNull("just slow", findBridgeProblem(healthy.copy(failingFor = 5_000, wasRestarted = true)))
        assertNull("never paired", findBridgeProblem(healthy.copy(wasPaired = false, isPaired = false, canSeeAlerts = false)))
    }

    @Test fun themesAreReadableAndSurviveStoring() {
        LookTheme.ALL.forEach { theme ->
            assertEquals(theme, LookTheme.decoded(theme.encoded()))
            val background = if (theme.background == 0) 0xFF000000.toInt() else theme.background
            assertEquals(theme.name, theme.highlight, visibleOn(theme.highlight, background))
        }
        assertEquals(LookTheme.ALL.size, LookTheme.ALL.map { it.name }.distinct().size)
        assertNull(LookTheme.decoded("broken|1"))
        assertEquals(1, gradientColors(0xFF1976D2.toInt(), 0f).distinct().size)
    }
}
