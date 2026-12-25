package app.rcstext.utils

/** What the light does to a bar: how much of which color is mixed in at a time of the day. */
private class Light(val minute: Int, val color: Int, val share: Float)

private val NIGHT = 0xFF0B1440.toInt()
private val DAWN = 0xFFE57399.toInt()
private val DUSK = 0xFF9C3F9C.toInt()
private val LIGHTS = listOf(
    Light(0, NIGHT, 0.55f), Light(5 * 60, NIGHT, 0.55f), Light(7 * 60, DAWN, 0.35f), Light(10 * 60, DAWN, 0f),
    Light(16 * 60, DUSK, 0f), Light(19 * 60, DUSK, 0.45f), Light(22 * 60, NIGHT, 0.55f), Light(24 * 60, NIGHT, 0.55f),
)

/** [color] is untouched around noon. The text on it keeps its color, so where that would stop working there is less light. */
fun barColorAt(color: Int, minute: Int): Int {
    val next = LIGHTS.first { it.minute > minute }
    val last = LIGHTS.last { it.minute <= minute }
    val way = (minute - last.minute) / (next.minute - last.minute).toFloat()
    val light = mixColors(last.color, next.color, way)
    val share = last.share + (next.share - last.share) * way
    return listOf(1f, 0.75f, 0.5f, 0.25f).map { mixColors(color, light, share * it) }.firstOrNull { readableTextColor(it) == readableTextColor(color) } ?: color
}

/** How much of what is behind may show through a bar. Even something in the color of the bar's own text leaves that readable. */
fun glassShare(bar: Int, text: Int): Float = listOf(0.4f, 0.3f, 0.2f, 0.1f).firstOrNull { contrast(mixColors(bar, text, it), text) >= 3.0 } ?: 0f
