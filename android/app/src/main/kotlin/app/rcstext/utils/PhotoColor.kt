package app.rcstext.utils

import kotlin.math.max
import kotlin.math.min

private const val HUE_STEPS = 24
private const val FEWEST_COLORFUL = 0.06f

/** The color a picture is remembered by, toned so that white text reads on it. 0 when it is nearly all grey. [pixels] are ARGB. */
fun photoColor(pixels: IntArray): Int {
    val weights = FloatArray(HUE_STEPS)
    pixels.forEach { pixel ->
        val (hue, saturation, value) = hsvOf(pixel)
        // Skin and wood fill most photos, so faint colors count for little.
        if (saturation > 0.25f && value > 0.2f) weights[(hue / 360 * HUE_STEPS).toInt() % HUE_STEPS] += saturation * saturation * value
    }
    val best = weights.indices.maxBy { weights[it] }
    if (weights[best] < pixels.size * FEWEST_COLORFUL) return 0
    return colorOfHsv((best + 0.5f) * 360 / HUE_STEPS, 0.62f, 0.66f)
}

private fun hsvOf(color: Int): Triple<Float, Float, Float> {
    val red = (color shr 16 and 0xFF) / 255f
    val green = (color shr 8 and 0xFF) / 255f
    val blue = (color and 0xFF) / 255f
    val high = max(red, max(green, blue))
    val range = high - min(red, min(green, blue))
    val hue = when {
        range == 0f -> 0f
        high == red -> 60 * (green - blue) / range
        high == green -> 60 * (blue - red) / range + 120
        else -> 60 * (red - green) / range + 240
    }
    return Triple((hue + 360) % 360, if (high == 0f) 0f else range / high, high)
}

private fun colorOfHsv(hue: Float, saturation: Float, value: Float): Int {
    fun part(offset: Int): Int { val k = (offset + hue / 60) % 6; return Math.round((value - value * saturation * max(0f, min(k, min(4 - k, 1f)))) * 255) }
    return 0xFF shl 24 or (part(5) shl 16) or (part(3) shl 8) or part(1)
}
