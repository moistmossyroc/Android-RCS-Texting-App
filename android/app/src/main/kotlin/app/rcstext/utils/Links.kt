package app.rcstext.utils

private val LINK = Regex("""(?<![\w@])(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)

/** Web links in a text, without the punctuation of the sentence around them. */
fun findLinks(text: String): List<String> = LINK.findAll(text).map { found ->
    var link = found.value.trimEnd('.', ',', '!', '?', ';', ':', '\'', '*', '_')
    while (link.endsWith(')') && link.count { it == ')' } > link.count { it == '(' }) link = link.dropLast(1).trimEnd('.', ',')
    link
}.filter { siteName(it).contains('.') }.distinct().toList()

/** "https://www.example.com/page" -> "example.com" */
fun siteName(link: String): String = link.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').removePrefix("www.").lowercase()

fun withScheme(link: String): String = if ("://" in link) link else "https://$link"
