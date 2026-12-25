package app.rcstext.utils

private const val SHORTEST_MS = 30L
private const val LONGEST_MS = 5_000L

/** How an alert vibrates. [timings] are milliseconds, off and on in turn, starting with off. Null is the phone's own default, empty is none. */
data class Vibration(val timings: List<Long>?) {
    val isPattern: Boolean get() = !timings.isNullOrEmpty()

    fun encoded(): String = timings?.joinToString(",") ?: DEFAULT_TEXT

    companion object {
        private const val DEFAULT_TEXT = "default"
        val PHONE_DEFAULT = Vibration(null)
        val NONE = Vibration(emptyList())

        fun decoded(text: String): Vibration = when (text) {
            DEFAULT_TEXT -> PHONE_DEFAULT
            "" -> NONE
            else -> text.split(',').map { it.toLongOrNull() }.let { if (null in it) PHONE_DEFAULT else Vibration(it.filterNotNull()) }
        }
    }
}

val VIBRATION_PRESETS: Map<String, Vibration> = linkedMapOf(
    "Phone's Default" to Vibration.PHONE_DEFAULT,
    "None" to Vibration.NONE,
    "Short" to Vibration(listOf(0, 150)),
    "Long" to Vibration(listOf(0, 800)),
    "Double" to Vibration(listOf(0, 150, 120, 150)),
    "Triple" to Vibration(listOf(0, 130, 110, 130, 110, 130)),
    "Short Long" to Vibration(listOf(0, 130, 130, 550)),
    "Heartbeat" to Vibration(listOf(0, 90, 110, 200, 480, 90, 110, 200)),
    "Gallop" to Vibration(listOf(0, 80, 70, 80, 70, 220, 180, 80, 70, 80, 70, 220)),
    "SOS" to Vibration(listOf(0, 100, 100, 100, 100, 100, 250, 300, 100, 300, 100, 300, 250, 100, 100, 100, 100, 100)),
)

fun vibrationName(vibration: Vibration): String = VIBRATION_PRESETS.entries.firstOrNull { it.value == vibration }?.key ?: "My Own"

/** Turns the moments a finger went down and up, in turn, into a vibration. */
fun tappedVibration(moments: List<Long>): Vibration =
    if (moments.size < 2) Vibration.NONE
    else Vibration(listOf(0L) + moments.take(moments.size / 2 * 2).zipWithNext { from, to -> (to - from).coerceIn(SHORTEST_MS, LONGEST_MS) })
