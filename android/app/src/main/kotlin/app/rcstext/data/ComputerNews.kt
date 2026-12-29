package app.rcstext.data

import android.content.Context
import android.database.Cursor
import app.rcstext.app
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS
private const val MOST_MESSAGES = 3000
private const val ALERTED_FOR_MS = 10 * 60_000L
private const val LARGEST_FILE = 25L shl 20 // bigger ones come with the daily backup

/** A file picked on the computer. [path] is the name it gets here. */
class ComputerFile(val name: String, val mimeType: String, val size: Long, val path: String)

/** Something done on the computer that this phone has to do for real. [ageMs] is how long ago, by the computer's own clock. */
class ComputerReply(
    val id: String, val kind: String, val conversationId: String, val people: List<String>, val text: String, val replyToId: String,
    val files: List<ComputerFile>, val messageId: String, val emoji: String, val readUpTo: Long, val ageMs: Long,
) {
    val isTooOld: Boolean get() = kind != READ && ageMs > LIMIT_MS

    companion object {
        const val TEXT = "text"; const val REACT = "react"; const val READ = "read"
        private const val LIMIT_MS = 10 * 60_000L // the computer says "not sent" by then

        fun read(from: JSONObject) = from.run {
            val people = optJSONArray("people") ?: JSONArray()
            val files = optJSONArray("files") ?: JSONArray()
            ComputerReply(
                getString("id"), optString("kind", TEXT), getString("chat"), List(people.length(), people::getString), getString("text"), optString("replyTo"),
                List(files.length()) { files.getJSONObject(it).run { ComputerFile(getString("name"), getString("mime"), getLong("size"), getString("path")) } },
                optString("message"), optString("emoji"), optLong("upTo"), getLong("age"),
            )
        }
    }
}

/** What the computer said on the open line. [copy] changes when it shows another backup, which then misses the latest. */
class LineAnswer(val copy: Long, val replies: List<ComputerReply>) {
    companion object {
        fun read(text: String): LineAnswer = JSONObject(text).run {
            val list = getJSONArray("replies")
            LineAnswer(getLong("copy"), List(list.length()) { ComputerReply.read(list.getJSONObject(it)) })
        }
    }
}

/** What differs from last time. Ids that were there and are gone come separately. */
class Differences(val changed: Set<String>, val gone: Set<String>)

/** [before] and [now] say how each one looks, by id. */
fun differencesOf(before: Map<String, Int>, now: Map<String, Int>): Differences =
    Differences(now.filter { (id, look) -> before[id] != look }.keys, before.keys - now.keys)

/**
 * Keeps the computer's window up to date between backups: everything since the last backup at the start, then only what changed.
 * Locked and blocked chats, the trash and everything set to "Don't sync" stay out. Used by one thread at a time.
 * It lives on when the connection breaks, so a new one doesn't start with everything again.
 */
class ComputerNews(private val context: Context, private val store: MessageStore) {
    private var copy = 0L // which backup the computer shows, 0 when we haven't told it anything yet
    private var since = 0L
    private var chats = emptyMap<String, Int>()
    private var messages = emptyMap<String, Int>()
    private var sentAt = emptyMap<String, Long>() // of [messages]
    private var look = ""
    private var contacts = ""
    private val looks = ComputerLook(context)

    fun startOver(copy: Long) { this.copy = copy; since = 0; chats = emptyMap(); messages = emptyMap(); sentAt = emptyMap(); look = ""; contacts = "" }
    fun isAbout(copy: Long) = this.copy == copy

