package app.rcstext.utils

private const val QUOTE_LENGTH = 40

/** SMS and MMS can't say which message they answer, so the text does. Plain characters only: a single other one makes an SMS half as long. */
fun quoteLine(original: String): String {
    val line = original.trim().replace(Regex("\\s+"), " ")
    if (line.length <= QUOTE_LENGTH) return "Re: \"$line\""
    val cut = line.take(QUOTE_LENGTH)
    val whole = cut.substringBeforeLast(' ', cut).ifEmpty { cut }.dropLastWhile(Char::isHighSurrogate)
    return "Re: \"${whole.trimEnd(',', '.', ' ')}...\""
}

/** Once is enough, also when it is sent again. */
fun withQuote(original: String, answer: String): String {
    val quote = quoteLine(original)
    return if (answer.startsWith(quote)) answer else if (answer.isEmpty()) quote else "$quote\n$answer"
}
