package app.rcstext.utils

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** "Today", "Yesterday", "Tue, Dec 22", or "Dec 22, 2023" in another year. */
fun dayName(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String {
    val day = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        day == today -> "Today"
        day == today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE, MMM d" else "MMM d, yyyy", locale))
    }
}

/** The days of a month in rows of seven that start on Sunday. Null where the month has no day. */
fun monthGrid(month: YearMonth): List<LocalDate?> {
    val before = month.atDay(1).dayOfWeek.value % 7
    val days = List<LocalDate?>(before) { null } + List(month.lengthOfMonth()) { month.atDay(it + 1) }
    return days + List((7 - days.size % 7) % 7) { null }
}

fun startOfDay(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