    internal fun send(link: ComputerLink) {
        if (copy == 0L) return
        val isFull = since == 0L
        val now = System.currentTimeMillis()
        val from = if (isFull) minOf(now - DAY_MS, context.app.settings.lastComputerBackupAt - HOUR_MS).coerceAtLeast(now - 14 * DAY_MS) else since
        val chatRows = readChats()
        val messageRows = readMessages(from)
        // With very many, only the newest: then nothing is said about the time before them.
        val start = if (messageRows.size < MOST_MESSAGES) from else messageRows.values.minOf { it.getJSONObject("message").getLong("sent_at") } + 1
        val chatLooks = chatRows.mapValues { it.value.toString().hashCode() }
        val messageLooks = messageRows.mapValues { it.value.toString().hashCode() }
        val chatNews = differencesOf(chats, chatLooks)
        // What only fell out of the window isn't gone.
        val messageNews = differencesOf(messages.filterKeys { it in messageLooks || (sentAt[it] ?: 0) >= start }, messageLooks)
        val newLook = looks.general().toString()
        val newContacts = looks.contacts().toString()
        val isSame = listOf(chatNews, messageNews).all { it.changed.isEmpty() && it.gone.isEmpty() } && newLook == look && newContacts == contacts
        if (!isFull && isSame) return
        val news = JSONObject().put("copy", copy).put("isFull", isFull).put("since", start)
            .put("chats", JSONArray(chatNews.changed.map(chatRows::getValue))).put("messages", JSONArray(messageNews.changed.map(messageRows::getValue)))
            .put("gone", JSONArray(messageNews.gone)).put("goneChats", JSONArray(chatNews.gone))
            .put("alerts", JSONArray(messageNews.changed.filter { it !in messages && deservesAlert(messageRows.getValue(it).getJSONObject("message"), now) }))
        if (newLook != look) news.put("look", JSONObject(newLook))
        if (newContacts != contacts) news.put("contacts", JSONArray(newContacts))
        val missing = JSONObject(link.post("/news", news.toString().toByteArray(), isPacked = true)).getJSONArray("missing")
        since = start; chats = chatLooks; messages = messageLooks; look = newLook; contacts = newContacts
        sentAt = messageRows.mapValues { it.value.getJSONObject("message").getLong("sent_at") }
        val ours = messageNews.changed.flatMap { id -> messageRows.getValue(id).getJSONArray("files").let { files -> List(files.length()) { files.getJSONObject(it).getString("path") } } }.toSet()
        List(missing.length(), missing::getString).filter { it in ours }.map { File(mediaFolder(context), it) }
            .filter { it.isFile && it.length() <= LARGEST_FILE }.forEach { link.put("/media?name=${inPath(it.name)}", it) }
    }

    private fun deservesAlert(message: JSONObject, now: Long): Boolean =
        message.getLong("is_incoming") == 1L && message.getLong("is_system") == 0L && message.getLong("sent_at") > now - ALERTED_FOR_MS &&
            context.app.repository.deservesComputerAlert(message.getString("conversation_id"), message.getString("sender_name"), message.getString("text"))

    private fun readChats(): Map<String, JSONObject> {
        val db = store.readableDatabase
        fun byChat(table: String) = db.rawQuery("SELECT * FROM $table", null).use { rows -> rows.readRows().associateBy { it.getString("conversation_id") } }
        val options = byChat("chat_options").onEach { (_, row) -> row.remove("draft") }
        val extras = byChat("chat_extras")
        return db.rawQuery("SELECT * FROM conversations WHERE NOT (id >= 'trash:' AND id < 'trash;') AND id NOT IN (${MessageStore.SYNC_OFF_CHATS})", null).use { it.readRows() }
            
            .associate { chat ->
                val id = chat.getString("id")
                val name = options[id]?.optString("custom_name").orEmpty().ifEmpty { chat.getString("name") }
                id to JSONObject().put("chat", chat).putOpt("options", options[id]).putOpt("extras", extras[id])
                    .put("look", looks.of(id, name, chat.getString("address_key").takeIf { chat.getLong("is_group") == 0L }.orEmpty()))
            }
    }

    private fun readMessages(from: Long): Map<String, JSONObject> {
        val db = store.readableDatabase
        val which = "SELECT id FROM messages WHERE sent_at >= $from AND NOT ${MessageStore.IN_TRASH} AND conversation_id NOT IN (${MessageStore.SYNC_OFF_CHATS}) " +
            "AND conversation_id NOT IN (${MessageStore.PRIVATE_CHATS}) AND conversation_id NOT IN (${MessageStore.BLOCKED_CHATS}) " +
            "AND id NOT IN (SELECT id FROM sync_off_messages) ORDER BY sent_at DESC LIMIT $MOST_MESSAGES"
        val files = db.rawQuery("SELECT * FROM attachments WHERE message_id IN ($which) ORDER BY position", null).use { it.readRows() }
            .onEach { file -> listOf("failures", "retry_at").forEach(file::remove) } // these change while a file is loading, and say nothing to the computer
            .groupBy { it.getString("message_id") }
        val replies = db.rawQuery("SELECT id, reply_to FROM replies WHERE id IN ($which)", null).use { rows -> rows.readRows().associate { it.getString("id") to it.getString("reply_to") } }
        return db.rawQuery("SELECT * FROM messages WHERE id IN ($which)", null).use { it.readRows() }.associate { message ->
            message.getString("id").let { id -> id to JSONObject().put("message", message).put("files", JSONArray(files[id].orEmpty())).put("replyTo", replies[id].orEmpty()) }
        }
    }
}

private fun Cursor.readRows(): List<JSONObject> = List(count) { index ->
    moveToPosition(index)
    JSONObject().also { row -> for (column in 0 until columnCount) row.put(getColumnName(column), if (getType(column) == Cursor.FIELD_TYPE_INTEGER) getLong(column) else getString(column).orEmpty()) }
}
