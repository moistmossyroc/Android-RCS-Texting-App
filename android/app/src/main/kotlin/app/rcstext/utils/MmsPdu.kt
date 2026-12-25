package app.rcstext.utils

import java.io.ByteArrayOutputStream

class MmsPart(val mimeType: String, val name: String, val data: ByteArray)

/** Writes an outgoing MMS (M-Send.req, OMA MMS encapsulation 1.2), which Android then hands to the carrier. */
fun writeMms(transactionId: String, recipients: List<String>, parts: List<MmsPart>): ByteArray = ByteArrayOutputStream().apply {
    header(0x8C, 0x80) // message type: m-send-req
    write(0x98); text(transactionId)
    header(0x8D, 0x92) // version 1.2
    write(0x89); write(1); write(0x81) // from: the carrier fills in the number
    recipients.forEach { write(0x97); text(if ('@' in it) it else "$it/TYPE=PLMN") }
    header(0x8A, 0x80) // class: personal
    header(0x86, 0x81) // no delivery report
    header(0x90, 0x81) // no read report

    val layout = MmsPart("application/smil", "layout.smil", layoutOf(parts).toByteArray())
    val type = ByteArrayOutputStream().apply {
        write(0xB3) // multipart/related
        write(0x8A); text("<${layout.name}>") // start
        write(0x89); text(layout.mimeType) // type of the start part
    }.toByteArray()
    write(0x84); valueLength(type.size); write(type)
    number(parts.size + 1)
    (listOf(layout) + parts).forEach { part ->
        val headers = partHeaders(part)
        number(headers.size)
        number(part.data.size)
        write(headers)
        write(part.data)
    }
}.toByteArray()

private fun partHeaders(part: MmsPart): ByteArray = ByteArrayOutputStream().apply {
    val type = ByteArrayOutputStream().apply {
        text(part.mimeType)
        if (part.mimeType.startsWith("text/")) { write(0x81); write(0x80 or UTF_8) }
        write(0x85); text(part.name)
    }.toByteArray()
    valueLength(type.size); write(type)
    write(0xC0); write('"'.code); text("<${part.name}>") // content id
    write(0x8E); text(part.name) // content location
}.toByteArray()

/** One slide per file, with the text under the first. */
private fun layoutOf(parts: List<MmsPart>): String {
    fun tag(part: MmsPart): String {
        val kind = when (part.mimeType.substringBefore('/')) { "text" -> "text"; "image" -> "img"; "video" -> "video"; "audio" -> "audio"; else -> "ref" }
        return if (kind == "text" || kind == "img" || kind == "video") "<$kind src=\"${part.name}\" region=\"${if (kind == "text") "Text" else "Image"}\"/>" else "<$kind src=\"${part.name}\"/>"
    }
    val (texts, files) = parts.partition { it.mimeType.startsWith("text/plain") }
    val slides = files.mapIndexed { index, file -> tag(file) + if (index == 0) texts.joinToString("", transform = ::tag) else "" }.ifEmpty { listOf(texts.joinToString("", transform = ::tag)) }
    return "<smil><head><layout><root-layout/><region id=\"Image\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\" fit=\"meet\"/>" +
        "<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\" fit=\"scroll\"/></layout></head><body>" +
        slides.joinToString("") { "<par dur=\"5000ms\">$it</par>" } + "</body></smil>"
}

/** Part names go into headers, so only plain characters, and every part needs its own. */
fun mmsPartName(position: Int, name: String): String = "p$position-" + name.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.') it else '_' }.joinToString("").takeLast(40)

private const val UTF_8 = 0x6A
private fun ByteArrayOutputStream.header(name: Int, value: Int) { write(name); write(value) }

private fun ByteArrayOutputStream.text(value: String) {
    val bytes = value.toByteArray(Charsets.US_ASCII)
    if (bytes.isNotEmpty() && bytes[0] < 0) write(127)
    write(bytes)
    write(0)
}

private fun ByteArrayOutputStream.valueLength(length: Int) {
    if (length > 30) { write(31); number(length) } else write(length)
}

/** Seven bits a byte, the highest first, all but the last marked. */
private fun ByteArrayOutputStream.number(value: Int) {
    var shift = 28
    while (shift > 0 && value ushr shift == 0) shift -= 7
    while (shift > 0) { write(0x80 or (value ushr shift and 0x7F)); shift -= 7 }
    write(value and 0x7F)
}
