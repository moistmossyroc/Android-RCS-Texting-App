package app.rcstext.utils

import java.time.LocalTime

/** All in minutes since midnight. The night may run over midnight. */
fun isNight(now: Int, from: Int, to: Int): Boolean = if (from <= to) now in from until to else now >= from || now < to

fun minutesNow(): Int = LocalTime.now().let { it.hour * 60 + it.minute }

/** 21:30 is "9:30 PM". */
fun clockLabel(minutes: Int): String = "%d:%02d %s".format((minutes / 60 % 12).let { if (it == 0) 12 else it }, minutes % 60, if (minutes < 720) "AM" else "PM")
