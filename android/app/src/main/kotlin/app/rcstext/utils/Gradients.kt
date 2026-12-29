package app.rcstext.utils

import kotlin.math.abs

private const val DEEP_HUE = 270f
private const val DEEP_SHIFT = 8f
private const val LIGHT_SHIFT = 5f

/** As web pages write it. */
fun cssColor(color: Int): String = "#%06x".format(color and 0xFFFFFF)

/** What a bar is made of that melts into the screen: [corner] to [main] to [glow] at an angle, and whether its text also reads well on the background. */
data class BarTones(val corner: Int, val main: Int, val glow: Int, val isGentle: Boolean) {
    /** Where text and background go together the fade may run through the text. Otherwise it waits until below it. */
    val fadeFrom: Float get() = if (isGentle) 0.3f else 0.86f
}

/** What `BarDrawable` draws on the phone, for the wide and flat bar of the window on the computer. */
fun fadingBarCss(tones: BarTones, background: Int): String {
    val from = Math.round(tones.fadeFrom * 100)
    val fade = (0..4).joinToString(", ") { step -> (step / 4f).let { "color-mix(in srgb, ${cssColor(background)} ${Math.round(it * it * (3 - 2 * it) * 100)}%, transparent) ${Math.round(from + (100 - from) * it)}%" } }
    val slant = if (tones.isGentle) "linear-gradient(to bottom left, transparent 25%, color-mix(in srgb, ${cssColor(background)} 55%, transparent) 85%), " else ""
    return "linear-gradient($fade), " + slant +
        "radial-gradient(40% 150% at 84% 0, color-mix(in srgb, ${cssColor(tones.glow)} 70%, transparent), transparent), " +
        "linear-gradient(100deg, ${cssColor(tones.corner)}, ${cssColor(tones.main)} 40%)"
}

private const val CORNER_SHIFT = 20f
private const val GLOW_SHIFT = 24f
private val ORANGE = 14f..44f

/** The [amount] says how far the other tones are from [color]. Text that is readable on it stays readable on all of the bar. */
fun barTones(color: Int, background: Int, amount: Float = 1f): BarTones {
    val base = toHsv(color)
    val strength = amount.coerceAtMost(1.6f)
    val direction = if ((DEEP_HUE - base.hue + 180).mod(360f) - 180 < 0) -1 else 1
    fun tone(shift: Float, value: Float): Int = listOf(1f, 0.75f, 0.5f, 0.25f).map { share ->
        val hue = (base.hue + shift * strength * share).mod(360f)
        // Nothing turns orange by itself.
        val shown = if (hue in ORANGE && base.hue !in ORANGE) base.hue else hue
        toColor(Hsv(shown, base.saturation, (base.value * (1 + (value - 1) * strength * share)).coerceIn(0f, 1f)))
    }.firstOrNull { readableTextColor(it) == readableTextColor(color) } ?: color
    return BarTones(tone(direction * CORNER_SHIFT, 0.9f), color or 0xFF000000.toInt(), tone(-direction * GLOW_SHIFT, 1.1f), readableTextColor(background) == readableTextColor(color))
}

/** Hue 0 to 360, saturation and value 0 to 1. */
data class Hsv(val hue: Float, val saturation: Float, val value: Float)

fun toHsv(color: Int): Hsv {
    val red = (color shr 16 and 0xFF) / 255f
    val green = (color shr 8 and 0xFF) / 255f
    val blue = (color and 0xFF) / 255f
    val highest = maxOf(red, green, blue)
    val range = highest - minOf(red, green, blue)
    val hue = when {
        range == 0f -> 0f
        highest == red -> 60 * ((green - blue) / range).mod(6f)
        highest == green -> 60 * ((blue - red) / range + 2)
        else -> 60 * ((red - green) / range + 4)
    }
    return Hsv(hue, if (highest == 0f) 0f else range / highest, highest)
}

fun toColor(hsv: Hsv): Int {
    fun channel(offset: Int): Int {
        val position = (offset + hsv.hue / 60).mod(6f)
        val amount = hsv.value - hsv.value * hsv.saturation * minOf(position, 4 - position).coerceIn(0f, 1f)
        return Math.round(amount * 255)
    }
    return 0xFF000000.toInt() or (channel(5) shl 16) or (channel(3) shl 8) or channel(1)
}

/** Deep, plain and light, left to right, further apart with a higher [amount] and all the same at 0. Text that is readable on [color] stays readable on all three. */
fun gradientColors(color: Int, amount: Float = 1f): IntArray {
    val base = toHsv(color)
    val toDeepHue = (DEEP_HUE - base.hue + 180).mod(360f) - 180
    val direction = if (toDeepHue < 0) -1 else 1
    fun shifted(strength: Float, hueShift: Float, saturation: Float, value: Float): Int = toColor(Hsv(
        (base.hue + hueShift * strength).mod(360f),
        (base.saturation * (1 + (saturation - 1) * strength)).coerceIn(0f, 1f),
        (base.value * (1 + (value - 1) * strength)).coerceIn(0f, 1f),
    ))
    fun readable(make: (Float) -> Int): Int =
        listOf(1f, 0.75f, 0.5f, 0.25f).map { make(it * amount) }.firstOrNull { readableTextColor(it) == readableTextColor(color) } ?: color
    val deep = readable { shifted(it, direction * minOf(DEEP_SHIFT, abs(toDeepHue)), 1f, 0.84f) }
    val light = readable { shifted(it, -direction * LIGHT_SHIFT, 0.97f, 1.05f) }
    return intArrayOf(deep, color or 0xFF000000.toInt(), light)
}
