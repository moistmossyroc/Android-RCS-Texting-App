package app.rcstext.utils

/** What 100 % stands for. */
const val NORMAL_TEXT_SP = 16
const val SMALLEST_TEXT_SP = 10
const val LARGEST_TEXT_SP = 32

/** How far two fingers can go past the normal size, either way, before the text follows. About two steps. */
private const val STICKS = 1.14f

/** Where the fingers are for a text that has [size] now. */
fun fingersFor(size: Int): Float = if (size > NORMAL_TEXT_SP) size * STICKS else if (size < NORMAL_TEXT_SP) size / STICKS else size.toFloat()

/** The text size for a place of the fingers. It holds on to the normal size and goes on from there without a jump. */
fun textSizeFor(fingers: Float): Int {
    val share = fingers / NORMAL_TEXT_SP
    val shown = if (share > STICKS) share / STICKS else if (share < 1 / STICKS) share * STICKS else 1f
    return Math.round(NORMAL_TEXT_SP * shown).coerceIn(SMALLEST_TEXT_SP, LARGEST_TEXT_SP)
}

fun textPercent(size: Int): Int = Math.round(size * 100f / NORMAL_TEXT_SP)
