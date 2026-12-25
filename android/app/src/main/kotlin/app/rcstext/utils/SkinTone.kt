package app.rcstext.utils

/** Stored by position. */
enum class SkinTone(val label: String, private val codePoint: Int) {
    NONE("Yellow", 0), LIGHT("Light", 0x1F3FB), MEDIUM_LIGHT("Medium light", 0x1F3FC), MEDIUM("Medium", 0x1F3FD), MEDIUM_DARK("Medium dark", 0x1F3FE), DARK("Dark", 0x1F3FF);

    /** Hands and people get this tone, everything else stays as it is. */
    fun applyTo(emoji: String): String {
        if (codePoint == 0 || emoji.isEmpty()) return emoji
        val first = emoji.codePointAt(0)
        if (first !in TINTABLE) return emoji
        // The tone takes the place of the mark that asks for the colorful version.
        return String(Character.toChars(first)) + String(Character.toChars(codePoint)) + emoji.substring(Character.charCount(first)).removePrefix("\uFE0F")
    }
}

private val TINTABLE = "\uD83D\uDC4D\uD83D\uDC4E\uD83E\uDD37\uD83E\uDD26\uD83D\uDE4F\uD83D\uDC4F\uD83D\uDE4C\uD83D\uDCAA\uD83D\uDC4C\uD83E\uDD1E\u270C\uD83E\uDD1D\uD83D\uDC4B\uD83D\uDD95".codePoints().toArray().toSet()
