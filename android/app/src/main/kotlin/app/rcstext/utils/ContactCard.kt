package app.rcstext.utils

/** What is shown of a contact someone sent. */
data class ContactCard(val name: String, val numbers: List<String>, val emails: List<String>)

/** Reads the first contact of a vCard file, versions 2.1 to 4. Null when there is none in it. */
fun readContactCard(text: String): ContactCard? {
    if (!text.contains("BEGIN:VCARD", ignoreCase = true)) return null
    val fields = unfolded(text).takeWhile { !it.equals("END:VCARD", ignoreCase = true) }.mapNotNull { line ->
        val at = line.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
        val properties = line.substring(0, at).split(';')
        val isQuoted = properties.drop(1).any { "QUOTED-PRINTABLE" in it.uppercase() }
        val value = line.substring(at + 1).let { if (isQuoted) decodeQuotedPrintable(it) else it }
        properties.first().substringAfterLast('.').uppercase() to value
    }
    fun all(name: String) = fields.filter { it.first == name }.map { plain(it.second) }.filter { it.isNotEmpty() }.distinct()
    val parts = fields.firstOrNull { it.first == "N" }?.second?.split(';').orEmpty().map(::plain)
    val name = all("FN").firstOrNull() ?: listOfNotNull(parts.getOrNull(1), parts.getOrNull(0)).filter { it.isNotEmpty() }.joinToString(" ")
    return ContactCard(name, all("TEL").map { it.removePrefix("tel:") }, all("EMAIL"))
}

/** A long line goes on in the next one, which then starts with a space, or after a "=" in quoted-printable. */
private fun unfolded(text: String): List<String> = buildList {
    text.lineSequence().forEach { line ->
        val before = lastOrNull()
        when {
            before != null && (line.startsWith(' ') || line.startsWith('\t')) -> set(lastIndex, before + line.drop(1))
            before != null && before.endsWith('=') && "QUOTED-PRINTABLE" in before.uppercase() -> set(lastIndex, before.dropLast(1) + line)
            else -> add(line)
        }
    }
}

private fun plain(value: String) = value.replace("\\n", " ", ignoreCase = true).replace("\\", "").trim()

private fun decodeQuotedPrintable(text: String): String {
    val bytes = java.io.ByteArrayOutputStream()
    var index = 0
    while (index < text.length) {
        val code = if (text[index] == '=') text.substring(index + 1, minOf(index + 3, text.length)).toIntOrNull(16) else null
        if (code == null) bytes.write(text[index++].toString().toByteArray()) else { bytes.write(code); index += 3 }
    }
    return bytes.toString("UTF-8")
}
