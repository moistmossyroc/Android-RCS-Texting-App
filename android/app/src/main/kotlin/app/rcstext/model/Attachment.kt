package app.rcstext.model

/** A photo, video or other file. [path] is our own saved copy, empty until it has been saved. */
data class Attachment(
    val messageId: String,
    val position: Int,
    val mimeType: String,
    val name: String,
    val size: Long,
    /** "part:<id>" in the phone's own MMS storage, "gm:<id>" from Google Messages, "gmpreview:<id>" for a small version. */
    val source: String,
    val key: String = "",
    val path: String = "",
    /** Deleted by the user while the rest of its message stayed. Only the store sees these, so that a sync can't bring them back. */
    val isDeleted: Boolean = false,
    /** What is said in it, once the user had it written out. */
    val spokenText: String = "",
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isAudio: Boolean get() = mimeType.startsWith("audio/")
    val isContact: Boolean get() = "vcard" in mimeType
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isOnPhone: Boolean get() = path.isNotEmpty() || source.startsWith(PHONE)
    val isFromGoogle: Boolean get() = !source.startsWith(PHONE)
    val isPreview: Boolean get() = source.startsWith(GOOGLE_PREVIEW)
    val sourceId: String get() = source.substringAfter(':')
    val kindLabel: String get() = when {
        isImage -> "Photo"
        isVideo -> "Video"
        isAudio -> "Audio"
        isContact -> "Contact"
        else -> "File"
    }

    companion object {
        const val PHONE = "part:"
        /** Picked by the user to send. Always saved already. */
        const val SENT_FROM_HERE = "sent:"
        const val GOOGLE = "gm:"
        const val GOOGLE_PREVIEW = "gmpreview:"
    }
}

data class MediaSummary(val saved: Int, val total: Int, val failed: Int, val savedBytes: Long)
