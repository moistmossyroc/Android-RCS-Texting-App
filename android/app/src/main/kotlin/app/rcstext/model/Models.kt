package app.rcstext.model

import app.rcstext.utils.SpamChoice

import app.rcstext.utils.SearchMatch

data class Conversation(
    val id: String,
    val name: String,
    val isGroup: Boolean,
    val isRcs: Boolean,
    val isUnread: Boolean,
    val isReadOnly: Boolean,
    val lastMessageAt: Long,
    val preview: String,
    /** Who is in the chat, see addressKey(). */
    val addressKey: String = "",
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val syncState: SyncState = SyncState.SAVED,
    val isBlocked: Boolean = false,
    val draft: String = "",
    /** The SIM Google Messages uses here, in its own words. Not stored. */
    val googleSimId: String = "",
    /** Opens only with a fingerprint or the phone's PIN. */
    val isPrivate: Boolean = false,
    val spamChoice: SpamChoice = SpamChoice.NONE,
    /** Up to here the user said that no reply is needed. */
    val answeredAt: Long = 0,
    val folders: List<String> = emptyList(),
    /** These three come from ChatSorter and are not stored. */
    val isSpam: Boolean = false,
    val isCodes: Boolean = false,
    val needsReply: Boolean = false,
    /** The photo or video of the newest message. */
    val newestPicture: Attachment? = null,
) {
    /** Copied from the phone and not yet matched to a Google Messages chat, so nothing can be sent to it. */
    val isImported: Boolean get() = id.startsWith(IMPORTED_PREFIX) && !isNotes
    /** The user's own notes. They exist only in this app and never go near Google Messages. */
    val isNotes: Boolean get() = id == NOTES_ID
    val isSilent: Boolean get() = isMuted || isBlocked
    /** Everyone else in the chat, see normalizeAddress(). */
    val addresses: List<String> get() = addressKey.split(',').filter { it.isNotEmpty() }
    /** How many others are in the group. 0 for a chat with one person. */
    val groupSize: Int get() = if (isGroup) addresses.size else 0

    companion object {
        const val IMPORTED_PREFIX = "local:"
        /** Has the prefix so that everything that talks to Google leaves it alone. */
        const val NOTES_ID = IMPORTED_PREFIX + "notes"
        const val NOTES_NAME = "Notes to Self"
        /** Deleted messages are filed under this and the number of their batch. */
        const val TRASH_PREFIX = "trash:"
        fun isOnGoogle(id: String) = !id.startsWith(IMPORTED_PREFIX)
    }
}

/** A message found by searching, with the chat it is in. */
/** [file] is set when the words are in a picture or voice memo. [text] is where they were found. */
data class SearchHit(val message: Message, val chatName: String, val match: SearchMatch, val file: Attachment? = null, val text: String = message.text)

/** Just enough of a message to see whether two are the same. */
data class MessageTrace(val id: String, val sentAt: Long, val isIncoming: Boolean, val text: String, val hasFiles: Boolean)

/** What was deleted in one go, and can be brought back until it is thrown out. */
data class TrashEntry(val batch: Long, val chatName: String, val isWholeChat: Boolean, val deletedAt: Long, val messageCount: Int, val fileCount: Int, val conversationId: String)

/** With [onlyUnanswered] it is dropped once the other side writes back. */
data class Reminder(val message: Message, val chatName: String, val onlyUnanswered: Boolean = false) {
    val title: String get() = if (onlyUnanswered) "No reply yet" else "Reminder"
}

/** How the saved files are sorted. */
enum class SavedKind(val label: String) { PHOTOS("Photos"), VIDEOS("Videos"), OTHER("Files") }
data class SavedFile(val attachment: Attachment, val conversationId: String, val chatName: String, val sentAt: Long)
data class SavedChat(val chat: Conversation, val messageCount: Int, val fileCount: Int, val fileBytes: Long)

/** Whether everything in a chat is on this phone. */
enum class SyncState(val label: String) { SAVED("Saved on this phone"), PENDING("Still saving"), OFF("Sync is off") }

data class Reaction(val emoji: String, val count: Int, val isMine: Boolean) {
    companion object {
        fun encode(reactions: List<Reaction>) = reactions.joinToString(";") { "${it.emoji}|${it.count}|${it.isMine}" }
        fun decode(text: String) = text.split(';').mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size == 3) Reaction(parts[0], parts[1].toIntOrNull() ?: 1, parts[2].toBoolean()) else null
        }
    }
}

/** Stays above the chat [until] then, or until it is taken off when that is 0. */
data class PinnedMessage(val message: Message, val until: Long)

/** The start of an answered message, shown above the answer. */
data class Quote(val messageId: String, val sender: String, val text: String, val isMine: Boolean = false, val picture: Attachment? = null)

