package app.rcstext.utils

/** What lies on the screen, each a step above the one before: a tile, something raised on it, and the thin edge of both. */
data class TileLayers(val tile: Int, val raised: Int, val edge: Int)

private val STEPS_ON_DARK = listOf(0x0C0D10, 0x15171C, 0x24272E)
private val STEPS_ON_LIGHT = listOf(0x0D0B08, 0x19160F, 0x2A251C)

/** The layers for any screen color: lighter steps on a dark one, darker steps on a light one. */
fun tileLayers(background: Int): TileLayers {
    val textColor = readableTextColor(background)
    val isDark = textColor == -1
    val usual = steppedLayers(background, if (isDark) STEPS_ON_DARK else STEPS_ON_LIGHT, if (isDark) 1 else -1)
    // On a color in between, the usual steps can end where the screen's text no longer reads. Then they go the other way.
    return if (readableTextColor(usual.raised) == textColor) usual else steppedLayers(background, STEPS_ON_DARK, if (isDark) -1 else 1)
}

private fun steppedLayers(background: Int, steps: List<Int>, direction: Int): TileLayers {
    val (tile, raised, edge) = steps.map { shifted(background, it, direction) }
    return TileLayers(tile, raised, edge)
}

private fun shifted(color: Int, step: Int, direction: Int): Int = listOf(16, 8, 0).fold(0xFF000000.toInt()) { made, shift ->
    made or ((((color shr shift) and 0xFF) + direction * ((step shr shift) and 0xFF)).coerceIn(0, 255) shl shift)
}
