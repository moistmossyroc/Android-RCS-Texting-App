package app.rcstext

import app.rcstext.ui.ColorShades
import app.rcstext.utils.CropBox
import app.rcstext.utils.videoLength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropBoxTest {
    private val topLeft = CropBox.Sides(left = true, top = true, right = false, bottom = false)
    private val bottomRight = CropBox.Sides(left = false, top = false, right = true, bottom = true)

    @Test fun movingStopsAtTheEdge() =
        assertEquals(CropBox(50f, 0f, 100f, 50f), CropBox(10f, 10f, 60f, 60f).moved(500f, -500f, 100f, 100f))

    @Test fun resizingStaysInsideAndNeverGetsTooSmall() {
        val box = CropBox(20f, 20f, 80f, 80f)
        assertEquals(CropBox(0f, 0f, 80f, 80f), box.resized(topLeft, -999f, -999f, 100f, 100f, 10f))
        assertEquals(CropBox(70f, 70f, 80f, 80f), box.resized(topLeft, 999f, 999f, 100f, 100f, 10f))
    }

    @Test fun aFixedShapeKeepsItsShapeAndItsOppositeCorner() {
        for (dx in listOf(-500f, -13f, 7f, 500f)) for (sides in listOf(topLeft, bottomRight)) {
            val box = CropBox.largest(300f, 200f, 1f).resized(sides, dx, 0f, 300f, 200f, 20f, 1f)
            assertEquals(box.width, box.height, 0.01f)
            assertTrue("$box", box.left >= 0 && box.top >= 0 && box.right <= 300.01f && box.bottom <= 200.01f && box.width >= 19.9f)
        }
    }

    @Test fun largestBoxIsCentered() = assertEquals(CropBox(50f, 0f, 250f, 200f), CropBox.largest(300f, 200f, 1f))

    @Test fun videoLengths() { assertEquals("0:07", videoLength(7_900)); assertEquals("12:30", videoLength(750_000)) }

    @Test fun everyShadeIsSolidAndFindsItself() {
        ColorShades.ALL.forEach { assertEquals(0xFF, it ushr 24); assertEquals(it, ColorShades.ALL[ColorShades.nearest(it)]) }
    }
}
