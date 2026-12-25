package app.rcstext

import app.rcstext.model.SearchFilter
import app.rcstext.model.SearchKind
import app.rcstext.model.SearchPerson
import app.rcstext.ui.LookTheme
import app.rcstext.utils.isNight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFilterTest {
    @Test fun emptyFilterAddsNothing() {
        assertEquals("" to emptyList<String>(), SearchFilter().conditions())
        assertFalse(SearchFilter(chatId = "a").isNarrowed)
    }

    @Test fun valuesMatchTheirQuestionMarks() {
        val (sql, values) = SearchFilter("chat", SearchPerson("Robin", "Robin Moss", "other"), SearchKind.PHOTOS, 5, 9, "Then").conditions()
        assertEquals(listOf("chat", "other", "Robin Moss"), values)
        assertEquals(values.size, sql.count { it == '?' })
        assertTrue(sql.startsWith(" AND ") && "sent_at >= 5" in sql && "sent_at < 9" in sql && "image/%" in sql)
        assertEquals(" AND is_incoming = 0", SearchFilter(person = SearchPerson.ME).conditions().first)
    }

    @Test fun nightRunsOverMidnight() {
        assertTrue(isNight(23 * 60, from = 21 * 60, to = 7 * 60))
        assertTrue(isNight(3 * 60, from = 21 * 60, to = 7 * 60))
        assertFalse(isNight(7 * 60, from = 21 * 60, to = 7 * 60))
        assertTrue(isNight(2 * 60, from = 60, to = 5 * 60))
        assertFalse(isNight(6 * 60, from = 60, to = 5 * 60))
        assertFalse("never", isNight(60, from = 60, to = 60))
    }

    @Test fun themesFromBeforeStillLoad() {
        assertEquals(LookTheme("Old", 1, 2, 3, 4, 5), LookTheme.decoded("Old|1|2|3|4|5"))
        val full = LookTheme("New", 1, 2, 3, 4, 5, 6, 7, 8, 9)
        assertEquals(full, LookTheme.decoded(full.encoded()))
    }
}
