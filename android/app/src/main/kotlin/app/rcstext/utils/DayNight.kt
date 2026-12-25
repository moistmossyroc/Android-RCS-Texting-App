package app.rcstext.utils

import java.time.LocalTime
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** All in minutes since midnight. The night may run over midnight. */
fun isNight(now: Int, from: Int, to: Int): Boolean = if (from <= to) now in from until to else now >= from || now < to

fun minutesNow(): Int = LocalTime.now().let { it.hour * 60 + it.minute }

/** 21:30 is "9:30 PM". */
fun clockLabel(minutes: Int): String = "%d:%02d %s".format((minutes / 60 % 12).let { if (it == 0) 12 else it }, minutes % 60, if (minutes < 720) "AM" else "PM")

/** [override] is a time until which it is quiet, or loud when it is negative. Later the [isScheduled] hours count again. */
fun isQuietAt(now: Long, override: Long, isScheduled: Boolean): Boolean = if (now < abs(override)) override > 0 else isScheduled

/** The next time a clock shows [minutes]. */
fun nextTimeAt(minutes: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    val start = Instant.ofEpochMilli(now).atZone(zone)
    val today = start.toLocalDate().atTime(minutes / 60, minutes % 60).atZone(zone)
    return (if (today.isAfter(start)) today else today.plusDays(1)).toInstant().toEpochMilli()
}
