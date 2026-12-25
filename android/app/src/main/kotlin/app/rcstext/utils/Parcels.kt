package app.rcstext.utils

/** A tracking number inside a message, with the carrier's own page for it. [end] is exclusive. */
data class Parcel(val start: Int, val end: Int, val url: String)

private val UPS = Regex("""(?<!\w)1Z ?(?:[0-9A-Z] ?){15}[0-9A-Z](?!\w)""")
private val USPS = Regex("""(?<![\w-])9[2-5]\d{2}(?: ?\d{4}){4}(?: ?\d{2})?(?![\w-])""")
/** Only a row of digits, so the carrier has to be named too. */
private val FEDEX = Regex("""(?<![\w-])(?:\d{12}|\d{15}|\d{4} \d{4} \d{4})(?![\w-])""")
private val DHL = Regex("""(?<![\w-])\d{10}(?![\w-])""")

fun findParcels(text: String): List<Parcel> {
    if (text.count { it.isDigit() } < 9) return emptyList()
    fun found(pattern: Regex, page: String) = pattern.findAll(text).map { Parcel(it.range.first, it.range.last + 1, page + it.value.filterNot(Char::isWhitespace)) }.toList()
    val sure = found(UPS, "https://www.ups.com/track?tracknum=") + found(USPS, "https://tools.usps.com/go/TrackConfirmAction?tLabels=")
    val named = (if (text.contains("fedex", ignoreCase = true)) found(FEDEX, "https://www.fedex.com/fedextrack/?trknbr=") else emptyList()) +
        if (Regex("""\bdhl\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) found(DHL, "https://www.dhl.com/us-en/home/tracking.html?tracking-id=") else emptyList()
    return (sure + named.filter { one -> sure.none { it.start < one.end && one.start < it.end } }).sortedBy { it.start }
}
