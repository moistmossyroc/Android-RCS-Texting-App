package app.rcstext.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.rcstext.bridge.PageCursor
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.HistorySummary
import app.rcstext.model.MediaSummary
import app.rcstext.model.Message
import app.rcstext.model.MessagePart
import app.rcstext.model.keepParts
import app.rcstext.model.MessageTrace
import app.rcstext.utils.Lateness
import app.rcstext.utils.isCaptionOf
import app.rcstext.model.Reaction
import app.rcstext.model.PinnedMessage
import app.rcstext.model.Quote
import app.rcstext.model.Reminder
import app.rcstext.model.TrashEntry
import app.rcstext.model.SearchFilter
import app.rcstext.model.SearchHit
import app.rcstext.model.SearchKind
import app.rcstext.model.SyncState
import app.rcstext.model.SavedChat
import app.rcstext.model.SavedFile
import app.rcstext.model.SavedKind
import app.rcstext.utils.LooseSearch
import app.rcstext.utils.SearchMatch
import app.rcstext.utils.SpamChoice
import java.util.PriorityQueue
import android.database.DatabaseUtils
import app.rcstext.utils.findOwnNumbers
import app.rcstext.utils.findPlaceholder
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.normalizeAddress
import app.rcstext.utils.withoutOwnNumbers
import java.time.LocalDate
import app.rcstext.utils.startOfDay
import app.rcstext.utils.StatsCounter
import app.rcstext.utils.ChatStats
import java.time.Year
import java.time.ZoneId
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

/** Local copy of chats and messages, so screens open instantly and work offline. */
class MessageStore(private val context: Context) : SQLiteOpenHelper(context, "messages.db", null, VERSION) {
    private val identity by lazy { context.getSharedPreferences("identity", Context.MODE_PRIVATE) }
    @Volatile private var ownNumbers: Set<String> = emptySet()

    /** Deleted a moment ago, while that can still be undone. */
    @Volatile var hiddenChats: Set<String> = emptySet()
    @Volatile var hiddenMessages: Set<String> = emptySet()
    @Volatile var hiddenParts: Set<MessagePart> = emptySet()

    /** Turns Google's name for a SIM into ours, 0 when unknown. */
    @Volatile var simIdFor: (String) -> Int = { 0 }

    init {
        setWriteAheadLoggingEnabled(true)
        ownNumbers = identity.getStringSet("own_numbers", null).orEmpty().toSet()
    }

    /** Learns the user's own numbers, takes them out of every chat's key, and joins the chats that then match. */
    fun joinSplitChats() {
        val oneToOneKeys = readableDatabase
            .rawQuery("SELECT address_key FROM conversations WHERE is_group = 0 AND id NOT LIKE 'local:%'", null)
            .readAll { it.getString(0) }
        val found = findOwnNumbers(oneToOneKeys, ownNumbers)
        if (found != ownNumbers) {
            ownNumbers = found
            identity.edit().putStringSet("own_numbers", ownNumbers).apply()
        }
        inTransaction { db ->
            db.rawQuery("SELECT id, address_key FROM conversations", null).readAll { it.getString(0) to it.getString(1) }
                .forEach { (id, key) ->
                    val cleaned = withoutOwnNumbers(key, ownNumbers)
                    if (cleaned != key) db.execSQL("UPDATE conversations SET address_key = ? WHERE id = ?", arrayOf(cleaned, id))
                }
        }
        matchImportedToLive()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE conversations(id TEXT PRIMARY KEY, name TEXT NOT NULL, is_group INTEGER NOT NULL, " +
                "is_rcs INTEGER NOT NULL, is_unread INTEGER NOT NULL, is_read_only INTEGER NOT NULL, " +
                "last_message_at INTEGER NOT NULL, preview TEXT NOT NULL, address_key TEXT NOT NULL DEFAULT '')",
        )
        db.execSQL("CREATE INDEX conversations_by_people ON conversations(address_key)")
        db.execSQL("CREATE INDEX conversations_by_time ON conversations(last_message_at DESC)")
        db.execSQL(
            "CREATE TABLE messages(id TEXT PRIMARY KEY, conversation_id TEXT NOT NULL, sent_at INTEGER NOT NULL, " +
                "text TEXT NOT NULL, sender_name TEXT NOT NULL, is_incoming INTEGER NOT NULL, " +
                "is_system INTEGER NOT NULL, is_rcs INTEGER NOT NULL, status TEXT NOT NULL)",
        )
        db.execSQL("CREATE INDEX messages_by_conversation ON messages(conversation_id, sent_at DESC)")
        createVersion3Tables(db)
        createVersion4Tables(db)
        addVersion5(db)
        addVersion6(db)
    }

    /** Added without raising [VERSION], so that older backups still fit. */
    override fun onOpen(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sent_times(id TEXT PRIMARY KEY, sent_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS reminders(id TEXT PRIMARY KEY, remind_at INTEGER NOT NULL)")
        val hasUnanswered = db.rawQuery("SELECT * FROM reminders LIMIT 0", null).use { it.getColumnIndex("only_unanswered") >= 0 }
        if (!hasUnanswered) db.execSQL("ALTER TABLE reminders ADD COLUMN only_unanswered INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS trash(batch INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id TEXT NOT NULL, name TEXT NOT NULL, " +
                "address_key TEXT NOT NULL, is_group INTEGER NOT NULL, is_rcs INTEGER NOT NULL, is_whole_chat INTEGER NOT NULL, " +
                "deleted_before INTEGER NOT NULL, deleted_at INTEGER NOT NULL)",
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS chat_extras(conversation_id TEXT PRIMARY KEY, is_private INTEGER NOT NULL DEFAULT 0, spam_choice INTEGER NOT NULL DEFAULT 0, answered_at INTEGER NOT NULL DEFAULT 0)")
        // The words in pictures and voice memos. A picture without any has an empty text, so it isn't read again.
        db.execSQL("CREATE TABLE IF NOT EXISTS file_texts(message_id TEXT NOT NULL, position INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY(message_id, position))")
        db.execSQL("CREATE TABLE IF NOT EXISTS pins(id TEXT PRIMARY KEY, pinned_at INTEGER NOT NULL, until INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS replies(id TEXT PRIMARY KEY, reply_to TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS chat_folders(conversation_id TEXT NOT NULL, folder TEXT NOT NULL, PRIMARY KEY(conversation_id, folder))")
        // What was written on the home computer and already went into a chat here, so it never goes out twice.
        db.execSQL("CREATE TABLE IF NOT EXISTS computer_replies(id TEXT PRIMARY KEY, taken_at INTEGER NOT NULL)")
        // A text or file that was deleted out of a message lies in the trash as a message of its own.
        db.execSQL("CREATE TABLE IF NOT EXISTS trash_parts(id TEXT PRIMARY KEY, message_id TEXT NOT NULL, position INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE conversations ADD COLUMN address_key TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX conversations_by_people ON conversations(address_key)")
        }
        if (oldVersion < 3) createVersion3Tables(db)
        if (oldVersion < 4) createVersion4Tables(db)
        if (oldVersion < 5) addVersion5(db)
        if (oldVersion < 6) addVersion6(db)
    }

    private fun addVersion6(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN sim_id INTEGER NOT NULL DEFAULT 0")
    }

    private fun addVersion5(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN reactions TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE chat_options ADD COLUMN is_blocked INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE chat_options ADD COLUMN draft TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE chat_options ADD COLUMN custom_name TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE TABLE locked_messages(id TEXT PRIMARY KEY)")
    }

    /** The user's own choices. Kept apart from conversations, whose rows are replaced on every sync. */
    private fun createVersion4Tables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE chat_options(conversation_id TEXT PRIMARY KEY, is_pinned INTEGER NOT NULL DEFAULT 0, " +
                "is_muted INTEGER NOT NULL DEFAULT 0, is_sync_off INTEGER NOT NULL DEFAULT 0, " +
                "deleted_before INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE sync_off_messages(id TEXT PRIMARY KEY)")
    }

