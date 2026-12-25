package app.rcstext.model

enum class SearchKind(val label: String, private val files: String = "") {
    ANY("Anything"), PHOTOS("Photos", "mime LIKE 'image/%'"), VIDEOS("Videos", "mime LIKE 'video/%'"), AUDIO("Audio", "mime LIKE 'audio/%'"),
    LINKS("Links"), FILES("Other files", "mime NOT LIKE 'image/%' AND mime NOT LIKE 'video/%' AND mime NOT LIKE 'audio/%'");

    fun includes(file: Attachment): Boolean = when (this) {
        PHOTOS -> file.isImage
        VIDEOS -> file.isVideo
        AUDIO -> file.isAudio
        FILES -> !file.isImage && !file.isVideo && !file.isAudio
        ANY, LINKS -> true
    }

    val condition: String get() = when {
        files.isNotEmpty() -> "messages.id IN (SELECT message_id FROM attachments WHERE $files)"
        this == LINKS -> "(messages.text LIKE '%http%' OR messages.text LIKE '%www.%')"
        else -> ""
    }
}

/** Who wrote a message. With [chatId], everything that person wrote there and in groups, and what was answered there. */
data class SearchPerson(val label: String, val senderName: String = "", val chatId: String? = null) {
    companion object { val ME = SearchPerson("Me") }
}

/** [until] is not included. The empty filter lets everything through. */
data class SearchFilter(
    val chatId: String? = null, val person: SearchPerson? = null, val kind: SearchKind = SearchKind.ANY,
    val since: Long = 0, val until: Long = Long.MAX_VALUE, val dateLabel: String = "",
) {
    val isNarrowed: Boolean get() = person != null || kind != SearchKind.ANY || dateLabel.isNotEmpty()

    /** For the messages table, each starting with AND, and the values for their question marks. */
    fun conditions(): Pair<String, List<String>> {
        val values = ArrayList<String>()
        val conditions = buildList {
            chatId?.let { add("messages.conversation_id = ?"); values += it }
            when {
                person == null -> Unit
                person == SearchPerson.ME -> add("is_incoming = 0")
                person.chatId == null -> { add("is_incoming = 1 AND sender_name = ?"); values += person.senderName }
                else -> { add("(messages.conversation_id = ? OR is_incoming = 1 AND sender_name = ?)"); values += person.chatId; values += person.senderName }
            }
            if (since > 0) add("sent_at >= $since")
            if (until < Long.MAX_VALUE) add("sent_at < $until")
            if (kind.condition.isNotEmpty()) add(kind.condition)
        }
        return conditions.joinToString("") { " AND $it" } to values
    }
}
