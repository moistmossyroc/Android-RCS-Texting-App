package app.rcstext.utils

import java.text.Normalizer

enum class AccentRule(val label: String) { NEVER("Never"), ALWAYS("Always"), WHEN_SHORTER("If Fewer SMS") }

private val ACCENTS = Regex("[\\u0300-\\u036f]")
private val PLAIN_SIGNS = mapOf('\u2018' to "'", '\u2019' to "'", '\u201C' to "\"", '\u201D' to "\"", '\u2013' to "-", '\u2014' to "-", '\u2026' to "...", '\u00A0' to " ")
private const val LONGEST_SMS = 160

/** "caf\u00E9" -> "cafe", curly quotes and long dashes become plain ones. Emoji and other alphabets stay. */
fun withoutAccents(text: String): String {
    val plain = Normalizer.normalize(Normalizer.normalize(text, Normalizer.Form.NFD).replace(ACCENTS, ""), Normalizer.Form.NFC)
    return buildString { plain.forEach { append(PLAIN_SIGNS[it] ?: it) } }
}

/** Cuts [text] into pieces that each fit in one SMS, between words where possible. */
fun splitForSms(text: String, countSms: (String) -> Int): List<String> {
    val pieces = mutableListOf<String>()
    var rest = text.trim()
    while (rest.isNotEmpty() && countSms(rest) > 1) {
        var end = minOf(LONGEST_SMS, rest.length)
        while (end > 1 && (countSms(rest.take(end)) > 1 || rest[end - 1].isHighSurrogate())) end--
        val lastSpace = rest.take(end + 1).indexOfLast { it.isWhitespace() }
        if (lastSpace > end / 2) end = lastSpace
        pieces += rest.take(end).trim()
        rest = rest.drop(end).trim()
    }
    if (rest.isNotEmpty()) pieces += rest
    return pieces.ifEmpty { listOf(text) }
}

/** The SMS that [text] goes out as. [countSms] says how many a text takes. */
fun smsTexts(text: String, accents: AccentRule, isSplit: Boolean, countSms: (String) -> Int): List<String> {
    val plain = if (accents == AccentRule.NEVER) text else withoutAccents(text)
    val chosen = if (accents == AccentRule.WHEN_SHORTER && countSms(plain) >= countSms(text)) text else plain
    return if (isSplit) splitForSms(chosen, countSms) else listOf(chosen)
}
