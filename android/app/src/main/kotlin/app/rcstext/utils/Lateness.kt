package app.rcstext.utils

import java.util.Locale

/** How late messages got here. [slowestMs] is the longest, of all [received]. */
data class Lateness(val received: Int, val late: Int, val slowestMs: Long)

fun describeLateness(lateness: Lateness): String = when {
    lateness.received == 0 -> "Nothing came in during the last 7 days."
    lateness.late == 0 -> "${countOf(lateness.received, "message")} in the last 7 days, none more than 5 minutes late."
    else -> "${countOf(lateness.received, "message")} in the last 7 days, %,d of them more than 5 minutes late. The slowest took ${durationOf(lateness.slowestMs)}. A phone that is off or has no signal counts too.".format(Locale.US, lateness.late)
}

fun durationOf(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "${ms / 1000} s"
        minutes < 60 -> "$minutes min"
        minutes < 48 * 60 -> "${minutes / 60} h ${minutes % 60} min"
        else -> "${minutes / (24 * 60)} days"
    }
}
