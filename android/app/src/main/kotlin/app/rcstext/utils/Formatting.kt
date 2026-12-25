package app.rcstext.utils

import app.rcstext.model.Message
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** "7:42 PM" today, "Tue" within a week, "Mar 4" this year, "Mar 4, 2024" before that. */
fun shortTime(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String {
    val then = Instant.ofEpochMilli(timestamp).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val daysAgo = ChronoUnit.DAYS.between(then.toLocalDate(), today)
    val pattern = when {
        daysAgo <= 0L -> "h:mm a"
        daysAgo < 7L -> "EEE"
        then.year == today.year -> "MMM d"
        else -> "MMM d, yyyy"
    }
    return then.format(DateTimeFormatter.ofPattern(pattern, locale))
}

/** The time under a bubble. Adds the day when it isn't today. */
fun bubbleTime(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String {
    val clock = Instant.ofEpochMilli(timestamp).atZone(zone).format(DateTimeFormatter.ofPattern("h:mm a", locale))
    val short = shortTime(timestamp, now, zone, locale)
    return if (short == clock) clock else "$short, $clock"
}

/** "Jane Q Doe" -> "JD". Returns "#" for phone numbers and other names without letters. */
fun initials(name: String): String {
    val words = name.split(' ').filter { it.firstOrNull()?.isLetter() == true }
    return when (words.size) {
        0 -> "#"
        1 -> words[0].take(1).uppercase()
        else -> (words.first().take(1) + words.last().take(1)).uppercase()
    }
}

/** Black or white, whichever is easier to read on [background]. */
fun readableTextColor(background: Int): Int {
    return if (luminance(background) > 0.36) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
}

/** How well two colors can be told apart: 1 not at all, 21 black on white. Small icons need 3, text 4.5. */
fun contrast(one: Int, other: Int): Double = listOf(luminance(one), luminance(other)).sorted().let { (dark, light) -> (light + 0.05) / (dark + 0.05) }

/** White or black, whichever stands out more. */
fun clearestOn(background: Int): Int = listOf(-1, 0xFF111111.toInt()).maxBy { contrast(it, background) }

/** The same chat always gets the same colour. */
fun colorFor(key: String, palette: IntArray): Int = palette[Math.floorMod(key.hashCode(), palette.size)]

/** "Tue, Mar 4, 7:42 PM", for a moment that may lie ahead. */
fun fullTime(timestamp: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String =
    Instant.ofEpochMilli(timestamp).atZone(zone).format(DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", locale))

/** Quick choices for sending later. Leaves out "Later tonight" once it is evening. */
fun sendLaterChoices(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, Long>> {
    val today = Instant.ofEpochMilli(now).atZone(zone)
    fun at(daysAhead: Long, hour: Int) = today.toLocalDate().plusDays(daysAhead).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    val untilMonday = (8L - today.dayOfWeek.value).let { if (it == 0L) 7L else it }
    return listOf(
        "In 30 minutes" to now + 30 * 60_000L, "In 1 hour" to now + 60 * 60_000L, "In 3 hours" to now + 180 * 60_000L,
        "Later tonight" to at(0, 20), "Tomorrow morning" to at(1, 8), "Tomorrow afternoon" to at(1, 13),
        "Tomorrow evening" to at(1, 18), "Next Monday" to at(untilMonday, 8),
    ).filter { it.second > now }
}

/** "Today", "Tomorrow", then "Fri, Dec 25". */
fun wheelDays(today: LocalDate, count: Int, locale: Locale = Locale.US): List<String> = List(count) { ahead ->
    when (ahead) { 0 -> "Today"; 1 -> "Tomorrow"; else -> today.plusDays(ahead.toLong()).format(DateTimeFormatter.ofPattern("EEE, MMM d", locale)) }
}

/** [hour] counts from 0 for "12" to 11. */
fun wheelTime(today: LocalDate, daysAhead: Int, hour: Int, minute: Int, isPm: Boolean, zone: ZoneId): Long =
    today.plusDays(daysAhead.toLong()).atTime(hour + if (isPm) 12 else 0, minute).atZone(zone).toInstant().toEpochMilli()

/** The line between messages: "Tuesday, Dec 22 \u2022 8:56 PM", with the year when it isn't this one. */
fun separatorTime(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String {
    val then = Instant.ofEpochMilli(timestamp).atZone(zone)
    val isThisYear = then.year == Instant.ofEpochMilli(now).atZone(zone).year
    return then.format(DateTimeFormatter.ofPattern(if (isThisYear) "EEEE, MMM d \u2022 h:mm a" else "EEEE, MMM d, yyyy \u2022 h:mm a", locale))
}

private const val SEPARATOR_GAP_MS = 30 * 60_000L

/** A new day, a long pause, a switch between RCS and SMS or to another SIM starts with a line of its own. */
fun needsSeparator(previous: Message?, message: Message, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    return previous == null || message.sentAt - previous.sentAt > SEPARATOR_GAP_MS || previous.isRcs != message.isRcs ||
        previous.simId != 0 && message.simId != 0 && previous.simId != message.simId ||
        day(previous.sentAt) != day(message.sentAt)
}

/** "0:07" or "12:30". */
fun videoLength(milliseconds: Long): String = "%d:%02d".format(milliseconds / 60_000, milliseconds / 1000 % 60)

/** [color] with a [share] of [other] mixed in. */
fun mixColors(color: Int, other: Int, share: Float): Int = listOf(16, 8, 0).fold(0xFF000000.toInt()) { result, shift ->
    val from = color shr shift and 0xFF
    result or (Math.round(from + ((other shr shift and 0xFF) - from) * share) shl shift)
}

private fun luminance(color: Int): Double {
    fun linear(shift: Int): Double {
        val channel = (color shr shift and 0xFF) / 255.0
        return if (channel <= 0.03928) channel / 12.92 else Math.pow((channel + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
}

private const val ICON_CONTRAST = 3.5

/** [color], moved toward white or black only as far as an icon needs to stand out on [background]. */
fun visibleOn(color: Int, background: Int): Int {
    val target = if (luminance(background) < 0.18) -1 else 0xFF000000.toInt()
    return (0..10).map { mixColors(color, target, it / 10f) }.first { contrast(it, background) >= ICON_CONTRAST || it == target }
}

/** "7:42 PM", without the day: the line above the messages has it. */
fun receivedTime(timestamp: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): String = clock("h:mm a", timestamp, zone, locale)

/** "sent 4:10 PM", or with the day above the time when it was sent on another one. Short enough for a narrow column. */
fun sentEarlierLines(sentAt: Long, receivedAt: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.US): List<String> {
    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val time = clock("h:mm a", sentAt, zone, locale)
    return if (day(sentAt) == day(receivedAt)) listOf("sent $time")
    else listOf("sent " + clock(if (day(sentAt).year == day(receivedAt).year) "MMM d" else "MMM d, yy", sentAt, zone, locale), time)
}

private fun clock(pattern: String, timestamp: Long, zone: ZoneId, locale: Locale) = Instant.ofEpochMilli(timestamp).atZone(zone).format(DateTimeFormatter.ofPattern(pattern, locale))

/** "1 message", "1,204 messages". */
fun countOf(count: Int, what: String): String = "%,d %s".format(Locale.US, count, if (count == 1) what else what + "s")

/** Started days count as whole ones, and it never says 0 while something is still there. */
fun daysLeft(since: Long, days: Int, now: Long): Int = (days - (now - since) / 86_400_000L).toInt().coerceIn(1, days)
