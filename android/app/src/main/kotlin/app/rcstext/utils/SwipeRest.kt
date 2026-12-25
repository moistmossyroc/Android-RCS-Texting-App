package app.rcstext.utils

import kotlin.math.abs
import kotlin.math.sign

private const val OPENS_FROM = 0.35f
private const val STAYS_FROM = 0.65f

/**
 * Where a row pulled aside comes to rest once it is let go: at 0, or next to its button of [buttonWidth].
 * [offset] and [velocity] are negative to the left. Moving back towards 0 closes it sooner.
 */
fun swipeRestingPlace(offset: Float, velocity: Float, buttonWidth: Float): Float {
    val isGoingBack = velocity * offset < 0
    val needed = buttonWidth * if (isGoingBack) STAYS_FROM else OPENS_FROM
    return if (abs(offset) > needed) sign(offset) * buttonWidth else 0f
}