    private fun createVersion3Tables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE attachments(message_id TEXT NOT NULL, position INTEGER NOT NULL, mime TEXT NOT NULL, " +
                "name TEXT NOT NULL, size INTEGER NOT NULL, source TEXT NOT NULL, media_key TEXT NOT NULL, " +
                "path TEXT NOT NULL DEFAULT '', failures INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(message_id, position))",
        )
        db.execSQL("CREATE INDEX attachments_to_save ON attachments(retry_at) WHERE path = ''")
        db.execSQL("CREATE INDEX attachments_by_source ON attachments(source)")
        // How far back each Google chat has been saved, and since when messages were missed (0: none missed).
        db.execSQL(
            "CREATE TABLE history(conversation_id TEXT PRIMARY KEY, next_id TEXT NOT NULL DEFAULT '', " +
                "next_ts INTEGER NOT NULL DEFAULT 0, is_done INTEGER NOT NULL DEFAULT 0, " +
                "missed_since INTEGER NOT NULL DEFAULT 0, failures INTEGER NOT NULL DEFAULT 0)",
        )
        // Messages the user deleted here, so loading history doesn't bring them back. Holds no text.
        db.execSQL(
            "CREATE TABLE deleted_messages(id TEXT PRIMARY KEY, conversation_id TEXT NOT NULL, sent_at INTEGER NOT NULL, " +
                "is_incoming INTEGER NOT NULL, text_hash INTEGER NOT NULL)",
        )
    }

    /** Saves chats from Google Messages and moves any imported history for the same people into them. */
    fun saveLiveConversations(conversations: List<Conversation>) {
        saveConversations(conversations)
        inTransaction { db ->
            conversations.map { it.copy(addressKey = withoutOwnNumbers(it.addressKey, ownNumbers)) }
                .filter { it.addressKey.isNotEmpty() }.sortedByDescending { it.lastMessageAt }.forEach { live ->
                val imported = "SELECT id FROM conversations WHERE address_key = ? AND id LIKE 'local:%'"
                db.execSQL("UPDATE messages SET conversation_id = ? WHERE conversation_id IN ($imported)", arrayOf(live.id, live.addressKey))
                db.execSQL("UPDATE OR IGNORE chat_options SET conversation_id = ? WHERE conversation_id IN ($imported)", arrayOf(live.id, live.addressKey))
                listOf("chat_extras", "chat_folders").forEach { db.execSQL("UPDATE OR IGNORE $it SET conversation_id = ? WHERE conversation_id IN ($imported)", arrayOf(live.id, live.addressKey)) }
                // Both had something: the lock must never get lost.
                db.execSQL("UPDATE chat_extras SET is_private = 1 WHERE conversation_id = ? AND EXISTS (SELECT 1 FROM chat_extras AS old WHERE old.is_private = 1 AND old.conversation_id IN ($imported))", arrayOf(live.id, live.addressKey))
                if (db.delete("conversations", "address_key = ? AND id LIKE 'local:%'", arrayOf(live.addressKey)) > 0) {
                    removeImportedDuplicates(db, live.id)
                }
            }
        }
        privateIds = null
    }

    /** Catches chats that Google Messages delivered while an import was still running. */
    fun matchImportedToLive() = saveLiveConversations(
        readableDatabase.rawQuery(
            "SELECT * FROM conversations WHERE id NOT LIKE 'local:%' AND address_key IN " +
                "(SELECT address_key FROM conversations WHERE id LIKE 'local:%')", null,
        ).readAll { it.toConversation() },
    )

    fun removeImportedDuplicates(conversationId: String) = inTransaction { removeImportedDuplicates(it, conversationId) }

    /**
     * Drops imported copies of messages Google Messages also gave us, pairing them one to one so that two photos sent
     * together both stay. Only within 3 seconds: the same text a little later was really sent twice. The phone's own files are kept and move to the message that stays.
     */
    private fun removeImportedDuplicates(db: SQLiteDatabase, conversationId: String) {
        // Copies that were already paired in an earlier, interrupted import.
        db.rawQuery(
            "SELECT DISTINCT mine.message_id FROM messages JOIN attachments AS mine ON mine.message_id = messages.id " +
                "JOIN attachments AS other ON other.source = mine.source AND other.message_id != mine.message_id " +
                "WHERE messages.conversation_id = ? AND messages.id LIKE 'mms:%' AND mine.source GLOB 'part:*'",
            arrayOf(conversationId),
        ).readAll { it.getString(0) }.forEach { deleteRows(db, it) }

        val hasFiles = "EXISTS (SELECT 1 FROM attachments WHERE message_id = "
        val pairs = db.rawQuery(
            "SELECT copy.id, live.id FROM messages AS copy JOIN messages AS live ON live.conversation_id = copy.conversation_id " +
                "AND live.sent_at BETWEEN copy.sent_at - 3000 AND copy.sent_at + 3000 AND live.is_incoming = copy.is_incoming " +
                "AND live.id NOT LIKE 'sms:%' AND live.id NOT LIKE 'mms:%' AND live.id NOT LIKE 'tmp_%' " +
                "WHERE copy.conversation_id = ? AND (copy.id LIKE 'sms:%' OR copy.id LIKE 'mms:%') AND CASE WHEN $hasFiles copy.id) " +
                "THEN ($hasFiles live.id) OR live.text LIKE '[attachment]%') AND NOT $hasFiles live.id AND source GLOB 'part:*') " +
                "ELSE ${trimmed("live.text")} = ${trimmed("copy.text")} END " +
                "ORDER BY live.text != copy.text, ABS(live.sent_at - copy.sent_at)",
            arrayOf(conversationId),
        ).readAll { it.getString(0) to it.getString(1) }
        val used = HashSet<String>()
        pairs.forEach { (copy, live) ->
            if (copy in used || live in used) return@forEach
            used += copy
            used += live
            moveAttachments(db, from = copy, to = live)
            moveNotes(db, from = copy, to = live)
            // The phone always knows which SIM an SMS used, Google Messages only says so for sent ones.
            db.execSQL("UPDATE messages SET sim_id = (SELECT sim_id FROM messages WHERE id = ?) WHERE id = ? AND sim_id = 0", arrayOf(copy, live))
            deleteRows(db, copy)
        }
    }

    /** Google cuts off spaces and line breaks at the ends of a text. The phone keeps them. */
    private fun trimmed(column: String) = "TRIM($column, ' ' || CHAR(9) || CHAR(10) || CHAR(13))"

    /** Goes through every chat that has copies from the phone. Returns how many doubles went. */
    fun removeAllImportedDuplicates(): Int {
        val before = count("SELECT COUNT(*) FROM messages")
        readableDatabase.rawQuery("SELECT DISTINCT conversation_id FROM messages WHERE (id LIKE 'sms:%' OR id LIKE 'mms:%') AND conversation_id NOT LIKE 'local:%' AND NOT $IN_TRASH", null)
            .readAll { it.getString(0) }.forEach(::removeImportedDuplicates)
        return before - count("SELECT COUNT(*) FROM messages")
    }

    private fun moveAttachments(db: SQLiteDatabase, from: String, to: String) {
        val phoneFiles = attachments(db, from).ifEmpty { return }
        val liveFiles = attachments(db, to)
        if (liveFiles.isNotEmpty() && liveFiles.all { it.isDeleted || it.path.isNotEmpty() && !it.isPreview }) {
            // Already saved in full, so just note which phone files they are.
            liveFiles.forEachIndexed { index, file ->
                db.execSQL(
                    "UPDATE attachments SET source = ? WHERE message_id = ? AND position = ?",
                    arrayOf<Any>(phoneFiles[index % phoneFiles.size].source, to, file.position),
                )
            }
        } else {
            db.delete("attachments", "message_id = ?", arrayOf(to))
            db.execSQL("UPDATE attachments SET message_id = ? WHERE message_id = ?", arrayOf(to, from))
        }
    }

    /** What this app keeps about a message, when the same message goes on under another id. */
    private fun moveNotes(db: SQLiteDatabase, from: String, to: String) {
        listOf("sent_times", "reminders", "replies", "pins").forEach { db.execSQL("UPDATE OR IGNORE $it SET id = ? WHERE id = ?", arrayOf(to, from)) }
        db.execSQL("UPDATE OR IGNORE file_texts SET message_id = ? WHERE message_id = ?", arrayOf(to, from))
    }

    private fun deleteRows(db: SQLiteDatabase, messageId: String) {
        db.delete("attachments", "message_id = ?", arrayOf(messageId))
        db.delete("file_texts", "message_id = ?", arrayOf(messageId))
        db.delete("messages", "id = ?", arrayOf(messageId))
    }

    /** Fills in the imported chats' previews and drops the empty ones. */
    fun finishImport() = inTransaction { db ->
        db.execSQL("DELETE FROM conversations WHERE id LIKE 'local:%' AND id != '${Conversation.NOTES_ID}' AND id NOT IN (SELECT DISTINCT conversation_id FROM messages) " +
            "AND last_message_at < ${System.currentTimeMillis() - 86_400_000L}") // a new one waits for its first message
        db.execSQL(
            "UPDATE conversations SET " +
                "last_message_at = COALESCE((SELECT sent_at FROM messages WHERE conversation_id = conversations.id ORDER BY sent_at DESC LIMIT 1), last_message_at), " +
                "preview = COALESCE((SELECT CASE text WHEN '' THEN 'Attachment' ELSE text END FROM messages WHERE conversation_id = conversations.id ORDER BY sent_at DESC LIMIT 1), preview) " +
                "WHERE id LIKE 'local:%' AND id != '${Conversation.NOTES_ID}'",
        )
    }

    /** Makes the notes chat, pinned, or brings it back after it was deleted. */
    fun openNotes(now: Long) = inTransaction { db ->
        val id = Conversation.NOTES_ID
        if (conversation(id) == null) {
            saveConversations(listOf(Conversation(id, Conversation.NOTES_NAME, isGroup = false, isRcs = false, isUnread = false, isReadOnly = false, lastMessageAt = now, preview = NOTES_HINT)))
            setPinned(listOf(id), true)
        }
        db.execSQL(
            "UPDATE conversations SET last_message_at = ?, preview = ? WHERE id = ? AND " +
                "last_message_at <= COALESCE((SELECT deleted_before FROM chat_options WHERE conversation_id = ?), 0)", arrayOf<Any>(now, NOTES_HINT, id, id),
        )
    }

    fun saveNote(note: Message) = inTransaction {
        openNotes(note.sentAt)
        saveMessages(listOf(note))
        refreshNotes()
    }

    /** Google keeps the other chats' previews right. This one is ours to do. */
    fun refreshNotes() {
        val newest = messages(Conversation.NOTES_ID, 1).lastOrNull()
        writableDatabase.execSQL(
            "UPDATE conversations SET preview = ?, last_message_at = COALESCE(?, last_message_at) WHERE id = ?",
            arrayOf<Any?>(newest?.previewText ?: NOTES_HINT, newest?.sentAt, Conversation.NOTES_ID),
        )
    }

    fun liveConversationFor(addressKey: String): Conversation? =
        readableDatabase.rawQuery(
            "SELECT * FROM conversations WHERE address_key = ? AND id NOT LIKE 'local:%' ORDER BY last_message_at DESC LIMIT 1",
            arrayOf(withoutOwnNumbers(addressKey, ownNumbers)),
        ).readAll { it.toConversation() }.firstOrNull()

    fun saveConversations(conversations: List<Conversation>) = inTransaction { db ->
        conversations.map { it.copy(addressKey = withoutOwnNumbers(it.addressKey, ownNumbers)) }.forEach { conversation ->
            db.insertWithOnConflict("conversations", null, conversation.toRow(), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /**
     * For chats from the phone's own storage. Whether one we already have was read is only known here: the phone goes by
     * what the default SMS app opened. New messages are noted by [raiseChats].
     */
    fun saveImportedConversations(conversations: List<Conversation>) = saveConversations(conversations.map { given ->
        val known = conversation(given.id) ?: return@map given
        given.copy(isUnread = known.isUnread, lastMessageAt = known.lastMessageAt, preview = known.preview)
    })

    private fun exists(db: SQLiteDatabase, id: String): Boolean = db.rawQuery("SELECT 1 FROM messages WHERE id = ?", arrayOf(id)).use { it.count > 0 }

    /** Says which of our own placeholders [message] is the real version of, also when Google left that out. */
    fun recognize(message: Message): Message = recognize(readableDatabase, message)

    private fun recognize(db: SQLiteDatabase, message: Message): Message {
        if (message.localId.isNotEmpty() && exists(db, message.localId)) return message
        if (message.isIncoming || message.isSystem || message.isUnsent || exists(db, message.id)) return message
        findPlaceholder(message, placeholders(db, message.conversationId))?.let { return message.copy(localId = it.id) }
        if (!message.isImported) return message
        // The phone may file it under another chat than it was written in, when Google writes the number differently.
        val sentHere = db.rawQuery("SELECT * FROM messages WHERE id LIKE 'tmp_phone_%' AND NOT $IN_TRASH AND ABS(sent_at - ?) < $TWIN_BEFORE_MS * 2", arrayOf("${message.sentAt}")).readAll { it.toMessage() }
        return findPlaceholder(message, sentHere.map { it.copy(attachments = attachments(db, it.id)) })?.let { message.copy(localId = it.id, conversationId = it.conversationId) } ?: message
    }

    private fun placeholders(db: SQLiteDatabase, conversationId: String): List<Message> =
        db.rawQuery("SELECT * FROM messages WHERE conversation_id = ? AND id LIKE 'tmp_%'", arrayOf(conversationId)).readAll { it.toMessage() }
            .map { it.copy(attachments = attachments(db, it.id)) }

    /** Takes away placeholders that stayed behind next to the message they stood for. Returns how many, and passes on the files this replaced. */
    fun removeDoublePlaceholders(onReplaced: (paths: List<String>) -> Unit): Int {
        var removed = 0
        val replaced = ArrayList<String>()
        inTransaction { db ->
            removed = db.rawQuery("SELECT DISTINCT conversation_id FROM messages WHERE id LIKE 'tmp_%'", null).readAll { it.getString(0) }.sumOf { removeDoublePlaceholders(db, it, replaced) }
        }
        onReplaced(replaced)
        return removed
    }

    private fun removeDoublePlaceholders(db: SQLiteDatabase, chat: String, replaced: MutableList<String>): Int {
        val used = HashSet<String>()
        placeholders(db, chat).sortedBy { it.sentAt }.forEach { own ->
            val real = db.rawQuery(
                "SELECT * FROM messages WHERE conversation_id = ? AND is_incoming = 0 AND id NOT LIKE 'tmp_%' AND NOT $HAS_ORIGINAL AND sent_at BETWEEN ? AND ? ORDER BY ABS(sent_at - ?)",
                arrayOf(chat, "${own.sentAt - TWIN_BEFORE_MS}", "${own.sentAt + TWIN_AFTER_MS}", "${own.sentAt}"),
            ).readAll { it.toMessage() }.map { it.copy(attachments = attachments(db, it.id)) }.firstOrNull { findPlaceholder(it, listOf(own)) != null && it.id !in used }
            if (real != null) {
                used += real.id
                if (real.isCaptionOf(own.attachments)) replaced += settleCaption(db, real, own.id) else {
                    moveAttachments(db, from = own.id, to = real.id)
                    deleteRows(db, own.id)
                }
            }
        }
        return used.size
    }

    /** The phone never said how these went, for example because it was restarted. Returns how many. */
    fun failForgottenByPhone(before: Long): Int = writableDatabase.compileStatement("UPDATE messages SET status = 'FAILED' WHERE id LIKE 'tmp_phone_%' AND status = 'SENDING' AND sent_at < ?").use {
        it.bindLong(1, before)
        it.executeUpdateDelete()
    }

    /** Gives a waiting message to the phone to send. Its new id says so. */
    fun handToPhone(messageId: String): String {
        val id = if (messageId.startsWith(Message.SENT_BY_PHONE_PREFIX)) messageId else Message.SENT_BY_PHONE_PREFIX + messageId.removePrefix(Message.UNSENT_PREFIX)
        inTransaction { db ->
            db.execSQL("UPDATE messages SET id = ?, is_rcs = 0, status = ? WHERE id = ?", arrayOf(id, DeliveryStatus.SENDING.name, messageId))
            db.execSQL("UPDATE attachments SET message_id = ? WHERE message_id = ?", arrayOf(id, messageId))
        }
        return id
    }

    /** One failed piece of a long SMS fails all of it. */
    fun noteSentByPhone(messageId: String, isOkay: Boolean) = writableDatabase.execSQL(
        "UPDATE messages SET status = ? WHERE id = ? AND status = ?",
        arrayOf((if (isOkay) DeliveryStatus.SENT else DeliveryStatus.FAILED).name, messageId, DeliveryStatus.SENDING.name),
    )

    /** Everyone in a chat except the user. */
    fun othersIn(chat: Conversation): List<String> = withoutOwnNumbers(chat.addressKey, ownNumbers).split(',').filter { it.isNotEmpty() }

    fun withoutOwn(addresses: List<String>): List<String> = addresses.filter { normalizeAddress(it) !in ownNumbers }

    fun conversationWith(addressKey: String): Conversation? = liveConversationFor(addressKey) ?: readableDatabase.rawQuery(
        "SELECT * FROM conversations WHERE address_key = ? LIMIT 1", arrayOf(withoutOwnNumbers(addressKey, ownNumbers)),
    ).readAll { it.toConversation() }.firstOrNull()

    /** Google keeps its chats up to date itself. This is for messages that came in without it. */
    fun raiseChats(ids: Collection<String>, openChat: String?) = inTransaction { db ->
        ids.forEach { id ->
            val newest = db.rawQuery("SELECT * FROM messages WHERE conversation_id = ? ORDER BY sent_at DESC LIMIT 1", arrayOf(id)).readAll { it.toMessage() }.firstOrNull() ?: return@forEach
            db.execSQL(
                "UPDATE conversations SET last_message_at = ?, preview = ?, is_unread = CASE WHEN ? THEN 1 ELSE is_unread END WHERE id = ? AND last_message_at < ?",
                arrayOf<Any>(newest.sentAt, newest.text.ifEmpty { "Attachment" }, if (newest.isIncoming && id != openChat) 1 else 0, id, newest.sentAt - 3000),
            )
        }
    }

    fun copyTo(file: java.io.File) = writableDatabase.execSQL("VACUUM INTO '${file.path.replace("'", "''")}'")

    /** A copy without the trash and without anything the user set to "Don't sync". Answers with the files that belong to it. */
    fun copyToSync(file: java.io.File): Set<String> {
        copyTo(file)
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { copy ->
            copy.beginTransaction()
            try {
                copy.execSQL("DELETE FROM messages WHERE $IN_TRASH OR conversation_id IN ($SYNC_OFF_CHATS) OR id IN (SELECT id FROM sync_off_messages)")
                copy.execSQL("DELETE FROM conversations WHERE id IN ($SYNC_OFF_CHATS)")
                copy.execSQL("DELETE FROM trash")
                copy.execSQL("DELETE FROM trash_parts")
                copy.execSQL("UPDATE chat_options SET draft = '', custom_name = '' WHERE is_sync_off = 1") // the choice itself stays, for a restore
                listOf("attachments", "file_texts").forEach { copy.execSQL("DELETE FROM $it WHERE message_id NOT IN (SELECT id FROM messages)") }
                listOf("locked_messages", "sent_times", "reminders", "replies", "pins").forEach { copy.execSQL("DELETE FROM $it WHERE id NOT IN (SELECT id FROM messages)") }
                copy.setTransactionSuccessful()
            } finally { copy.endTransaction() }
            copy.execSQL("VACUUM") // or the deleted text would still be in the file
            copy.rawQuery("SELECT DISTINCT path FROM attachments WHERE path != ''", null).readAll { it.getString(0) }.toSet()
        }
    }

    /** Adds the messages of a backup that aren't here. [newNames] are files that had to be named differently. Files that
     *  didn't come along are loaded again where that is possible. */
    fun addFrom(backup: java.io.File, newNames: Map<String, String>, hasFile: (name: String) -> Boolean): Int = SQLiteDatabase.openDatabase(backup.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
        check(old.version == VERSION) { "from another version" }
        val chats = HashMap<String, String>()
        val added = HashMap<String, String>()
        val known = HashSet<String>()
        val touched = HashSet<String>()
        inTransaction { db ->
            fun values(row: Cursor) = ContentValues().also { DatabaseUtils.cursorRowToContentValues(row, it) }
            fun insert(table: String, row: ContentValues) = db.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_IGNORE)
            old.rawQuery("SELECT * FROM conversations", null).use { row ->
                while (row.moveToNext()) {
                    val chat = row.toConversation()
                    // Imported chats are numbered by the phone, so on another phone the same number is someone else.
                    val here = if (chat.isImported && chat.addressKey.isNotEmpty()) conversationWith(chat.addressKey)?.id else null
                    val id = here ?: if (chat.isImported && conversation(chat.id) != null) Conversation.IMPORTED_PREFIX + "r" + java.util.UUID.randomUUID().toString().take(8) else chat.id
                    chats[chat.id] = id
                    if (here == null) insert("conversations", values(row).apply { put("id", id) })
                }
            }
            old.rawQuery("SELECT * FROM messages WHERE NOT $IN_TRASH", null).use { row ->
                while (row.moveToNext()) {
                    val message = row.toMessage()
                    val sentHere = db.rawQuery("SELECT sent_at FROM messages WHERE id = ?", arrayOf(message.id)).use { if (it.moveToFirst()) it.getLong(0) else null }
                    if (sentHere != null && (!message.isImported || abs(sentHere - message.sentAt) < 5000)) { known += message.id; continue }
                    val id = if (sentHere == null) message.id else message.id.replaceFirst(":", ":r")
                    val chat = chats[message.conversationId] ?: message.conversationId
                    val isPlaceholder = message.id.startsWith("tmp_")
                    if (isPlaceholder && hasTwin(db, message, chat)) continue
                    val stored = values(row).apply { put("id", id); put("conversation_id", chat) }
                    // Nothing may go out by itself now. The user can still send it with a tap.
                    if (message.status.isWaiting) stored.apply { put("status", DeliveryStatus.FAILED.name); put("sent_at", minOf(message.sentAt, System.currentTimeMillis())) }
                    if (insert("messages", stored) < 0) continue
                    added[message.id] = id
                    touched += chat
                }
            }
            old.rawQuery("SELECT * FROM attachments", null).use { row ->
                while (row.moveToNext()) {
                    val file = values(row)
                    val path = file.getAsString("path").let { newNames[it] ?: it }.takeIf { it.isNotEmpty() && hasFile(it) }
                    val id = added[row.getString(0)]
                    if (id != null) {
                        val isLost = path == null && file.getAsString("path").isNotEmpty()
                        insert("attachments", file.apply { put("message_id", id); put("path", path.orEmpty()); if (isLost) { put("retry_at", 0); put("failures", 0) } })
                    } else if (path != null && row.getString(0) in known) db.execSQL( // the message is here, but its file wasn't
                        "UPDATE attachments SET path = ?, size = ?, mime = ? WHERE message_id = ? AND position = ? AND source = ? AND path = '' AND retry_at != $NEVER",
                        arrayOf<Any>(path, file.getAsLong("size"), file.getAsString("mime"), row.getString(0), file.getAsInteger("position"), file.getAsString("source")),
                    )
                }
            }
            old.rawQuery("SELECT * FROM chat_options", null).use { row ->
                while (row.moveToNext()) insert("chat_options", values(row).apply { put("conversation_id", chats[row.getString(0)] ?: row.getString(0)) })
            }
            listOf("locked_messages", "sync_off_messages").forEach { table ->
                old.rawQuery("SELECT id FROM $table", null).use { row -> while (row.moveToNext()) added[row.getString(0)]?.let { insert(table, ContentValues().apply { put("id", it) }) } }
            }
            val oldTables = old.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).readAll { it.getString(0) }
            listOf("chat_extras", "chat_folders").filter { it in oldTables }.forEach { table ->
                old.rawQuery("SELECT * FROM $table", null).use { row -> while (row.moveToNext()) insert(table, values(row).apply { put("conversation_id", chats[row.getString(0)] ?: row.getString(0)) }) }
            }
            if ("file_texts" in oldTables) old.rawQuery("SELECT * FROM file_texts", null).use { row ->
                while (row.moveToNext()) added[row.getString(0)]?.let { insert("file_texts", values(row).apply { put("message_id", it) }) }
            }
            listOf("sent_times", "reminders", "replies", "pins").filter { it in oldTables }.forEach { table ->
                old.rawQuery("SELECT * FROM $table", null).use { row -> while (row.moveToNext()) added[row.getString(0)]?.let { insert(table, values(row).apply { put("id", it) }) } }
            }
            added.values.forEach { db.delete("deleted_messages", "id IN (?, ?)", arrayOf(it, DELETED_TEXT + it)) }
            // Only when something from before that came back, or everything deleted there would return from Google too.
            touched.forEach { db.execSQL("UPDATE chat_options SET deleted_before = 0 WHERE conversation_id = ?1 AND deleted_before >= (SELECT MIN(sent_at) FROM messages WHERE conversation_id = ?1)", arrayOf(it)) }
            old.rawQuery("SELECT * FROM deleted_messages", null).use { row ->
                while (row.moveToNext()) {
                    val id = row.getString(0)
                    val isHere = if (id.startsWith(DELETED_TEXT)) hasText(db, id.removePrefix(DELETED_TEXT)) else exists(db, id)
                    if (!isHere) insert("deleted_messages", values(row).apply { put("conversation_id", chats[row.getString(1)] ?: row.getString(1)) })
                }
            }
        }
        privateIds = null
        touched.forEach(::removeImportedDuplicates)
        added.values.count { exists(readableDatabase, it) } // without the doubles that just went again
    }

    private fun hasText(db: SQLiteDatabase, id: String) = db.rawQuery("SELECT 1 FROM messages WHERE id = ? AND text != ''", arrayOf(id)).use { it.count > 0 }

    /** Whether a message of ours that had no id from Google yet in the backup is here by now, under its real one. */
    private fun hasTwin(db: SQLiteDatabase, message: Message, chatId: String): Boolean = db.rawQuery(
        "SELECT 1 FROM messages WHERE conversation_id = ? AND is_incoming = 0 AND ${trimmed("text")} = ? AND ABS(sent_at - ${message.sentAt}) < $TWIN_BEFORE_MS LIMIT 1",
        arrayOf(chatId, message.text.trim()),
    ).use { it.count > 0 }

    fun saveMessages(messages: List<Message>) = inTransaction { db ->
        val deleted = DeletedMessages(deletedMessages(db) + trashedMessages(db))
        val chatsDeletedAt = db.rawQuery("SELECT conversation_id, deleted_before FROM chat_options WHERE deleted_before > 0", null)
            .readAll { it.getString(0) to it.getLong(1) }.toMap()
        messages.forEach { given ->
            val message = recognize(db, given).let { new ->
                if (deleted.hasId(DELETED_TEXT + new.id) || deleted.hasId(DELETED_TEXT + new.localId)) new.copy(text = "") else new
            }
            // Deleting in Google Messages never deletes our copy. Deleting here is final.
            if (message.sentAt <= (chatsDeletedAt[message.conversationId] ?: 0)) return@forEach
            if (message.isDownloading && message.isEmptyIncoming) return@forEach // it comes again, in the right chat
            if (message.isDeletedByGoogle || message in deleted) return@forEach
            // Ours is still there to try again, the phone's note that it failed isn't needed.
            if (message.isImported && message.localId.isNotEmpty() && message.status == DeliveryStatus.NOT_SENT) return@forEach
            val storedSim = simOf(db, message.id).takeIf { it != 0 } ?: simOf(db, message.localId)
            if (message.localId.isNotEmpty() && message.isCaptionOf(attachments(db, message.localId))) {
                settleCaption(db, message, message.localId)
            } else if (message.localId.isNotEmpty() && message.localId != message.id) {
                // The file we sent is already here, so it moves along instead of being downloaded.
                db.execSQL("UPDATE OR IGNORE attachments SET message_id = ? WHERE message_id = ?", arrayOf(message.id, message.localId))
                db.execSQL("UPDATE OR IGNORE deleted_messages SET id = ? WHERE id = ?", arrayOf(DELETED_TEXT + message.id, DELETED_TEXT + message.localId))
                moveNotes(db, from = message.localId, to = message.id)
                deleteRows(db, message.localId)
            }
            if (message.text.isEmpty() && message.attachments.isEmpty() && hasContent(db, message.id)) {
                setStatus(message.id, message.status)
                return@forEach
            }
            val simId = message.simId.takeIf { it != 0 } ?: simIdFor(message.googleSimId).takeIf { it != 0 } ?: storedSim
            db.insertWithOnConflict("messages", null, message.copy(simId = simId).toRow(), SQLiteDatabase.CONFLICT_REPLACE)
            saveAttachments(db, message)
            if (message.replyToId.isNotEmpty()) db.execSQL("INSERT OR REPLACE INTO replies VALUES(?, ?)", arrayOf(message.id, message.replyToId))
        }
    }

    /**
     * [caption] is here as a message of its own, so the placeholder it was sent as is only for the photo from now on, and goes
     * when Google's message for the photo is here too. Returns the files that our original took the place of.
     */
    private fun settleCaption(db: SQLiteDatabase, caption: Message, placeholderId: String): List<String> {
        db.execSQL("UPDATE messages SET text = '' WHERE id = ?", arrayOf(placeholderId))
        db.delete("file_texts", "message_id = ?", arrayOf(placeholderId)) // what the photo says doesn't belong to the caption
        moveNotes(db, from = placeholderId, to = caption.id)
        val photo = photoOfCaption(db, caption) ?: return emptyList()
        val copies = attachments(db, photo)
        db.delete("attachments", "message_id = ?", arrayOf(photo))
        moveAttachments(db, from = placeholderId, to = photo)
        // The phone's source keeps it from being imported again.
        copies.firstOrNull { !it.isFromGoogle }?.let { db.execSQL("UPDATE attachments SET source = ? WHERE message_id = ? AND position = ?", arrayOf<Any>(it.source, photo, it.position)) }
        deleteRows(db, placeholderId)
        return copies.map { it.path }.filter { it.isNotEmpty() }
    }

    /** Saves [messages] together with a note that [replyId] was taken, or neither. */
    fun saveReply(replyId: String, messages: List<Message>) = inTransaction { db ->
        db.execSQL("DELETE FROM computer_replies WHERE taken_at < ?", arrayOf(System.currentTimeMillis() - 30 * 86_400_000L))
        db.execSQL("INSERT INTO computer_replies VALUES(?, ?)", arrayOf<Any>(replyId, System.currentTimeMillis()))
        saveMessages(messages)
    }

    /** 0 when there is none. */
    fun lastReceivedAt(): Long = readableDatabase.rawQuery("SELECT COALESCE(MAX(sent_at), 0) FROM messages WHERE is_incoming = 1 AND is_system = 0 AND NOT $IN_TRASH", null)
        .use { it.moveToFirst(); it.getLong(0) }

    /** Of the messages that came in after [since]. */
    fun lateness(since: Long): Lateness = readableDatabase.rawQuery(
        "SELECT COUNT(*), COUNT(CASE WHEN messages.sent_at - sent_times.sent_at > $LATE_MS THEN 1 END), COALESCE(MAX(messages.sent_at - sent_times.sent_at), 0) " +
            "FROM messages LEFT JOIN sent_times ON sent_times.id = messages.id WHERE messages.sent_at > ? AND is_incoming = 1 AND is_system = 0 AND NOT $IN_TRASH", arrayOf("$since"),
    ).use { it.moveToFirst(); Lateness(it.getInt(0), it.getInt(1), it.getLong(2)) }

    fun hasTakenReply(replyId: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM computer_replies WHERE id = ?", arrayOf(replyId)).use { it.count > 0 }

    fun isBlocked(conversationId: String): Boolean = readableDatabase.rawQuery("$BLOCKED_CHATS AND conversation_id = ?", arrayOf(conversationId)).use { it.count > 0 }

    /** Google's message for the photo that [caption] was sent with, unless that one has its original already. */
    private fun photoOfCaption(db: SQLiteDatabase, caption: Message): String? = db.rawQuery(
        "SELECT id FROM messages WHERE conversation_id = ? AND is_incoming = 0 AND is_rcs = 1 AND text = '' AND id NOT LIKE 'tmp_%' AND sent_at BETWEEN ? AND ? " +
            "AND EXISTS (SELECT 1 FROM attachments WHERE message_id = messages.id) AND NOT $HAS_ORIGINAL ORDER BY ABS(sent_at - ?)",
        arrayOf(caption.conversationId, "${caption.sentAt - 3000}", "${caption.sentAt + 3000}", "${caption.sentAt}"),
    ).readAll { it.getString(0) }.firstOrNull()

    /** Sent photos that may be here twice: on the caption, and in the message right next to it that Google made for the photo. */
    fun splitPhotos(): List<Pair<Attachment, Attachment>> = readableDatabase.rawQuery(
        "SELECT own.message_id, copy.message_id FROM attachments AS own JOIN messages AS caption ON caption.id = own.message_id " +
            "JOIN messages AS photo ON photo.conversation_id = caption.conversation_id AND photo.id != caption.id AND photo.sent_at BETWEEN caption.sent_at - 5000 AND caption.sent_at + 5000 " +
            "JOIN attachments AS copy ON copy.message_id = photo.id " +
            "WHERE (own.path LIKE 'sent-%' OR own.path LIKE 'tmp_%-small.jpg') AND own.mime LIKE 'image/%' AND caption.is_incoming = 0 AND caption.text != '' AND caption.is_rcs = 1 " +
            "AND caption.conversation_id NOT LIKE 'trash:%' AND photo.is_incoming = 0 AND photo.text = '' AND photo.id NOT LIKE 'tmp_%' " +
            "AND copy.mime LIKE 'image/%' AND copy.path != '' AND copy.path NOT LIKE 'sent-%'", null,
    ).readAll { it.getString(0) to it.getString(1) }.mapNotNull { (caption, photo) ->
        val own = attachments(readableDatabase, caption).singleOrNull() ?: return@mapNotNull null
        attachments(readableDatabase, photo).singleOrNull()?.let { own to it }
    }.distinctBy { it.first.messageId }

    /** The photo's own message gets the good file, and the caption is only text. */
    fun joinSplitPhoto(own: Attachment, copy: Attachment) = inTransaction { db ->
        db.execSQL(
            "UPDATE attachments SET path = ?, mime = ?, name = ?, size = ?, source = ? WHERE message_id = ? AND position = ?",
            arrayOf<Any>(own.path, own.mimeType, own.name, own.size, if (copy.isFromGoogle) own.source else copy.source, copy.messageId, copy.position), // the phone's source keeps it from being imported again
        )
        db.execSQL("DELETE FROM attachments WHERE message_id = ? AND position = ?", arrayOf<Any>(own.messageId, own.position))
        db.execSQL("DELETE FROM file_texts WHERE message_id = ? AND position = ?", arrayOf<Any>(own.messageId, own.position))
    }

    /** The message that [messageId] answers, or an empty text. */
    fun replyTo(messageId: String): String = readableDatabase.rawQuery("SELECT reply_to FROM replies WHERE id = ?", arrayOf(messageId)).use { if (it.moveToFirst()) it.getString(0) else "" }

    private fun quoteOf(messageId: String, conversationId: String): Quote {
        val message = message(messageId)?.takeIf { it.conversationId == conversationId && it.id !in hiddenMessages } ?: return Quote(messageId, "", "Message not here")
        return Quote(
            messageId, if (message.isIncoming) message.senderName else "You", message.previewText.take(QUOTED), isMine = !message.isIncoming,
            picture = message.attachments.firstOrNull { (it.isImage || it.isVideo) && it.isOnPhone },
        )
    }

    private fun simOf(db: SQLiteDatabase, messageId: String): Int = if (messageId.isEmpty()) 0 else
        db.rawQuery("SELECT sim_id FROM messages WHERE id = ?", arrayOf(messageId)).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** The SIM last used in a chat, 0 when none is known. */
    fun lastSim(conversationId: String): Int = readableDatabase.rawQuery(
        "SELECT sim_id FROM messages WHERE conversation_id = ? AND sim_id != 0 ORDER BY sent_at DESC LIMIT 1", arrayOf(conversationId),
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun setSim(messageId: String, simId: Int) =
        writableDatabase.execSQL("UPDATE messages SET sim_id = ? WHERE id = ?", arrayOf<Any>(simId, messageId))

    /** One SMS or MMS as the phone stored it. [text] is null for MMS. */
    class PhoneSim(val id: String, val sentAt: Long, val isIncoming: Boolean, val simId: Int, val text: String?)

    /** Notes which SIM older SMS and MMS used, also on those Google Messages gave us. */
    fun fillInSims(phoneSims: List<PhoneSim>) = inTransaction { db ->
        db.execSQL("CREATE TEMP TABLE phone_sims(id TEXT PRIMARY KEY, sent_at INTEGER, is_incoming INTEGER, sim_id INTEGER, text TEXT)")
        val insert = db.compileStatement("INSERT OR IGNORE INTO phone_sims VALUES(?, ?, ?, ?, ?)")
        phoneSims.forEach { sim ->
            insert.clearBindings()
            insert.bindString(1, sim.id)
            insert.bindLong(2, sim.sentAt)
            insert.bindLong(3, if (sim.isIncoming) 1 else 0)
            insert.bindLong(4, sim.simId.toLong())
            sim.text?.let { insert.bindString(5, it) }
            insert.executeInsert()
        }
        db.execSQL("CREATE INDEX temp.phone_sims_by_time ON phone_sims(sent_at)")
        db.execSQL(
            "UPDATE messages SET sim_id = COALESCE((SELECT sim_id FROM phone_sims WHERE phone_sims.id = messages.id), " +
                "(SELECT sim_id FROM phone_sims WHERE phone_sims.sent_at BETWEEN messages.sent_at - 3000 AND messages.sent_at + 3000 " +
                "AND phone_sims.is_incoming = messages.is_incoming AND (phone_sims.text = messages.text OR phone_sims.text IS NULL " +
                "AND EXISTS (SELECT 1 FROM attachments WHERE message_id = messages.id)) " +
                "LIMIT 1), 0) WHERE sim_id = 0 AND is_rcs = 0",
        )
        db.execSQL("DROP TABLE phone_sims")
    }

    private fun hasContent(db: SQLiteDatabase, id: String): Boolean =
        db.rawQuery("SELECT 1 FROM messages WHERE id = ? AND text != ''", arrayOf(id)).use { it.count > 0 } ||
            attachments(db, id).isNotEmpty()

    /** Never replaces a saved file, except a small preview by the real thing. */
    private fun saveAttachments(db: SQLiteDatabase, message: Message) {
        if (message.attachments.isEmpty()) return
        val known = attachments(db, message.id)
        if (message.attachments.first().isFromGoogle && known.any { !it.isFromGoogle }) return
        val knownByPosition = known.associateBy { it.position }
        message.attachments.forEach { file ->
            val old = knownByPosition[file.position]
            if (old?.isDeleted == true) return@forEach
            val isBetter = old == null || (old.isPreview && !file.isPreview && file.sourceId.isNotEmpty())
            if (!isBetter && (old!!.path.isNotEmpty() || old.source == file.source || file.sourceId.isEmpty())) return@forEach
            db.insertWithOnConflict("attachments", null, file.toRow(), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private class DeletedMessage(
        val id: String, val conversationId: String, val sentAt: Long, val isIncoming: Boolean, val textHash: Int,
    ) {
        /** The phone's own copy has another id, so it is recognised by time and content. */
        fun matches(message: Message): Boolean = message.id == id ||
            (message.isImported && message.isIncoming == isIncoming && abs(message.sentAt - sentAt) <= 3000 &&
                ((message.text.hashCode() == textHash || message.text.trim().hashCode() == textHash) && (message.text.isNotEmpty() || message.conversationId == conversationId)))
    }

    /** A whole chat in the trash makes this long, so nothing goes through all of it. */
    private class DeletedMessages(all: List<DeletedMessage>) {
        private val ids = all.mapTo(HashSet()) { it.id }
        private val byText = all.groupBy { it.textHash }
        fun hasId(id: String) = id in ids
        operator fun contains(message: Message) = message.id in ids || message.isImported && listOf(message.text, message.text.trim()).distinct().flatMap { byText[it.hashCode()].orEmpty() }.any { it.matches(message) }
    }

    private fun deletedMessages(db: SQLiteDatabase): List<DeletedMessage> =
        db.rawQuery("SELECT * FROM deleted_messages", null).readAll {
            DeletedMessage(it.getString(0), it.getString(1), it.getLong(2), it.getInt(3) != 0, it.getInt(4))
        }

    private fun trashedMessages(db: SQLiteDatabase): List<DeletedMessage> =
        db.rawQuery("SELECT id, conversation_id, sent_at, is_incoming, text FROM messages WHERE $IN_TRASH", null).readAll {
            DeletedMessage(it.getString(0), it.getString(1), it.getLong(2), it.getInt(3) != 0, it.getString(4).trim().hashCode())
        }

    // ---- the trash

    private fun trashId(batch: Long) = Conversation.TRASH_PREFIX + batch

    private fun newBatch(db: SQLiteDatabase, chatId: String, isWholeChat: Boolean, now: Long): Long {
        val chat = conversation(chatId)
        return db.insertOrThrow("trash", null, ContentValues().apply {
            put("conversation_id", chatId); put("name", chat?.name.orEmpty()); put("address_key", chat?.addressKey.orEmpty())
            put("is_group", chat?.isGroup == true); put("is_rcs", chat?.isRcs == true); put("is_whole_chat", isWholeChat)
            put("deleted_before", deletedBefore(chatId)); put("deleted_at", now)
        })
    }

    private fun deletedBefore(chatId: String): Long = readableDatabase.rawQuery("SELECT deleted_before FROM chat_options WHERE conversation_id = ?", arrayOf(chatId))
        .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** [parts] are texts and files taken out of messages that stay. */
    fun moveToTrash(messages: List<Message>, parts: List<Pair<Message, MessagePart>>, now: Long) = inTransaction { db ->
        (messages.map { it.conversationId } + parts.map { it.first.conversationId }).distinct().forEach { chatId ->
            val batch = newBatch(db, chatId, isWholeChat = false, now)
            messages.filter { it.conversationId == chatId }.forEach { message ->
                noteDeleted(db, message.id, message)
                db.execSQL("UPDATE messages SET conversation_id = ? WHERE id = ?", arrayOf(trashId(batch), message.id))
            }
            parts.filter { it.first.conversationId == chatId }.forEach { (message, part) -> trashPart(db, message, part, batch) }
            stopUnsent(db, batch)
        }
    }

    private fun trashPart(db: SQLiteDatabase, message: Message, part: MessagePart, batch: Long) {
        val isText = part.position == MessagePart.TEXT
        val id = "part_" + UUID.randomUUID()
        val copy = message.copy(id = id, conversationId = trashId(batch), text = if (isText) message.text else "", reactions = emptyList())
        db.insertOrThrow("messages", null, copy.toRow())
        // Another source, or it would pass for a second copy of the same MMS.
        if (!isText) db.execSQL(
            "INSERT INTO attachments SELECT ?, 0, mime, name, size, 'trash:' || source, media_key, path, 0, 0 FROM attachments WHERE message_id = ? AND position = ?",
            arrayOf<Any>(id, message.id, part.position),
        )
        db.execSQL("INSERT INTO trash_parts VALUES(?, ?, ?)", arrayOf<Any>(id, message.id, part.position))
        deletePart(message, part)
    }

    /** Nothing in the trash may still go out. */
    private fun stopUnsent(db: SQLiteDatabase, batch: Long) = db.execSQL(
        "UPDATE messages SET status = 'FAILED' WHERE conversation_id = ? AND status IN ('SCHEDULED', 'QUEUED', 'NEEDS_SMS', 'NO_SIM')", arrayOf(trashId(batch)),
    )

    /** The newest first. */
    fun trashEntries(): List<TrashEntry> = readableDatabase.rawQuery(
        "SELECT batch, name, is_whole_chat, deleted_at, (SELECT COUNT(*) FROM messages WHERE conversation_id = '${Conversation.TRASH_PREFIX}' || batch), " +
            "(SELECT COUNT(*) FROM attachments JOIN messages ON messages.id = message_id WHERE conversation_id = '${Conversation.TRASH_PREFIX}' || batch AND path != ''), trash.conversation_id " +
            "FROM trash ORDER BY deleted_at DESC, batch DESC", null,
    ).readAll { TrashEntry(it.getLong(0), it.getString(1), it.getInt(2) != 0, it.getLong(3), it.getInt(4), it.getInt(5), it.getString(6)) }

    fun trashedIn(batch: Long, limit: Int): List<Message> = messages(trashId(batch), limit)

    /** Puts everything back where it was. The chat itself is made again when it is gone. */
    fun restore(batch: Long) = inTransaction { db ->
        class Origin(val chatId: String, val name: String, val key: String, val isGroup: Boolean, val isRcs: Boolean, val isWholeChat: Boolean, val deletedBefore: Long)
        val from = db.rawQuery("SELECT * FROM trash WHERE batch = ?", arrayOf("$batch"))
            .readAll { Origin(it.getString(1), it.getString(2), it.getString(3), it.getInt(4) != 0, it.getInt(5) != 0, it.getInt(6) != 0, it.getLong(7)) }.firstOrNull() ?: return@inTransaction
        val id = trashId(batch)
        val known = conversation(from.chatId) ?: from.key.takeIf { it.isNotEmpty() }?.let(::conversationWith)
        val chatId = known?.id ?: from.chatId
        if (known == null) {
            val newest = messages(id, 1).lastOrNull()
            saveConversations(listOf(Conversation(chatId, from.name, from.isGroup, from.isRcs, isUnread = false, isReadOnly = false, lastMessageAt = newest?.sentAt ?: 0, preview = newest?.previewText.orEmpty(), addressKey = from.key)))
        }
        if (from.isWholeChat) setOption(listOf(chatId), "deleted_before", from.deletedBefore)
        db.rawQuery("SELECT trash_parts.* FROM trash_parts JOIN messages ON messages.id = trash_parts.id WHERE conversation_id = ?", arrayOf(id))
            .readAll { Triple(it.getString(0), it.getString(1), it.getInt(2)) }.forEach { (copy, original, position) -> restorePart(db, copy, original, position) }
        db.execSQL("DELETE FROM deleted_messages WHERE id IN (SELECT id FROM messages WHERE conversation_id = ?)", arrayOf(id))
        db.execSQL("UPDATE messages SET conversation_id = ? WHERE conversation_id = ?", arrayOf(chatId, id))
        db.execSQL("DELETE FROM trash WHERE batch = $batch")
        if (chatId == Conversation.NOTES_ID) refreshNotes()
    }

    private fun restorePart(db: SQLiteDatabase, copy: String, original: String, position: Int) {
        db.delete("trash_parts", "id = ?", arrayOf(copy))
        if (!exists(db, original)) return // then it goes back as a message of its own
        if (position == MessagePart.TEXT) {
            db.execSQL("UPDATE messages SET text = (SELECT text FROM messages WHERE id = ?) WHERE id = ?", arrayOf(copy, original))
            db.delete("deleted_messages", "id = ?", arrayOf(DELETED_TEXT + original))
        } else db.execSQL(
            "UPDATE attachments SET retry_at = 0, path = (SELECT path FROM attachments WHERE message_id = ?1), name = (SELECT name FROM attachments WHERE message_id = ?1) " +
                "WHERE message_id = ?2 AND position = ?3", arrayOf<Any>(copy, original, position),
        )
        deleteRows(db, copy)
    }

    fun trashOlderThan(time: Long): List<Long> = readableDatabase.rawQuery("SELECT batch FROM trash WHERE deleted_at < $time", null).readAll { it.getLong(0) }

    /** For good. Returns the names of its files, for the caller to delete. */
    fun throwOut(batches: List<Long>): List<String> {
        val files = ArrayList<String>()
        inTransaction { db ->
            batches.forEach { batch ->
                val id = trashId(batch)
                files += db.rawQuery("SELECT path FROM attachments JOIN messages ON messages.id = message_id WHERE conversation_id = ? AND path != ''", arrayOf(id)).readAll { it.getString(0) }
                // The rest of its message stays, so only this note tells the phone's own copy of a deleted text from a missing message.
                db.rawQuery("SELECT messages.* FROM messages JOIN trash_parts ON trash_parts.id = messages.id WHERE conversation_id = ? AND position = ${MessagePart.TEXT}", arrayOf(id))
                    .readAll { it.toMessage() }.forEach { noteDeleted(db, it.id, it) }
                val own = "IN (SELECT id FROM messages WHERE conversation_id = ?)"
                listOf("sent_times", "reminders", "replies", "pins", "trash_parts", "locked_messages").forEach { db.execSQL("DELETE FROM $it WHERE id $own", arrayOf(id)) }
                db.execSQL("DELETE FROM attachments WHERE message_id $own", arrayOf(id))
                db.execSQL("DELETE FROM messages WHERE conversation_id = ?", arrayOf(id))
                db.execSQL("DELETE FROM trash WHERE batch = $batch")
            }
        }
        return files
    }

    private fun noteDeleted(db: SQLiteDatabase, id: String, message: Message) = db.insertWithOnConflict("deleted_messages", null, ContentValues().apply {
        put("id", id); put("conversation_id", message.conversationId); put("sent_at", message.sentAt)
        put("is_incoming", message.isIncoming); put("text_hash", message.text.trim().hashCode())
    }, SQLiteDatabase.CONFLICT_REPLACE)

    // ---- when a message was really sent, reminders, and what may be missing

    fun saveSentTimes(times: List<Pair<String, Long>>) = inTransaction { db ->
        times.forEach { (id, sentAt) -> db.execSQL("INSERT OR REPLACE INTO sent_times VALUES(?, ?)", arrayOf<Any>(id, sentAt)) }
    }

    /** For messages that came in before this was kept. Those from Google are found by their time and text. */
    fun fillInSentTimes(late: List<Pair<MessageTrace, Long>>) = inTransaction { db ->
        late.forEach { (trace, sentAt) ->
            db.execSQL(
                "INSERT OR IGNORE INTO sent_times SELECT id, ? FROM messages WHERE id = ? OR (sent_at BETWEEN ? AND ? AND is_incoming = 1 AND ${trimmed("text")} = ?) LIMIT 1",
                arrayOf<Any>(sentAt, trace.id, trace.sentAt - 3000, trace.sentAt + 3000, trace.text.trim()),
            )
        }
    }

    /** Also those in the trash: they are not missing. */
    fun tracesSince(time: Long): List<MessageTrace> = readableDatabase.rawQuery(
        "SELECT id, sent_at, is_incoming, text, EXISTS (SELECT 1 FROM attachments WHERE message_id = messages.id) FROM messages WHERE sent_at >= $time AND is_system = 0", null,
    ).readAll { MessageTrace(it.getString(0), it.getLong(1), it.getInt(2) != 0, it.getString(3), it.getInt(4) != 0) }

    /** [time] 0 takes it away. [onlyUnanswered] null leaves that as it was. */
    fun setReminder(messageId: String, time: Long, onlyUnanswered: Boolean? = null) = if (time == 0L) writableDatabase.execSQL("DELETE FROM reminders WHERE id = ?", arrayOf(messageId))
    else writableDatabase.execSQL(
        "INSERT OR REPLACE INTO reminders(id, remind_at, only_unanswered) VALUES(?1, ?2, COALESCE(?3, (SELECT only_unanswered FROM reminders WHERE id = ?1), 0))",
        arrayOf<Any?>(messageId, time, onlyUnanswered?.let { if (it) 1 else 0 }),
    )

    /** [until] null takes it off, 0 keeps it for good. */
    fun setPin(messageId: String, until: Long?, now: Long) {
        writableDatabase.execSQL("DELETE FROM pins WHERE id = ? OR (until > 0 AND until <= $now)", arrayOf(messageId))
        if (until != null) writableDatabase.execSQL("INSERT INTO pins VALUES(?, $now, $until)", arrayOf(messageId))
    }

    /** The one pinned last comes first. */
    fun pins(conversationId: String, now: Long): List<PinnedMessage> = readableDatabase.rawQuery(
        "SELECT pins.id, until FROM pins JOIN messages ON messages.id = pins.id WHERE conversation_id = ? AND (until = 0 OR until > $now) ORDER BY pinned_at DESC", arrayOf(conversationId),
    ).readAll { it.getString(0) to it.getLong(1) }.filter { it.first !in hiddenMessages }.mapNotNull { (id, until) -> message(id)?.let { PinnedMessage(it, until) } }

    /** Those that waited for an answer which has come. */
    fun dropAnsweredReminders() = writableDatabase.execSQL("DELETE FROM reminders WHERE only_unanswered = 1 AND id IN (SELECT messages.id FROM messages WHERE $IS_ANSWERED)")

    /** The next one first. Those of deleted messages wait in the trash with them. */
    fun reminders(upTo: Long = Long.MAX_VALUE): List<Reminder> = readableDatabase.rawQuery(
        "SELECT messages.*, remind_at, only_unanswered FROM reminders JOIN messages ON messages.id = reminders.id " +
            "WHERE remind_at <= $upTo AND NOT $IN_TRASH AND NOT (only_unanswered = 1 AND $IS_ANSWERED) ORDER BY remind_at", null,
    ).readAll { it.toMessage().copy(remindAt = it.getLong(11)) to (it.getInt(12) != 0) }
        .map { (message, onlyUnanswered) -> Reminder(withAttachments(message), conversation(message.conversationId)?.name.orEmpty(), onlyUnanswered) }

    /** RCS to one person that is on its way since before [until]. */
    fun undelivered(since: Long, until: Long): List<Message> = readableDatabase.rawQuery(
        "SELECT messages.* FROM messages JOIN conversations ON conversations.id = conversation_id WHERE sent_at BETWEEN $since AND $until " +
            "AND messages.is_rcs = 1 AND is_incoming = 0 AND status = 'SENT' AND is_group = 0 ORDER BY sent_at", null,
    ).readAll { it.toMessage() }.filter { it.isUndeliveredRcs }

    /** Removes a message for good. Returns the names of its saved files, for the caller to delete. */
    fun deleteMessage(message: Message): List<String> {
        val files = attachments(readableDatabase, message.id).map { it.path }.filter { it.isNotEmpty() }
        inTransaction { db ->
            deleteRows(db, message.id)
            db.insertWithOnConflict("deleted_messages", null, ContentValues().apply {
                put("id", message.id); put("conversation_id", message.conversationId); put("sent_at", message.sentAt)
                put("is_incoming", message.isIncoming); put("text_hash", message.text.trim().hashCode())
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        return files
    }

    /** Removes one file or the text and keeps the rest of the message. The file's row stays as a note, or a sync would bring it back. */
    fun deletePart(message: Message, part: MessagePart): List<String> {
        if (part.position == MessagePart.TEXT) {
            inTransaction { db ->
                db.execSQL("UPDATE messages SET text = '' WHERE id = ?", arrayOf(message.id))
                // No time or text in it, so it can never match another message.
                db.insertWithOnConflict("deleted_messages", null, ContentValues().apply {
                    put("id", DELETED_TEXT + message.id); put("conversation_id", message.conversationId); put("sent_at", 0); put("is_incoming", false); put("text_hash", 0)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            return emptyList()
        }
        val file = attachment(message.id, part.position) ?: return emptyList()
        writableDatabase.execSQL(
            "UPDATE attachments SET path = '', name = '', retry_at = $NEVER WHERE message_id = ? AND position = ?", arrayOf<Any>(message.id, part.position),
        )
        return listOf(file.path).filter { it.isNotEmpty() }
    }

    /** Also those the user deleted. */
    private fun attachments(db: SQLiteDatabase, messageId: String): List<Attachment> =
        db.rawQuery("SELECT * FROM attachments WHERE message_id = ? ORDER BY position", arrayOf(messageId)).readAll { it.toAttachment() }

    fun attachment(messageId: String, position: Int): Attachment? =
        attachments(readableDatabase, messageId).firstOrNull { it.position == position && !it.isDeleted }

    /** The newest file that still has to be saved, or null. [sourcePattern] is a GLOB on where it comes from. */
    fun nextToSave(sourcePattern: String, now: Long): Attachment? = readableDatabase.rawQuery(
        "SELECT * FROM attachments WHERE path = '' AND retry_at <= $now AND source GLOB ? " +
            "AND message_id NOT IN (SELECT id FROM sync_off_messages) AND NOT EXISTS (SELECT 1 FROM messages " +
            "JOIN chat_options ON chat_options.conversation_id = messages.conversation_id AND is_sync_off = 1 " +
            "WHERE messages.id = attachments.message_id) ORDER BY rowid DESC LIMIT 1", arrayOf(sourcePattern),
    ).readAll { it.toAttachment() }.firstOrNull()

    /** False when the message was deleted or got a better file in the meantime. */
    fun setSaved(attachment: Attachment, fileName: String, size: Long, mimeType: String): Boolean =
        writableDatabase.update(
            "attachments", ContentValues().apply { put("path", fileName); put("size", size); put("mime", mimeType) },
            "message_id = ? AND position = ? AND source = ? AND retry_at != $NEVER",
            arrayOf(attachment.messageId, attachment.position.toString(), attachment.source),
        ) > 0

    fun isFileUsed(fileName: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM attachments WHERE path = ? LIMIT 1", arrayOf(fileName)).use { it.moveToFirst() }

    /** Tries again later: after 5 minutes, then 20, up to once a week. Never gives up. */
    fun countFailure(attachment: Attachment, now: Long) = writableDatabase.execSQL(
        "UPDATE attachments SET retry_at = $now + MIN(604800000, 300000 * (1 << (2 * MIN(failures, 8)))), failures = failures + 1 " +
            "WHERE message_id = ? AND position = ?", arrayOf<Any>(attachment.messageId, attachment.position),
    )

    fun mediaSummary() = MediaSummary(
        saved = count("SELECT COUNT(*) FROM attachments WHERE path != ''"),
        total = count("SELECT COUNT(*) FROM attachments WHERE retry_at != $NEVER"),
        failed = count("SELECT COUNT(*) FROM attachments WHERE path = '' AND retry_at != $NEVER AND (failures > 0 OR source GLOB '*:')"),
        savedBytes = readableDatabase.rawQuery("SELECT TOTAL(size) FROM attachments WHERE path != ''", null)
            .use { if (it.moveToFirst()) it.getDouble(0).toLong() else 0 },
    )

    /** Live chats whose full history isn't saved yet: RCS chats first, then the most recent. */
    fun chatsWithoutFullHistory(): List<String> = readableDatabase.rawQuery(
        "SELECT id FROM conversations LEFT JOIN history ON conversation_id = id WHERE id NOT LIKE 'local:%' " +
            "AND COALESCE(is_done, 0) = 0 AND id NOT IN ($SYNC_OFF_CHATS) ORDER BY COALESCE(failures, 0), is_rcs DESC, last_message_at DESC", null,
    ).readAll { it.getString(0) }

    /** Messages in live chats, and how many of those lie in the part of the history that has been gone through. */
    fun historyProgress(): Pair<Int, Int> {
        // Google's cursor time can be in microseconds, ours is in milliseconds.
        val reached = "CASE WHEN next_ts > 100000000000000 THEN next_ts / 1000 ELSE next_ts END"
        return count(
            "SELECT COUNT(*) FROM messages JOIN history ON history.conversation_id = messages.conversation_id " +
                "WHERE messages.conversation_id NOT IN ($SYNC_OFF_CHATS) AND (is_done = 1 OR (next_ts > 0 AND sent_at >= $reached))",
        ) to count("SELECT COUNT(*) FROM messages WHERE conversation_id NOT LIKE 'local:%' AND NOT $IN_TRASH AND conversation_id NOT IN ($SYNC_OFF_CHATS)")
    }

    fun isSyncOff(conversationId: String): Boolean =
        readableDatabase.rawQuery("$SYNC_OFF_CHATS AND conversation_id = ?", arrayOf(conversationId)).use { it.count > 0 }

    // ---- locked chats, spam and folders

    @Volatile private var privateIds: Set<String>? = null

    /** Also asked on the main thread, so it is kept in memory. */
    fun isPrivate(conversationId: String): Boolean =
        conversationId in (privateIds ?: readableDatabase.rawQuery(PRIVATE_CHATS, null).readAll { it.getString(0) }.toSet().also { privateIds = it })

    /** For alerts that only say a name. */
    fun isPrivateNamed(name: String): Boolean = readableDatabase.rawQuery("$PRIVATE_CHATS AND conversation_id IN (SELECT id FROM conversations WHERE name = ?)", arrayOf(name)).use { it.count > 0 }

    fun setPrivate(ids: Collection<String>, isPrivate: Boolean) { setExtra(ids, "is_private", if (isPrivate) 1 else 0); privateIds = null }
    fun setSpamChoice(ids: Collection<String>, choice: SpamChoice) = setExtra(ids, "spam_choice", choice.stored)
    fun setAnswered(ids: Collection<String>, time: Long) = setExtra(ids, "answered_at", time)

    private fun setExtra(ids: Collection<String>, column: String, value: Any) = inTransaction { db ->
        ids.forEach { id ->
            db.execSQL("INSERT OR IGNORE INTO chat_extras(conversation_id) VALUES(?)", arrayOf(id))
            db.execSQL("UPDATE chat_extras SET $column = ? WHERE conversation_id = ?", arrayOf(value, id))
        }
    }

    fun setFolder(ids: Collection<String>, folder: String, isIn: Boolean) = inTransaction { db ->
        ids.forEach { db.execSQL(if (isIn) "INSERT OR IGNORE INTO chat_folders VALUES(?, ?)" else "DELETE FROM chat_folders WHERE conversation_id = ? AND folder = ?", arrayOf(it, folder)) }
    }

    /** Null deletes the folder. Its chats stay. */
    fun renameFolder(folder: String, newName: String?) {
        if (newName != null) writableDatabase.execSQL("UPDATE OR IGNORE chat_folders SET folder = ? WHERE folder = ?", arrayOf(newName, folder))
        writableDatabase.execSQL("DELETE FROM chat_folders WHERE folder = ?", arrayOf(folder))
    }

    /** By chat. */
    fun newestMessages(): Map<String, Message> = readableDatabase.rawQuery(
        "SELECT messages.* FROM conversations JOIN messages ON messages.id = " +
            "(SELECT id FROM messages WHERE conversation_id = conversations.id AND is_system = 0 ORDER BY sent_at DESC LIMIT 1)", null,
    ).readAll { it.toMessage() }.associateBy { it.conversationId }

    /** By message, for those that have a photo or video on this phone. */
    fun firstPictures(messageIds: List<String>): Map<String, Attachment> = messageIds.chunked(500).flatMap { chunk ->
        readableDatabase.rawQuery("SELECT * FROM attachments WHERE message_id IN (${chunk.joinToString(",") { "?" }}) AND path != '' ORDER BY position", chunk.toTypedArray()).readAll { it.toAttachment() }
    }.filter { (it.isImage || it.isVideo) && isShown(it) }.asReversed().associateBy { it.messageId }

    fun factsAbout(conversationId: String) = ChatFacts(
        hasWritten = readableDatabase.rawQuery("SELECT 1 FROM messages WHERE conversation_id = ? AND is_incoming = 0 AND is_system = 0 LIMIT 1", arrayOf(conversationId)).use { it.count > 0 },
        received = readableDatabase.rawQuery(
            "SELECT text FROM messages WHERE conversation_id = ? AND is_incoming = 1 AND is_system = 0 AND text != '' ORDER BY sent_at DESC LIMIT ${ChatFacts.TEXTS}", arrayOf(conversationId),
        ).readAll { it.getString(0) },
    )

    /** Nothing the user locked, or wants to be reminded of. */
    fun receivedBetween(conversationId: String, from: Long, to: Long): List<Message> = readableDatabase.rawQuery(
        "SELECT * FROM messages WHERE conversation_id = ? AND is_incoming = 1 AND sent_at BETWEEN $from AND $to AND id NOT IN (SELECT id FROM locked_messages) AND id NOT IN (SELECT id FROM reminders)",
        arrayOf(conversationId),
    ).readAll { it.toMessage() }

    fun messagesWithLinks(conversationId: String): List<Message> = readableDatabase.rawQuery(
        "SELECT * FROM messages WHERE conversation_id = ? AND (text LIKE '%http%' OR text LIKE '%www.%') ORDER BY sent_at DESC", arrayOf(conversationId),
    ).readAll { it.toMessage() }.filter { it.id !in hiddenMessages }

    fun setPinned(ids: Collection<String>, isPinned: Boolean) = setOption(ids, "is_pinned", if (isPinned) 1 else 0)
    fun setMuted(ids: Collection<String>, isMuted: Boolean) = setOption(ids, "is_muted", if (isMuted) 1 else 0)

    /** Turning it back on goes through the whole chat again, because anything could have been missed. */
    fun setSyncOff(ids: Collection<String>, isOff: Boolean) {
        setOption(ids, "is_sync_off", if (isOff) 1 else 0)
        if (!isOff) ids.forEach { setHistoryCursor(it, next = null, isDone = false) }
    }

    fun setMessagesSyncOff(ids: Collection<String>, isOff: Boolean) = setListed("sync_off_messages", ids, isOff)
    fun setLocked(ids: Collection<String>, isLocked: Boolean) = setListed("locked_messages", ids, isLocked)

    private fun setListed(table: String, ids: Collection<String>, isListed: Boolean) = inTransaction { db ->
        val sql = if (isListed) "INSERT OR IGNORE INTO $table(id) VALUES(?)" else "DELETE FROM $table WHERE id = ?"
        ids.forEach { db.execSQL(sql, arrayOf(it)) }
    }

    fun hasLockedMessages(conversationId: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM locked_messages JOIN messages ON messages.id = locked_messages.id WHERE conversation_id = ? LIMIT 1",
        arrayOf(conversationId),
    ).use { it.count > 0 }

    fun setBlocked(ids: Collection<String>, isBlocked: Boolean) = setOption(ids, "is_blocked", if (isBlocked) 1 else 0)
    fun setDraft(id: String, draft: String) = setOption(listOf(id), "draft", draft)
    fun setCustomName(id: String, name: String) = setOption(listOf(id), "custom_name", name)

    /** The newest message Google Messages knows, for telling it how far the user has read. */
    fun newestGoogleId(conversationId: String): String? = readableDatabase.rawQuery(
        "SELECT id FROM messages WHERE conversation_id = ? AND id NOT LIKE 'tmp_%' AND id NOT LIKE 'sms:%' AND id NOT LIKE 'mms:%' " +
            "ORDER BY sent_at DESC LIMIT 1", arrayOf(conversationId),
    ).readAll { it.getString(0) }.firstOrNull()

    /** When the next scheduled message is due, or null. */
    fun nextScheduledAt(): Long? = readableDatabase.rawQuery("SELECT MIN(sent_at) FROM messages WHERE status = 'SCHEDULED'", null)
        .use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    /** Moves messages whose time has come to the send queue. */
    fun queueDue(now: Long): Int = writableDatabase.update(
        "messages", ContentValues().apply { put("status", DeliveryStatus.QUEUED.name); put("sent_at", now) },
        "status = 'SCHEDULED' AND sent_at <= $now", null,
    )

    fun reschedule(id: String, time: Long) {
        writableDatabase.execSQL("UPDATE messages SET sent_at = ? WHERE id = ? AND status = 'SCHEDULED'", arrayOf<Any>(time, id))
    }

    /** Takes back a message that hasn't been sent. Its files stay, for editing. Null when it is too late. */
    fun takeBack(id: String): Message? {
        val message = message(id)?.takeIf { it.status == DeliveryStatus.SCHEDULED }?.copy(replyToId = replyTo(id)) ?: return null
        inTransaction { deleteRows(it, id) }
        return message
    }

    /** Empties and hides chats until a new message arrives. What was in them goes to the trash. */
    fun deleteChats(ids: Collection<String>, now: Long) = inTransaction { db ->
        ids.forEach { id ->
            val batch = newBatch(db, id, isWholeChat = true, now)
            // Newer ones came after the user decided.
            db.execSQL("UPDATE messages SET conversation_id = ? WHERE conversation_id = ? AND sent_at <= ?", arrayOf<Any>(trashId(batch), id, now))
            stopUnsent(db, batch)
            db.execSQL("DELETE FROM trash WHERE batch = $batch AND NOT EXISTS (SELECT 1 FROM messages WHERE conversation_id = '${trashId(batch)}')")
        }
        setOption(ids, "deleted_before", now)
        ids.forEach { setHistoryCursor(it, next = null, isDone = true); setMissedSince(it, 0) }
    }

    private fun setOption(ids: Collection<String>, column: String, value: Any) = inTransaction { db ->
        ids.forEach { id ->
            db.execSQL("INSERT OR IGNORE INTO chat_options(conversation_id) VALUES(?)", arrayOf(id))
            db.execSQL("UPDATE chat_options SET $column = ? WHERE conversation_id = ?", arrayOf(value, id))
        }
    }

    fun historyCursor(conversationId: String): PageCursor? = readableDatabase.rawQuery(
        "SELECT next_id, next_ts FROM history WHERE conversation_id = ? AND next_id != ''", arrayOf(conversationId),
    ).readAll { PageCursor(it.getString(0), it.getLong(1)) }.firstOrNull()

    fun setHistoryCursor(conversationId: String, next: PageCursor?, isDone: Boolean) = updateHistory(conversationId) {
        put("next_id", next?.messageId.orEmpty()); put("next_ts", next?.timestamp ?: 0L); put("is_done", isDone); put("failures", 0)
    }

    fun countHistoryFailure(conversationId: String) = inTransaction { db ->
        db.execSQL("INSERT OR IGNORE INTO history(conversation_id) VALUES(?)", arrayOf(conversationId))
        db.execSQL("UPDATE history SET failures = failures + 1 WHERE conversation_id = ?", arrayOf(conversationId))
    }

    /** Remembers that a chat has newer messages than we do. Kept until they are loaded, even if the app is closed. */
    fun noteMissed(conversationId: String, latestAt: Long): Boolean {
        if (isSyncOff(conversationId)) return false
        val newest = readableDatabase.rawQuery(
            "SELECT MAX(COALESCE((SELECT MAX(sent_at) FROM messages WHERE conversation_id = ?1 AND id NOT LIKE 'tmp_%'), 0), " +
                "COALESCE((SELECT deleted_before FROM chat_options WHERE conversation_id = ?1), 0))", arrayOf(conversationId),
        ).use { if (it.moveToFirst()) it.getLong(0) else 0 }
        if (newest == 0L || latestAt <= newest + 1000) return false
        if (missedSince(conversationId) == 0L) setMissedSince(conversationId, newest)
        return true
    }

    fun chatsWithMissedMessages(): List<String> =
        readableDatabase.rawQuery("SELECT conversation_id FROM history WHERE missed_since > 0", null).readAll { it.getString(0) }

    fun missedSince(conversationId: String): Long =
        readableDatabase.rawQuery("SELECT missed_since FROM history WHERE conversation_id = ?", arrayOf(conversationId))
            .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    fun setMissedSince(conversationId: String, time: Long) = updateHistory(conversationId) { put("missed_since", time) }

    private fun updateHistory(conversationId: String, values: ContentValues.() -> Unit) = inTransaction { db ->
        db.execSQL("INSERT OR IGNORE INTO history(conversation_id) VALUES(?)", arrayOf(conversationId))
        db.update("history", ContentValues().apply(values), "conversation_id = ?", arrayOf(conversationId))
    }

    /** Which of these we have already. */
    fun knownIds(ids: List<String>): Set<String> = ids.chunked(500).flatMapTo(HashSet()) { chunk ->
        readableDatabase.rawQuery("SELECT id FROM messages WHERE id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
            .readAll { it.getString(0) }
    }

    /** The newest messages containing [text]. */
    /** The newest messages with exactly [text] in them. Quick, so they can show while [searchLoosely] is still looking. */
    fun search(text: String, limit: Int, filter: SearchFilter): List<SearchHit> {
        val (where, values) = searchable(filter)
        val pattern = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val search = LooseSearch(text)
        return readableDatabase.rawQuery(
            "SELECT messages.*, $CHAT_NAME FROM messages JOIN conversations ON conversations.id = conversation_id " +
                "WHERE text LIKE ? ESCAPE '\\' AND $where ORDER BY sent_at DESC LIMIT $limit", (listOf(pattern) + values).toTypedArray(),
        ).readAll { row -> row.toMessage().let { SearchHit(it, row.getString(11), search.match(it.text) ?: SearchMatch(0, emptyList())) } }
    }

    /** Locked chats can only be searched from inside. */
    private fun searchable(filter: SearchFilter): Pair<String, List<String>> {
        val (conditions, values) = filter.conditions()
        return "is_system = 0 AND NOT $IN_TRASH" + (if (filter.chatId == null) " AND messages.conversation_id NOT IN ($PRIVATE_CHATS)" else "") + conditions to values
    }

    /** The newest messages the filter lets through, when nothing was typed. */
    fun newestFor(filter: SearchFilter, limit: Int): List<SearchHit> {
        val (where, values) = searchable(filter)
        return readableDatabase.rawQuery(
            "SELECT messages.*, $CHAT_NAME FROM messages JOIN conversations ON conversations.id = conversation_id WHERE $where ORDER BY sent_at DESC LIMIT $limit", values.toTypedArray(),
        ).readAll { SearchHit(it.toMessage(), it.getString(11), SearchMatch(0, emptyList())) }
    }

    /** With the files of each message, for the pictures beside the results. */
    fun withFiles(hits: List<SearchHit>, kind: SearchKind): List<SearchHit> = hits.mapNotNull { hit ->
        val files = attachments(readableDatabase, hit.message.id).filter { !it.isDeleted && kind.includes(it) }
        val needsFile = kind != SearchKind.ANY && kind != SearchKind.LINKS
        if (needsFile && files.isEmpty() || hit.text.isBlank() && files.isEmpty()) null else hit.copy(message = hit.message.copy(attachments = files))
    }

    fun sendersIn(conversationId: String): List<String> = readableDatabase.rawQuery(
        "SELECT sender_name FROM messages WHERE conversation_id = ? AND is_incoming = 1 AND sender_name != '' GROUP BY sender_name ORDER BY COUNT(*) DESC", arrayOf(conversationId),
    ).readAll { it.getString(0) }

    /** In the words of pictures and voice memos. Sorted like [searchLoosely]. */
    fun searchFiles(text: String, limit: Int, filter: SearchFilter): List<SearchHit> {
        val search = LooseSearch(text)
        val (where, values) = searchable(filter)
        return readableDatabase.rawQuery(
            "SELECT messages.*, $CHAT_NAME, file_texts.text, file_texts.position FROM file_texts JOIN messages ON messages.id = file_texts.message_id " +
                "JOIN conversations ON conversations.id = conversation_id WHERE file_texts.text != '' AND $where", values.toTypedArray(),
        ).use { row ->
            buildList {
                while (row.moveToNext()) {
                    val words = row.getString(12).replace('\n', ' ')
                    val match = search.match(words) ?: continue
                    val message = row.toMessage()
                    val file = attachments(readableDatabase, message.id).firstOrNull { it.position == row.getInt(13) && !it.isDeleted } ?: continue
                    add(SearchHit(message, row.getString(11), match, file, words))
                }
            }
        }.sortedWith(compareByDescending<SearchHit> { it.match.score }.thenByDescending { it.message.sentAt }).take(limit)
    }

    /** Saved ones nobody has looked through yet, newest first. */
    fun picturesToRead(limit: Int): List<Attachment> = readableDatabase.rawQuery(
        "SELECT attachments.* FROM attachments JOIN messages ON messages.id = message_id WHERE $UNREAD_PICTURE ORDER BY sent_at DESC LIMIT $limit", null,
    ).readAll { it.toAttachment() }

    /** How many were read, and how many are left. */
    fun pictureTextCounts(): Pair<Int, Int> = count("SELECT COUNT(*) FROM file_texts") to count("SELECT COUNT(*) FROM attachments JOIN messages ON messages.id = message_id WHERE $UNREAD_PICTURE")

    fun saveFileText(file: Attachment, text: String) = writableDatabase.execSQL("INSERT OR REPLACE INTO file_texts VALUES(?, ?, ?)", arrayOf(file.messageId, file.position, text))
    fun fileText(file: Attachment): String? = readableDatabase.rawQuery("SELECT text FROM file_texts WHERE message_id = ? AND position = ${file.position}", arrayOf(file.messageId)).readAll { it.getString(0) }.firstOrNull()

    private class Found(val id: String, val sentAt: Long, val match: SearchMatch)

    /** Goes through every message. The best matches come first, and among equals the newest. Null once [isOutdated]. */
    fun searchLoosely(text: String, limit: Int, filter: SearchFilter, isOutdated: () -> Boolean): List<SearchHit>? {
        val search = LooseSearch(text)
        val order = compareBy<Found>({ it.match.score }, { it.sentAt })
        val best = PriorityQueue(limit + 1, order)
        val (where, values) = searchable(filter)
        readableDatabase.rawQuery("SELECT id, sent_at, text FROM messages WHERE text != '' AND $where", values.toTypedArray()).use { row ->
            while (row.moveToNext()) {
                if (row.position % 500 == 0 && isOutdated()) return null
                val match = search.match(row.getString(2)) ?: continue
                best += Found(row.getString(0), row.getLong(1), match)
                if (best.size > limit) best.poll()
            }
        }
        val found = best.sortedWith(order.reversed())
        if (found.isEmpty()) return emptyList()
        val messages = readableDatabase.rawQuery(
            "SELECT messages.*, $CHAT_NAME FROM messages JOIN conversations ON conversations.id = conversation_id " +
                "WHERE messages.id IN (${found.joinToString(",") { "?" }})", found.map { it.id }.toTypedArray(),
        ).readAll { it.toMessage() to it.getString(11) }.associateBy { it.first.id }
        return found.mapNotNull { hit -> messages[hit.id]?.let { (message, name) -> SearchHit(message, name, hit.match) } }
    }

    /** Newest first. */
    fun incomingSince(time: Long): List<Message> =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE is_incoming = 1 AND NOT $IN_TRASH AND sent_at >= $time ORDER BY sent_at DESC LIMIT 20", null).readAll { it.toMessage() }

    /** Of one chat, or of all that aren't locked, blocked or in the trash. Goes through every message. */
    fun statsOf(chatId: String?): ChatStats? {
        val counter = StatsCounter(LocalDate.now())
        val wanted = if (chatId == null) "NOT $IN_TRASH AND conversation_id != '${Conversation.NOTES_ID}' AND conversation_id NOT IN ($PRIVATE_CHATS) AND conversation_id NOT IN ($BLOCKED_CHATS)" else "conversation_id = ?"
        readableDatabase.rawQuery(
            "SELECT conversation_id, sent_at, is_incoming, sender_name, text, (SELECT COUNT(*) FROM attachments WHERE message_id = messages.id AND retry_at != $NEVER) FROM messages " +
                "WHERE is_system = 0 AND $wanted ORDER BY conversation_id, sent_at", listOfNotNull(chatId).toTypedArray(),
        ).use { row -> while (row.moveToNext()) counter.add(row.getString(0), row.getLong(1), row.getInt(2) != 0, row.getString(3), row.getString(4), row.getInt(5)) }
        return counter.result()
    }

    /** One line for each chat and year, with the message that says most. Pictures go before words. Newest year first. */
    fun onThisDay(day: LocalDate): List<DayMemory> {
        val first = readableDatabase.rawQuery("SELECT MIN(sent_at) FROM messages WHERE sent_at > 0 AND NOT $IN_TRASH", null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else return emptyList() }
        val firstYear = Instant.ofEpochMilli(first).atZone(ZoneId.systemDefault()).year
        return (day.year - 1 downTo firstYear).filter { day.monthValue != 2 || day.dayOfMonth != 29 || Year.isLeap(it.toLong()) }.flatMap { year ->
            val date = day.withYear(year)
            readableDatabase.rawQuery(
                "SELECT messages.*, $CHAT_NAME FROM messages JOIN conversations ON conversations.id = conversation_id WHERE sent_at >= ? AND sent_at < ? AND is_system = 0 AND NOT $IN_TRASH " +
                    "AND conversation_id NOT IN ($PRIVATE_CHATS) AND conversation_id NOT IN ($BLOCKED_CHATS) ORDER BY sent_at", arrayOf("${startOfDay(date)}", "${startOfDay(date.plusDays(1))}"),
            ).readAll { it.toMessage() to it.getString(11) }.groupBy { it.first.conversationId }.values.map { found ->
                val withPicture = found.firstNotNullOfOrNull { (message, _) -> attachments(readableDatabase, message.id).firstOrNull { !it.isDeleted && (it.isImage || it.isVideo) && it.path.isNotEmpty() }?.let { message to it } }
                val longest = found.maxBy { it.first.text.length }.first
                DayMemory(year, withPicture?.first?.takeIf { it.text.isNotEmpty() } ?: longest, found.first().second, found.size, withPicture?.second)
            }.sortedByDescending { it.count }
        }
    }

    /** Every day something was written, for jumping there. */
    fun daysWithMessages(conversationId: String?): Set<LocalDate> = readableDatabase.rawQuery(
        "SELECT DISTINCT date(sent_at / 1000, 'unixepoch', 'localtime') FROM messages WHERE ${if (conversationId == null) "NOT $IN_TRASH AND conversation_id NOT IN ($PRIVATE_CHATS)" else "conversation_id = ?"}", conversationId?.let { arrayOf(it) },
    ).readAll { LocalDate.parse(it.getString(0)) }.toSet()

    fun firstMessageSince(conversationId: String, time: Long): String? = readableDatabase.rawQuery(
        "SELECT id FROM messages WHERE conversation_id = ? AND sent_at >= $time ORDER BY sent_at LIMIT 1", arrayOf(conversationId),
    ).readAll { it.getString(0) }.firstOrNull()

    fun countSince(conversationId: String, time: Long): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM messages WHERE conversation_id = ? AND sent_at >= $time", arrayOf(conversationId),
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun setStatus(messageId: String, status: DeliveryStatus) {
        writableDatabase.update(
            "messages", ContentValues().apply { put("status", status.name) }, "id = ?", arrayOf(messageId),
        )
    }

    fun markRead(conversationId: String) {
        writableDatabase.update(
            "conversations", ContentValues().apply { put("is_unread", false) }, "id = ?", arrayOf(conversationId),
        )
    }

    fun summary() = HistorySummary(
        messages = count("SELECT COUNT(*) FROM messages WHERE NOT $IN_TRASH"),
        chats = count("SELECT COUNT(*) FROM conversations"),
        unmatchedChats = count("SELECT COUNT(*) FROM conversations WHERE id LIKE 'local:%' AND id != '${Conversation.NOTES_ID}'"),
    )

    /** Why imported chats sit next to a live chat of the same name. Counts only, safe to log. */
    fun describeDuplicates(): String {
        val pairs = "FROM conversations AS old JOIN conversations AS live ON live.name = old.name " +
            "AND old.id LIKE 'local:%' AND live.id NOT LIKE 'local:%'"
        val recent = "old.id IN (SELECT conversation_id FROM messages WHERE sent_at > ${System.currentTimeMillis() - 7 * 86_400_000L})"
        return listOf(
            "imported" to "SELECT COUNT(*) FROM conversations WHERE id LIKE 'local:%'",
            "live" to "SELECT COUNT(*) FROM conversations WHERE id NOT LIKE 'local:%'",
            "live without numbers" to "SELECT COUNT(*) FROM conversations WHERE id NOT LIKE 'local:%' AND address_key = ''",
            "same-name pairs" to "SELECT COUNT(*) $pairs",
            "pairs, live has no number" to "SELECT COUNT(*) $pairs AND live.address_key = ''",
            "pairs, same number" to "SELECT COUNT(*) $pairs AND live.address_key = old.address_key",
            "pairs, live contains old number" to "SELECT COUNT(*) $pairs AND live.address_key != old.address_key AND instr(live.address_key, old.address_key) > 0",
            "pairs, old contains live number" to "SELECT COUNT(*) $pairs AND live.address_key != '' AND live.address_key != old.address_key AND instr(old.address_key, live.address_key) > 0",
            "pairs, live is RCS" to "SELECT COUNT(*) $pairs AND live.is_rcs = 1",
            "pairs, live is group" to "SELECT COUNT(*) $pairs AND live.is_group = 1",
            "pairs, old is group" to "SELECT COUNT(*) $pairs AND old.is_group = 1",
            "pairs, active this week" to "SELECT COUNT(*) $pairs AND $recent",
            "live pairs with each other" to "SELECT COUNT(*) FROM conversations a JOIN conversations b ON a.name = b.name AND a.id < b.id " +
                "WHERE a.id NOT LIKE 'local:%' AND b.id NOT LIKE 'local:%'",
            "live pairs, same number" to "SELECT COUNT(*) FROM conversations a JOIN conversations b ON a.address_key = b.address_key AND a.id < b.id " +
                "WHERE a.id NOT LIKE 'local:%' AND b.id NOT LIKE 'local:%' AND a.address_key != ''",
            "messages in imported chats" to "SELECT COUNT(*) FROM messages WHERE conversation_id LIKE 'local:%'",
            "messages without a chat" to "SELECT COUNT(*) FROM messages WHERE conversation_id NOT IN (SELECT id FROM conversations)",
        ).joinToString("; ", "duplicate check: ") { (name, sql) -> "$name ${count(sql)}" }
    }

    /**
     * The phone's own copies of the last month that have no partner from Google, and how many of those look like a
     * message next to them. Counts only, safe to log.
     */
    fun describeLookalikes(): String {
        val since = System.currentTimeMillis() - 30 * 86_400_000L
        val copies = "FROM messages AS copy WHERE sent_at > $since AND (id LIKE 'sms:%' OR id LIKE 'mms:%') AND NOT $IN_TRASH AND conversation_id NOT LIKE 'local:%'"
        fun near(minutes: Int, content: String) = "AND EXISTS (SELECT 1 FROM messages AS other WHERE other.conversation_id = copy.conversation_id AND other.id != copy.id " +
            "AND other.is_incoming = copy.is_incoming AND ABS(other.sent_at - copy.sent_at) < $minutes * 60000 AND $content)"
        return listOf(
            "alone" to "", "of them MMS" to "AND id LIKE 'mms:%'", "sent" to "AND is_incoming = 0", "in RCS chats" to "AND conversation_id IN (SELECT id FROM conversations WHERE is_rcs = 1)",
            "same text within 5 min" to near(5, "TRIM(LOWER(other.text)) = TRIM(LOWER(copy.text)) AND copy.text != ''"),
            "same text within a day" to near(1440, "TRIM(LOWER(other.text)) = TRIM(LOWER(copy.text)) AND copy.text != ''"),
            "same start within 5 min" to near(5, "SUBSTR(TRIM(LOWER(other.text)), 1, 12) = SUBSTR(TRIM(LOWER(copy.text)), 1, 12) AND copy.text != ''"),
            "anything within 3 s" to "AND EXISTS (SELECT 1 FROM messages AS other WHERE other.conversation_id = copy.conversation_id AND other.id != copy.id AND other.is_incoming = copy.is_incoming AND ABS(other.sent_at - copy.sent_at) < 3000)",
        ).joinToString("; ", "phone copies: ") { (name, where) -> "$name ${count("SELECT COUNT(*) $copies $where")}" }
    }

    /** One line per pair of chats that share a name: how they differ, without saying who they are. Safe to log. */
    fun describeSameNamePairs(): List<String> {
        val now = System.currentTimeMillis()
        val keys = conversations().filter { !it.isGroup && !it.isImported }.map { it.addressKey.split(',') }
        val timesSeen = keys.filter { it.size > 1 }.flatten().groupingBy { it }.eachCount()
        fun describe(chat: Conversation) = (if (chat.isImported) "imported" else "live") + (if (chat.isRcs) " RCS" else " SMS") +
            (if (chat.isGroup) " group" else "") + (if (chat.preview.isEmpty()) " no-preview" else "") +
            " numbers=${chat.addressKey.split(',').size} days-ago=${(now - chat.lastMessageAt) / 86_400_000}" +
            " messages=${messages(chat.id, 100_000).size}"
        return conversations().groupBy { it.name }.filter { it.value.size > 1 }.values.take(15).map { chats ->
            val sets = chats.map { it.addressKey.split(',').toSet() }
            val shared = sets.reduce { a, b -> a intersect b }
            val extra = sets.reduce { a, b -> a union b } - shared
            "same name: " + chats.joinToString(" | ", transform = ::describe) + " | shared=${shared.size} extra=" +
                extra.map { "len${it.length}x${timesSeen[it] ?: 0}" }
        } + "one-to-one chats with an extra number: ${keys.count { it.size > 1 }}, own numbers known: ${ownNumbers.size}"
    }

    private fun count(sql: String): Int =
        readableDatabase.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun conversations(): List<Conversation> =
        readableDatabase.rawQuery(
            "$CHATS WHERE last_message_at > COALESCE(deleted_before, 0) AND COALESCE(is_blocked, 0) = 0 ORDER BY COALESCE(is_pinned, 0) DESC, last_message_at DESC", null,
        )
            .readAll { it.toConversation() }.filter { it.id !in hiddenChats }

    fun blockedConversations(): List<Conversation> =
        readableDatabase.rawQuery("$CHATS WHERE is_blocked = 1 ORDER BY last_message_at DESC", null).readAll { it.toConversation() }

    fun unreadIds(): List<String> =
        readableDatabase.rawQuery("SELECT id FROM conversations WHERE is_unread = 1", null).readAll { it.getString(0) }

    fun conversation(id: String): Conversation? =
        readableDatabase.rawQuery("$CHATS WHERE chat.id = ?", arrayOf(id))
            .readAll { it.toConversation() }.firstOrNull()

    /** The chat an alert is about. Google titles it with the name, or with the number when it knows no name. */
    fun conversationTitled(title: String): Conversation? =
        uniqueConversationNamed(title) ?: if (looksLikeAddress(title)) conversationWith(normalizeAddress(title))?.let { conversation(it.id) } else null // with its options

    /** Null when two chats share the name, so a reply can never go to the wrong person. */
    fun uniqueConversationNamed(name: String): Conversation? =
        readableDatabase.rawQuery("$CHATS WHERE name = ? AND chat.id NOT LIKE 'local:%' LIMIT 2", arrayOf(name))
            .readAll { it.toConversation() }.singleOrNull()

    /** All photos and videos of the chat that [messageId] is in, oldest first. */
    fun picturesAround(messageId: String): List<SavedFile> = readableDatabase.rawQuery(
        "SELECT attachments.*, messages.conversation_id AS chat_id, sent_at, $CHAT_NAME AS chat_name FROM attachments JOIN messages ON messages.id = message_id " +
            "JOIN conversations ON conversations.id = messages.conversation_id WHERE messages.conversation_id = (SELECT conversation_id FROM messages WHERE id = ?) " +
            "AND (mime LIKE 'image/%' OR mime LIKE 'video/%') ORDER BY sent_at, position", arrayOf(messageId),
    ).readAll(::toSavedFile).filter { isShown(it.attachment) }

    private fun isShown(file: Attachment) = !file.isDeleted && file.messageId !in hiddenMessages && MessagePart(file.messageId, file.position) !in hiddenParts

    private fun toSavedFile(row: Cursor): SavedFile {
        fun column(name: String) = row.getColumnIndexOrThrow(name)
        return SavedFile(row.toAttachment(), row.getString(column("chat_id")), row.getString(column("chat_name")), row.getLong(column("sent_at")))
    }

    /** Newest first. */
    fun savedFiles(kind: SavedKind): List<SavedFile> {
        val isWanted = when (kind) {
            SavedKind.PHOTOS -> "mime LIKE 'image/%'"
            SavedKind.VIDEOS -> "mime LIKE 'video/%'"
            SavedKind.OTHER -> "mime NOT LIKE 'image/%' AND mime NOT LIKE 'video/%'"
        }
        return readableDatabase.rawQuery(
            "SELECT attachments.*, messages.conversation_id AS chat_id, sent_at, $CHAT_NAME AS chat_name FROM attachments JOIN messages ON messages.id = message_id " +
                "JOIN conversations ON conversations.id = messages.conversation_id WHERE path != '' AND $isWanted AND messages.conversation_id NOT IN ($PRIVATE_CHATS) ORDER BY sent_at DESC, position", null,
        ).readAll(::toSavedFile)
    }

    /** Photos, videos and files of at least [size] bytes, the largest first. Without locked chats and messages. */
    fun largeFiles(size: Long): List<SavedFile> = readableDatabase.rawQuery(
        "SELECT attachments.*, messages.conversation_id AS chat_id, sent_at, $CHAT_NAME AS chat_name FROM attachments JOIN messages ON messages.id = message_id " +
            "JOIN conversations ON conversations.id = messages.conversation_id WHERE path != '' AND size >= $size AND messages.id NOT LIKE 'tmp_%' " +
            "AND messages.id NOT IN (SELECT id FROM locked_messages) AND messages.conversation_id NOT IN ($PRIVATE_CHATS) ORDER BY size DESC, sent_at DESC", null,
    ).readAll(::toSavedFile).filter { isShown(it.attachment) }

    /** Names of files that only messages which are done use. A file on its way out must stay as it is. */
    fun settledFiles(): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT path FROM attachments WHERE path != '' AND path NOT IN (SELECT path FROM attachments WHERE message_id LIKE 'tmp_%' AND path != '')", null,
    ).readAll { it.getString(0) }.toSet()

    /** Messages that show one of [copies] show [kept] from now on. */
    fun useSameFile(kept: String, copies: List<String>) = inTransaction { db -> copies.forEach { db.execSQL("UPDATE attachments SET path = ? WHERE path = ?", arrayOf(kept, it)) } }

    fun trashBytes(): Long = readableDatabase.rawQuery("SELECT TOTAL(size) FROM attachments JOIN messages ON messages.id = message_id WHERE path != '' AND $IN_TRASH", null)
        .use { if (it.moveToFirst()) it.getDouble(0).toLong() else 0 }

    /** Everything in the chat that is no photo or video, newest first. */
    fun otherFilesIn(conversationId: String): List<SavedFile> = readableDatabase.rawQuery(
        "SELECT attachments.*, messages.conversation_id AS chat_id, sent_at, '' AS chat_name FROM attachments JOIN messages ON messages.id = message_id " +
            "WHERE conversation_id = ? AND mime NOT LIKE 'image/%' AND mime NOT LIKE 'video/%' ORDER BY sent_at DESC, position", arrayOf(conversationId),
    ).readAll(::toSavedFile)

    /** The largest first. */
    fun savedChats(): List<SavedChat> {
        val messages = readableDatabase.rawQuery("SELECT conversation_id, COUNT(*) FROM messages GROUP BY conversation_id", null)
            .readAll { it.getString(0) to it.getInt(1) }.toMap()
        val files = readableDatabase.rawQuery(
            "SELECT conversation_id, COUNT(*), TOTAL(size) FROM attachments JOIN messages ON messages.id = message_id WHERE path != '' GROUP BY conversation_id", null,
        ).readAll { it.getString(0) to (it.getInt(1) to it.getDouble(2).toLong()) }.toMap()
        return (conversations() + blockedConversations()).mapNotNull { chat ->
            val (count, bytes) = files[chat.id] ?: (0 to 0L)
            messages[chat.id]?.let { SavedChat(chat, it, count, bytes) }
        }.sortedWith(compareByDescending<SavedChat> { it.fileBytes }.thenByDescending { it.messageCount })
    }

    /** A chat's photos and videos, newest first. */
    fun picturesIn(conversationId: String): List<Attachment> = readableDatabase.rawQuery(
        "SELECT attachments.* FROM attachments JOIN messages ON messages.id = attachments.message_id WHERE conversation_id = ? " +
            "AND (mime LIKE 'image/%' OR mime LIKE 'video/%') ORDER BY sent_at DESC, position", arrayOf(conversationId),
    ).readAll { it.toAttachment() }.filter(::isShown)

    fun messages(conversationId: String, limit: Int): List<Message> {
        val files = readableDatabase.rawQuery(
            "SELECT * FROM attachments WHERE message_id IN " +
                "(SELECT id FROM messages WHERE conversation_id = ? ORDER BY sent_at DESC LIMIT $limit) ORDER BY position",
            arrayOf(conversationId),
        ).readAll { it.toAttachment() }.filter(::isShown).map { if (it.isAudio) it.copy(spokenText = fileText(it).orEmpty()) else it }.groupBy { it.messageId }
        val syncOff = readableDatabase.rawQuery(
            "SELECT messages.id FROM sync_off_messages JOIN messages ON messages.id = sync_off_messages.id WHERE conversation_id = ?",
            arrayOf(conversationId),
        ).readAll { it.getString(0) }.toSet()
        val locked = readableDatabase.rawQuery(
            "SELECT messages.id FROM locked_messages JOIN messages ON messages.id = locked_messages.id WHERE conversation_id = ?",
            arrayOf(conversationId),
        ).readAll { it.getString(0) }.toSet()
        fun timesFrom(table: String, column: String) = readableDatabase.rawQuery(
            "SELECT $table.id, $column FROM $table JOIN messages ON messages.id = $table.id WHERE conversation_id = ?", arrayOf(conversationId),
        ).readAll { it.getString(0) to it.getLong(1) }.toMap()
        val sentTimes = timesFrom("sent_times", "sent_times.sent_at")
        val reminders = timesFrom("reminders", "remind_at")
        val replies = readableDatabase.rawQuery("SELECT replies.id, reply_to FROM replies JOIN messages ON messages.id = replies.id WHERE conversation_id = ?", arrayOf(conversationId))
            .readAll { it.getString(0) to it.getString(1) }.toMap()
        return readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE conversation_id = ? ORDER BY sent_at DESC LIMIT $limit", arrayOf(conversationId),
        ).readAll { it.toMessage() }.map { it.copy(attachments = files[it.id].orEmpty(), isSyncOff = it.id in syncOff, isLocked = it.id in locked, sentEarlierAt = sentTimes[it.id] ?: 0, remindAt = reminders[it.id] ?: 0) }
            .map { message -> replies[message.id]?.let { message.copy(replyToId = it, quote = quoteOf(it, conversationId)) } ?: message }
            .filter { it.id !in hiddenMessages }.map { message -> if (hiddenParts.isEmpty()) message else message.keepParts { it !in hiddenParts } }.asReversed()
    }

    fun message(id: String): Message? =
        readableDatabase.rawQuery("SELECT * FROM messages WHERE id = ?", arrayOf(id))
            .readAll { it.toMessage() }.firstOrNull()?.let(::withAttachments)

    private fun withAttachments(message: Message) = message.copy(attachments = attachments(readableDatabase, message.id).filterNot { it.isDeleted })

    fun queuedMessages(): List<Message> =
        readableDatabase.rawQuery(
            "SELECT * FROM messages WHERE status IN (?, ?) ORDER BY sent_at", arrayOf(DeliveryStatus.QUEUED.name, DeliveryStatus.NEEDS_SMS.name),
        ).readAll { it.toMessage() }.map(::withAttachments)

    private inline fun inTransaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private inline fun <T> Cursor.readAll(read: (Cursor) -> T): List<T> = use {
        ArrayList<T>(count).also { rows -> while (moveToNext()) rows += read(this) }
    }

    private fun Conversation.toRow() = ContentValues().apply {
        put("id", id); put("name", name); put("is_group", isGroup); put("is_rcs", isRcs)
        put("is_unread", isUnread); put("is_read_only", isReadOnly)
        put("last_message_at", lastMessageAt); put("preview", preview); put("address_key", addressKey)
    }

    private fun Message.toRow() = ContentValues().apply {
        put("id", id); put("conversation_id", conversationId); put("sent_at", sentAt); put("text", text)
        put("sender_name", senderName); put("is_incoming", isIncoming); put("is_system", isSystem)
        put("is_rcs", isRcs); put("status", status.name); put("reactions", Reaction.encode(reactions))
        put("sim_id", simId)
    }

    private fun Attachment.toRow() = ContentValues().apply {
        put("message_id", messageId); put("position", position); put("mime", mimeType); put("name", name)
        put("size", size); put("source", source); put("media_key", key); put("path", path)
    }

    private fun Cursor.toAttachment() = Attachment(
        messageId = getString(0), position = getInt(1), mimeType = getString(2), name = getString(3), size = getLong(4),
        source = getString(5), key = getString(6), path = getString(7), isDeleted = getLong(9) == NEVER,
    )

    private fun Cursor.toConversation() = Conversation(
        id = getString(0), name = getString(1), isGroup = getInt(2) != 0, isRcs = getInt(3) != 0,
        isUnread = getInt(4) != 0, isReadOnly = getInt(5) != 0, lastMessageAt = getLong(6), preview = getString(7),
        addressKey = getString(8),
        isPinned = option(9), isMuted = option(10),
        syncState = when { option(11) -> SyncState.OFF; option(12) -> SyncState.PENDING; else -> SyncState.SAVED },
        isBlocked = option(13), draft = optionText(14), isPrivate = option(16),
        spamChoice = SpamChoice.entries.firstOrNull { columnCount > 17 && it.stored == getLong(17) } ?: SpamChoice.NONE, answeredAt = if (columnCount > 18) getLong(18) else 0,
        folders = optionText(19).split('\n').filter { it.isNotEmpty() },
    ).let { chat -> optionText(15).let { if (it.isEmpty()) chat else chat.copy(name = it) } }

    /** Only [CHATS] has these columns. */
    private fun Cursor.optionText(column: Int) = if (columnCount > column) getString(column).orEmpty() else ""
    private fun Cursor.option(column: Int) = columnCount > column && getInt(column) != 0

    private fun Cursor.toMessage() = Message(
        id = getString(0), conversationId = getString(1), sentAt = getLong(2), text = getString(3),
        senderName = getString(4), isIncoming = getInt(5) != 0, isSystem = getInt(6) != 0, isRcs = getInt(7) != 0,
        status = DeliveryStatus.valueOf(getString(8)), reactions = Reaction.decode(getString(9)), simId = getInt(10),
    )

    companion object {
        /** Backups only fit the version they were made with, so think twice before raising it. */
        const val VERSION = 6
        /** As the time of the next try: the user deleted this file. */
        const val NEVER = Long.MAX_VALUE
        const val DELETED_TEXT = "text:"
        /** A range instead of LIKE, so the index on it is used. */
        const val LATE_MS = 5 * 60_000L
        const val IN_TRASH = "(conversation_id >= 'trash:' AND conversation_id < 'trash;')"
        const val IS_ANSWERED = "EXISTS (SELECT 1 FROM messages AS answer WHERE answer.conversation_id = messages.conversation_id AND answer.is_incoming = 1 AND answer.is_system = 0 AND answer.sent_at > messages.sent_at)"
        const val QUOTED = 200
        const val TWIN_BEFORE_MS = 60_000L
        const val TWIN_AFTER_MS = 86_400_000L
        const val NOTES_HINT = "Write yourself something"
        const val UNREAD_PICTURE = "path != '' AND mime LIKE 'image/%' AND source NOT LIKE 'gmpreview:%' AND NOT $IN_TRASH AND NOT EXISTS (SELECT 1 FROM file_texts WHERE file_texts.message_id = attachments.message_id AND file_texts.position = attachments.position)"
        const val BLOCKED_CHATS = "SELECT conversation_id FROM chat_options WHERE is_blocked = 1"
        const val PRIVATE_CHATS = "SELECT conversation_id FROM chat_extras WHERE is_private = 1"
        const val SYNC_OFF_CHATS = "SELECT conversation_id FROM chat_options WHERE is_sync_off = 1"

        /** Chats with the user's options, and whether anything is still missing. Files Google doesn't have don't count. */
        /** Its file is the one that was picked here, so no other can belong to it. */
        const val HAS_ORIGINAL = "EXISTS (SELECT 1 FROM attachments WHERE message_id = messages.id AND (path LIKE 'sent-%' OR path LIKE 'tmp_%-small.jpg'))"
        /** With the user's own name for it. */
        const val CHAT_NAME = "COALESCE((SELECT NULLIF(custom_name, '') FROM chat_options WHERE chat_options.conversation_id = conversations.id), conversations.name)"
        const val CHATS = "SELECT chat.*, COALESCE(is_pinned, 0), COALESCE(is_muted, 0), COALESCE(is_sync_off, 0), " +
            "((chat.id NOT LIKE 'local:%' AND COALESCE(is_done, 0) = 0) OR COALESCE(missed_since, 0) > 0 OR chat.id IN " +
            "(SELECT messages.conversation_id FROM attachments JOIN messages ON messages.id = message_id " +
            "WHERE path = '' AND retry_at != $NEVER AND source NOT GLOB '*:')), is_blocked, draft, custom_name, is_private, spam_choice, answered_at, " +
            "(SELECT group_concat(folder, char(10)) FROM chat_folders WHERE chat_folders.conversation_id = chat.id) " +
            "FROM conversations AS chat LEFT JOIN chat_options ON chat_options.conversation_id = chat.id " +
            "LEFT JOIN history ON history.conversation_id = chat.id LEFT JOIN chat_extras ON chat_extras.conversation_id = chat.id"
    }
}

/** What one chat said on a day in an earlier year. [message] stands for all [count] of them. */
class DayMemory(val year: Int, val message: Message, val chatName: String, val count: Int, val picture: Attachment?)
