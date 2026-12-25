package app.rcstext.utils

/** A phone number or street address inside a message. [end] is exclusive. */
data class TextDetail(val kind: Kind, val start: Int, val end: Int, val text: String) {
    enum class Kind { PHONE, ADDRESS }
}

private val PHONE = Regex("""(?<![\w$#.@/+-])(?:\+?1[ .-]?)?(?:\(\d{3}\) ?|\d{3}[ .-]?)\d{3}[ .-]?\d{4}(?![\w@/]|[.-]\d)|(?<![\w+])\+\d{1,3}(?:[ .-]?\d{2,4}){2,4}(?!\w)""")

private const val STREET_KINDS = "street|st|avenue|ave|boulevard|blvd|road|rd|lane|ln|drive|dr|court|ct|circle|cir|place|pl|parkway|pkwy|highway|hwy|terrace|ter|trail|trl|way|square|sq"
/** These are everyday words or too short to trust, so in lowercase they don't make an address on their own. */
private val VAGUE_KINDS = setOf("drive", "court", "ct", "place", "pl", "way", "square", "sq", "circle", "trail", "ter", "st")
private const val STREET_WORD = """[A-Za-z0-9][A-Za-z0-9'\u2019-]{0,24}\.?"""
private val ADDRESS = Regex(
    """(?<![\w$#.,:/-])\d{1,6}[A-Za-z]?(?:-\d{1,5})? +((?:$STREET_WORD +){1,4}?)($STREET_KINDS)\b\.?(?: +(?:NE|NW|SE|SW|N|S|E|W)\b)?""" +
        """(?:,? +(?:apt|apartment|suite|ste|unit|#)\.? ?#?[A-Za-z0-9-]{1,6}\b)?""" +
        """(?:,?[ \n]+[A-Za-z][A-Za-z.' -]{1,30}?,? +[A-Z]{2}\b(?: +\d{5}(?:-\d{4})?)?)?""",
    RegexOption.IGNORE_CASE,
)
private val STATE_CODE = Regex(""" [A-Z]{2}(?: +\d{5}(?:-\d{4})?)?$""")
private val HAS_STATE = Regex(""",? +[A-Za-z]{2}(?: +\d{5}(?:-\d{4})?)?$""")
/** "20 minutes from the road" is not an address. */
private val NOT_IN_A_STREET = setOf(
    "a", "an", "the", "of", "to", "from", "in", "on", "at", "and", "or", "for", "is", "was", "are", "my", "your", "more", "min", "mins", "minute", "minutes",
    "hour", "hours", "hrs", "day", "days", "miles", "mile", "people", "times", "am", "pm", "blocks", "feet", "ft", "we", "i", "you", "this", "that", "down", "up",
)

/** Phone numbers and street addresses (US style), first to last, never overlapping. */
fun findDetails(text: String): List<TextDetail> {
    if (text.none { it.isDigit() }) return emptyList()
    val phones = if (text.count { it.isDigit() } < 7) emptyList() else PHONE.findAll(text).map { TextDetail(TextDetail.Kind.PHONE, it.range.first, it.range.last + 1, it.value) }.toList()
    val addresses = ADDRESS.findAll(text).mapNotNull(::addressIn).filter { address -> phones.none { it.start < address.end && address.start < it.end } }
    return (phones + addresses).sortedBy { it.start }
}

private fun addressIn(match: MatchResult): TextDetail? {
    val words = match.groupValues[1].trim().split(' ').filter { it.isNotEmpty() }
    val kind = match.groupValues[2]
    if (words.any { it.trimEnd('.').lowercase() in NOT_IN_A_STREET }) return null
    val isCapitalized = words.all { it[0].isUpperCase() || it[0].isDigit() }
    if (!isCapitalized && kind.lowercase() in VAGUE_KINDS && kind[0].isLowerCase() && !STATE_CODE.containsMatchIn(match.value)) return null
    // The pattern ignores case, so "123 Main St and then we" could end in a made-up state.
    val value = if (HAS_STATE.containsMatchIn(match.value) && !STATE_CODE.containsMatchIn(match.value)) match.value.substring(0, match.groups[2]!!.range.last + 1 - match.range.first) else match.value
    return TextDetail(TextDetail.Kind.ADDRESS, match.range.first, match.range.first + value.length, value)
}

private val CODE_WORD = Regex("""\b(?:code|passcode|otp|pin|password|verification|verify|2fa|one[- ]time)\b""", RegexOption.IGNORE_CASE)
private val CODE = Regex("""(?<![\w$#.,/:+-])(?:[A-Z]-)?(\d{4,8}|\d{3}[ -]\d{3}|(?=[A-Z]*\d)[A-Z0-9]{5,8})(?![\w/]|[.,:-]\d)""")

/** The one-time code in a sign-in text, without spaces or dashes. Null when the text isn't about a code. */
fun findCode(text: String): String? {
    val words = CODE_WORD.findAll(text).map { it.range }.toList().ifEmpty { return null }
    val phones = findDetails(text)
    val candidates = CODE.findAll(text).filter { found -> phones.none { it.start <= found.range.first && found.range.last < it.end } }
    fun distance(found: MatchResult) = words.minOf { word -> if (found.range.first > word.last) found.range.first - word.last else word.first - found.range.last }
    return candidates.minByOrNull(::distance)?.groupValues?.get(1)?.filter { it.isLetterOrDigit() }
}
