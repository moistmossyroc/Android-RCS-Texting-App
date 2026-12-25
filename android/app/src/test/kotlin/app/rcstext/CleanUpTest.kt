package app.rcstext

import app.rcstext.utils.FileCopies
import app.rcstext.utils.findCopies
import app.rcstext.utils.isNight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CleanUpTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(name: String, text: String, age: Long) = folder.newFile(name).apply { writeText(text); setLastModified(1_700_000_000_000 - age) }

    @Test fun findsOnlyFilesWithTheSameContent() {
        val files = listOf(file("a.jpg", "hello", 1000), file("b.jpg", "hello", 9000), file("c.jpg", "hellO", 5000), file("d.jpg", "other one", 0), file("e", "", 0), file("f", "", 0), file("g.jpg", "hello", 2000))
        assertEquals(listOf(FileCopies("b.jpg", listOf("g.jpg", "a.jpg"), 10)), findCopies(files))
        assertEquals(emptyList<FileCopies>(), findCopies(files.take(1)))
    }

    @Test fun quietHoursRunOverMidnight() {
        assertTrue(isNight(23 * 60, 22 * 60, 7 * 60))
        assertTrue(isNight(0, 22 * 60, 7 * 60))
        assertFalse(isNight(7 * 60, 22 * 60, 7 * 60))
        assertFalse("from and until the same is never", isNight(300, 300, 300))
    }
}
