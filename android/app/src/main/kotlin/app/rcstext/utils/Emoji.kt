package app.rcstext.utils

private const val JOINER = 0x200D
private const val EMOJI_LOOK = 0xFE0F
private const val KEYCAP = 0x20E3
private val SKIN_TONES = 0x1F3FB..0x1F3FF
private val FLAG_LETTERS = 0x1F1E6..0x1F1FF
private val TAGS = 0xE0020..0xE007F // the England, Scotland and Wales flags
private val PICTURES = listOf(0x1F000..0x1FAFF, 0x2600..0x27BF, 0x2300..0x23FF, 0x2B00..0x2BFF, 0x2190..0x21FF, 0x25A0..0x25FF, 0x2900..0x297F)
private val SINGLES = setOf(0x00A9, 0x00AE, 0x203C, 0x2049, 0x2122, 0x2139, 0x3030, 0x303D, 0x3297, 0x3299)

/** How many emoji [text] is made of, counting a joined one like a family once. 0 when there is anything else in it. */
fun emojiCount(text: String): Int {
    val points = text.codePoints().toArray().filter { !Character.isWhitespace(it) }
    var count = 0
    var openFlag = false
    var index = 0
    while (index < points.size) {
        val point = points[index]
        val isJoined = index > 0 && points[index - 1] == JOINER
        when {
            point == JOINER || point == EMOJI_LOOK || point in SKIN_TONES && index > 0 || point in TAGS -> Unit
            point in FLAG_LETTERS -> { if (!openFlag) count++; openFlag = !openFlag; index++; continue }
            point < 0x80 -> { // 1️⃣ is a digit, an optional look and the keycap
                val next = if (points.getOrNull(index + 1) == EMOJI_LOOK) index + 2 else index + 1
                if (points.getOrNull(next) != KEYCAP) return 0
                count++
                index = next
            }
            point in SINGLES || PICTURES.any { point in it } -> if (!isJoined) count++
            else -> return 0
        }
        openFlag = false
        index++
    }
    return count
}

/** How much larger a message of nothing but emoji is drawn. 1 is a normal message. */
fun emojiScale(text: String): Float = if (text.length > 120) 1f else when (emojiCount(text)) { 1 -> 2.8f; 2, 3 -> 2.2f; 4, 5, 6 -> 1.6f; else -> 1f }
