package app.rcstext.utils

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters

/** A day, mostly with a time, named in a message. [begin] of a whole day is midnight UTC, as calendars want it. [end] is exclusive. */
data class EventTime(val start: Int, val end: Int, val begin: Long, val isAllDay: Boolean)

private const val WEEKDAY = "mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:rs|rsday|r)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?"
private const val MONTH = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
private const val DAY = """(?:(today|tonight|tomorrow|tmrw)|((?:this|next) )?($WEEKDAY)|($MONTH)\.? (\d{1,2})(?:st|nd|rd|th)?(?:,? (20\d{2}))?|(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?)"""
private const val TIME = """(?:(noon|midnight)|(\d{1,2})(?::(\d{2}))? ?([ap])(?:\.m\.|m\b)|(\d{1,2}):(\d{2}))"""
private const val LOOSE_HOUR = """(?:(?:at|@) ?(\d{1,2})(?![\d:/%]| ?[ap]\.?m\b))"""
private val DAY_FIRST = Regex("""(?<![\w/.$-])$DAY(?:(?:,? (?:at |@ ?|around |by )?)$TIME|,? $LOOSE_HOUR)?(?![\w/])""", RegexOption.IGNORE_CASE)
private val TIME_FIRST = Regex("""(?<![\w/.:$-])$TIME,? (?:on )?$DAY(?![\w/])""", RegexOption.IGNORE_CASE)
private val WORTH_A_LOOK = Regex("""\d|noon|midnight""", RegexOption.IGNORE_CASE)

/** Days are counted from when the message was sent. A bare "tomorrow" or "Friday" is left alone: without a time it is mostly talk. */
fun findEventTimes(text: String, sentAt: Long, zone: ZoneId = ZoneId.systemDefault()): List<EventTime> {
    if (!WORTH_A_LOOK.containsMatchIn(text)) return emptyList()
    val sent = Instant.ofEpochMilli(sentAt).atZone(zone).toLocalDateTime()
    val timeFirst = TIME_FIRST.findAll(text).mapNotNull { eventIn(it, dayAt = 7, timeAt = 1, looseAt = null, sent.toLocalDate(), sent.toLocalTime(), zone) }.toList()
    val dayFirst = DAY_FIRST.findAll(text).mapNotNull { eventIn(it, dayAt = 1, timeAt = 10, looseAt = 16, sent.toLocalDate(), sent.toLocalTime(), zone) }
        .filter { one -> timeFirst.none { it.start < one.end && one.start < it.end } }
    return (timeFirst + dayFirst).sortedBy { it.start }
}

private fun eventIn(match: MatchResult, dayAt: Int, timeAt: Int, looseAt: Int?, sentOn: LocalDate, sentTime: LocalTime, zone: ZoneId): EventTime? {
    val groups = match.groupValues
    val time = try { timeIn(groups, timeAt) ?: looseAt?.let { looseTime(groups[it]) } } catch (_: DateTimeException) { return null }
    val hasMonth = groups[dayAt + 3].isNotEmpty()
    val hasNumbers = groups[dayAt + 6].isNotEmpty()
    // "4/5" may be a fraction and "Friday" a figure of speech.
    if (time == null && !hasMonth && !(hasNumbers && groups[dayAt + 8].isNotEmpty())) return null
    if (time == null && groups[dayAt + 3].lowercase() in setOf("may", "march", "mar") && groups[dayAt + 3][0].isLowerCase()) return null
    val day = try { dayIn(groups, dayAt, sentOn, time, sentTime) } catch (_: DateTimeException) { return null } ?: return null
    val begin = if (time == null) day.atStartOfDay(ZoneOffset.UTC).toInstant() else day.atTime(time).atZone(zone).toInstant()
    return EventTime(match.range.first, match.range.last + 1, begin.toEpochMilli(), time == null)
}

private fun timeIn(groups: List<String>, at: Int): LocalTime? = when {
    groups[at].equals("noon", ignoreCase = true) -> LocalTime.NOON
    groups[at].isNotEmpty() -> LocalTime.MIDNIGHT
    groups[at + 1].isNotEmpty() -> {
        val hour = groups[at + 1].toInt()
        if (hour !in 1..12) throw DateTimeException("no such hour")
        LocalTime.of(hour % 12 + if (groups[at + 3].equals("p", ignoreCase = true)) 12 else 0, groups[at + 2].ifEmpty { "0" }.toInt())
    }
    groups[at + 4].isNotEmpty() -> guessHalf(groups[at + 4], groups[at + 5].toInt())
    else -> null
}

private fun looseTime(hour: String): LocalTime? = if (hour.isEmpty()) null else guessHalf(hour, 0)

/** People leave out AM and PM: "at 7" is the evening, "at 9" the morning. "07:30" and "19:30" are clear. */
private fun guessHalf(hour: String, minute: Int): LocalTime {
    val given = hour.toInt()
    return LocalTime.of(if (given in 1..7 && !hour.startsWith("0")) given + 12 else given, minute)
}

private fun dayIn(groups: List<String>, at: Int, sentOn: LocalDate, time: LocalTime?, sentTime: LocalTime): LocalDate? {
    val word = groups[at].lowercase()
    if (word.isNotEmpty()) return if (word.startsWith("to") && word != "tomorrow") sentOn else sentOn.plusDays(1)
    if (groups[at + 2].isNotEmpty()) {
        val wanted = DayOfWeek.entries.first { it.name.startsWith(groups[at + 2].take(3).uppercase()) }
        if (groups[at + 1].trim().equals("next", ignoreCase = true)) return sentOn.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(wanted))
        return if (sentOn.dayOfWeek == wanted && time != null && time > sentTime) sentOn else sentOn.with(TemporalAdjusters.next(wanted))
    }
    val month = if (groups[at + 3].isNotEmpty()) MONTHS.indexOf(groups[at + 3].take(3).lowercase()) + 1 else groups[at + 6].toInt()
    val dayOfMonth = groups[at + if (groups[at + 3].isNotEmpty()) 4 else 7].toInt()
    val year = groups[at + 5].ifEmpty { groups[at + 8] }
    if (year.isNotEmpty()) return LocalDate.of(if (year.length == 2) 2000 + year.toInt() else year.toInt(), month, dayOfMonth)
    val thisYear = LocalDate.of(sentOn.year, month, dayOfMonth)
    return if (thisYear < sentOn) LocalDate.of(sentOn.year + 1, month, dayOfMonth) else thisYear
}

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
