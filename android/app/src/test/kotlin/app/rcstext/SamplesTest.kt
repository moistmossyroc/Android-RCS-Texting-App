package app.rcstext

import app.rcstext.utils.clockTime
import app.rcstext.utils.toBytes
import app.rcstext.utils.toSpeechSamples
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SamplesTest {
    @Test fun mixesAndSlowsDown() {
        assertArrayEquals("both sides become one", shortArrayOf(150, -50), toSpeechSamples(shortArrayOf(100, 200, -100, 0), 2, 16_000, 16_000))
        assertArrayEquals("48 to 16 kHz", shortArrayOf(20, 50), toSpeechSamples(shortArrayOf(10, 20, 30, 40, 50, 60), 1, 48_000, 16_000))
        assertArrayEquals("8 to 16 kHz", shortArrayOf(0, 50, 100, 100), toSpeechSamples(shortArrayOf(0, 100), 1, 8_000, 16_000))
        assertEquals("44.1 kHz keeps its length", 16_000, toSpeechSamples(ShortArray(88_200), 2, 44_100, 16_000).size)
        assertEquals(0, toSpeechSamples(ShortArray(0), 1, 8_000, 16_000).size)
    }

    @Test fun writesLowByteFirst() = assertArrayEquals(byteArrayOf(2, 1, -1, -1), shortArrayOf(0x0102, -1).toBytes())
    @Test fun showsTime() { assertEquals("0:05", clockTime(5_400)); assertEquals("12:00", clockTime(720_000)) }
}