data class Message(
    val id: String,
    val conversationId: String,
    val sentAt: Long,
    val text: String,
    val senderName: String,
    val isIncoming: Boolean,
    val isSystem: Boolean,
    val isRcs: Boolean,
    val status: DeliveryStatus,
    /** The id we made up when sending, which lets the real message replace our placeholder. */
    val localId: String = "",
    val attachments: List<Attachment> = emptyList(),
    /** Google Messages says it was deleted there. Our copy stays. */
    val isDeletedByGoogle: Boolean = false,
    /** Its files aren't fetched, and it stays out of the backup. */
    val isSyncOff: Boolean = false,
    /** Can't be deleted until it is unlocked. */
    val isLocked: Boolean = false,
    val reactions: List<Reaction> = emptyList(),
    /** The SIM it was sent or received with, see SimCard.id. 0: not known. */
    val simId: Int = 0,
    /** The same as Google Messages says it, only while the message is on its way into the store. */
    val googleSimId: String = "",
    /** Messages shown as a reaction on this one, see foldReactions(). They are deleted along with it. */
    val reactionTexts: List<Message> = emptyList(),
    /** Google Messages is still fetching it. Not stored. */
    val isDownloading: Boolean = false,
    /** When the other person sent it, if that was clearly before [sentAt], the time it got here. 0: about the same time. */
    val sentEarlierAt: Long = 0,
    /** When the user wants to be reminded of it, 0 for never. */
    val remindAt: Long = 0,
    /** The message it answers. Empty for most. */
    val replyToId: String = "",
    /** What that message says, only in lists of a chat. */
    val quote: Quote? = null,
) {
    /**
     * A group text is an MMS. Until its content is there nobody knows it is for a group, so it sits empty in the
     * sender's own chat for a moment.
     */
    val isEmptyIncoming: Boolean get() = isIncoming && !isSystem && text.isBlank() && attachments.isEmpty()

    val previewText: String get() = text.ifEmpty { attachments.firstOrNull()?.kindLabel.orEmpty() }

    /** Copied from the phone's own SMS and MMS storage. */
    val isImported: Boolean get() = id.startsWith(IMPORTED_SMS_PREFIX) || id.startsWith(IMPORTED_MMS_PREFIX)

    /** Not known to Google Messages yet. */
    val isUnsent: Boolean get() = id.startsWith(UNSENT_PREFIX)

    /** Google Messages never hears of one that went to each person separately, but it was sent. */
    val isInExports: Boolean get() = !isUnsent || status == DeliveryStatus.SENT_EACH

    /** Not on its way anywhere, so it can still be sent as SMS or MMS without arriving twice. */
    val canGoByPhone: Boolean get() = isUnsent && (status == DeliveryStatus.QUEUED || status == DeliveryStatus.NEEDS_SMS) || status == DeliveryStatus.FAILED && attachments.size <= 1

    /** Went out as SMS or MMS from the phone itself, without Google Messages. */
    val isSentByPhone: Boolean get() = id.startsWith(SENT_BY_PHONE_PREFIX)

    /** RCS that left the phone but hasn't reached the other one. */
    val isUndeliveredRcs: Boolean get() = isRcs && !isIncoming && !isUnsent && status == DeliveryStatus.SENT

    /** Google can only add a real reaction to an RCS message it knows. Any other gets a text that quotes it. */
    val takesRealReactions: Boolean get() = isRcs && !isImported && !isUnsent

    companion object {
        const val UNSENT_PREFIX = "tmp_"
        const val SENT_BY_PHONE_PREFIX = "tmp_phone_"
        const val IMPORTED_SMS_PREFIX = "sms:"
        const val IMPORTED_MMS_PREFIX = "mms:"
    }
}

enum class DeliveryStatus(val label: String) {
    RECEIVED(""), SCHEDULED("Scheduled"), QUEUED("Waiting to send"), SENDING("Sending"), SENT("Sent"),
    DELIVERED("Delivered"), READ("Read"), FAILED("Not sent. Tap to resend."),
    /** Held because its SIM is gone. Never sent from another one without asking. */
    NO_SIM("NOT SENT: this SIM isn't available, tap"),
    /** Still in line: it goes out once Android allows SMS or Google Messages is back. */
    NEEDS_SMS("Waiting: SMS isn't allowed, tap"),
    /** To a group, but as a message of its own to everyone in it. How each went shows in their own chats. */
    SENT_EACH("Sent to each person separately"),
    /** From imported history. Never offers a retry, so an old text can't be sent by accident. */
    NOT_SENT("Not sent");

    /** Needs the user to do something. */
    val isProblem: Boolean get() = this == FAILED || this == NO_SIM || this == NEEDS_SMS

    /** Not out yet, and would still go out by itself. */
    val isWaiting: Boolean get() = this == SCHEDULED || this == QUEUED || this == SENDING || this == NO_SIM || this == NEEDS_SMS

    companion object {
        fun fromGoogle(name: String): DeliveryStatus = when {
            name.startsWith("INCOMING") -> RECEIVED
            "DISPLAYED" in name -> READ
            "FAILED" in name || "NOT_DELIVERED" in name -> FAILED
            "DELIVERED" in name -> DELIVERED
            name == "OUTGOING_COMPLETE" -> SENT
            else -> SENDING
        }
    }
}

enum class ConnectionState(val wireName: String, val label: String) {
    IDLE("idle", "Idle"),
    UNPAIRED("unpaired", "Not paired"),
    PAIRING("pairing", "Waiting for the QR scan"),
    PAIRED("paired", "Paired, connecting"),
    CONNECTING("connecting", "Connecting"),
    CONNECTED("connected", "Connected"),
    RETRYING("retrying", "Connection dropped, retrying"),
    PHONE_SILENT("phone_silent", "Google Messages isn't answering"),
    ERROR("error", "Error");

    companion object {
        fun fromWire(name: String): ConnectionState = entries.firstOrNull { it.wireName == name } ?: ERROR
    }
}
