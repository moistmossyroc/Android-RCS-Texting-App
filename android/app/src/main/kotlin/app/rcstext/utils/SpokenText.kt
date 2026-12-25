package app.rcstext.utils

private val LINK = Regex("""(?:https?://|www\.)\S+""")

/** What to say for some messages: who wrote each of them, unless it is only one. Links are only mentioned. */
fun spokenText(messages: List<Pair<String, String>>): List<String> = messages.map { (sender, text) ->
    val said = text.replace(LINK, "a link").trim()
    if (messages.size == 1 || sender.isEmpty() || said.isEmpty()) said else "$sender: $said"
}.filter { it.isNotEmpty() }

/** Android's voices take only so much at a time. Cut between words. */
fun inPieces(text: String, limit: Int): List<String> {
    if (text.length <= limit) return listOf(text)
    val end = text.lastIndexOf(' ', limit).takeIf { it > 0 } ?: limit
    return listOf(text.take(end)) + inPieces(text.drop(end).trimStart(), limit)
}
