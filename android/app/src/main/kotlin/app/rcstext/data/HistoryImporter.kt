package app.rcstext.data

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.MessageTrace
import app.rcstext.utils.EventLog
import app.rcstext.utils.addressKey
import app.rcstext.utils.findMissing
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.normalizeAddress

/**
 * Copies the phone's own SMS and MMS history into [store]. Read only: nothing on the phone is changed.
 * Later runs only pick up what is new.
 */
class HistoryImporter(private val context: Context, private val store: MessageStore) {
    private val resolver: ContentResolver = context.contentResolver
    private val progress = context.getSharedPreferences("import", Context.MODE_PRIVATE)

    private class ImportPlan(val threads: MutableMap<Long, ImportThread>, val newConversations: MutableList<Conversation>)
    private class ImportThread(val conversationId: String, val isGroup: Boolean)

    fun canImport(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** True once the phone's SMS and MMS are all in [store]. */
    fun hasImported(): Boolean = progress.getLong(LAST_SMS, 0) > 0 && progress.getInt(FORMAT, 1) >= CURRENT_FORMAT

    /** Returns how many messages were added. [onProgress] gets the messages done and expected. */
    fun run(openChat: () -> String?, onProgress: (done: Int, expected: Int) -> Unit): Int {
        if (!canImport()) return 0
        rereadOnce(MERGED_BROUGHT_BACK, MERGED_WITHIN_MS)
        rereadOnce(SKIPPED_BROUGHT_BACK, SKIPPED_WITHIN_MS, withMms = true)
        val lastSms = progress.getLong(LAST_SMS, 0)
        // Older versions didn't keep attachments, so go through the MMS messages once more.
        val lastMms = if (progress.getInt(FORMAT, 1) < CURRENT_FORMAT) 0 else progress.getLong(LAST_MMS, 0)
        val newestSms = newestId(SMS)
        val newestMms = lastFinishedMms(newestId(MMS), lastMms)
        if (newestSms <= lastSms && newestMms <= lastMms) {
            progress.edit().putInt(FORMAT, CURRENT_FORMAT).apply()
            return 0
        }

        val expected = countRows(SMS, lastSms) + countRows(MMS, lastMms)
        onProgress(0, expected)
        val names = contactNames()
        val plan = planThreads(names)
        addUnlistedThreads(plan, names, lastSms, newestSms, lastMms, newestMms)
        val threads = plan.threads
        store.saveImportedConversations(plan.newConversations)
        var total = 0
        val touchedChats = HashSet<String>()
        val readIds = ArrayList<String>()
        val save = { batch: List<Message> ->
            batch.mapTo(touchedChats) { it.conversationId }
            if (lastSms > 0) batch.mapTo(readIds) { it.id }
            store.saveMessages(batch)
            store.saveSentTimes(batch.filter { it.sentEarlierAt != 0L }.map { it.id to it.sentEarlierAt })
            total += batch.size
            onProgress(total, expected)
        }
        importSms(threads, lastSms, newestSms, save)
        importMms(threads, names, lastMms, newestMms, save)
        store.saveImportedConversations(plan.newConversations) // back in case one was matched, and removed, mid-import
        store.matchImportedToLive()
        touchedChats.forEach(store::removeImportedDuplicates)
        if (lastSms > 0) store.raiseChats(touchedChats, openChat()) // not on the first import, of years of messages
        store.finishImport()
        progress.edit().putLong(LAST_SMS, newestSms).putLong(LAST_MMS, newestMms).putInt(FORMAT, CURRENT_FORMAT).apply()
        EventLog.add("imported $total messages from the phone" + if (readIds.isEmpty()) "" else ", ${store.knownIds(readIds).size} not known from Google")
        return total
    }

    /**
     * Reads the recent SMS again, a single time per [flag]. Version 0.27 took some texts that were really sent twice for
     * copies, and up to 0.27.7 messages in a chat that
     * Android leaves out of its list were skipped.
     */
    private fun rereadOnce(flag: String, withinMs: Long, withMms: Boolean = false) {
        if (progress.getBoolean(flag, false)) return
        val lastSms = progress.getLong(LAST_SMS, 0)
        val since = System.currentTimeMillis() - withinMs
        val firstRecent = resolver.query(SMS, arrayOf("_id"), "date > $since", null, "_id ASC LIMIT 1")?.use { if (it.moveToFirst()) it.getLong(0) else null }
        progress.edit().putBoolean(flag, true).apply {
            if (firstRecent != null && firstRecent <= lastSms) putLong(LAST_SMS, (firstRecent - 1).coerceAtLeast(1))
            if (withMms) resolver.query(MMS, arrayOf("_id"), "date > ${since / 1000}", null, "_id ASC LIMIT 1")?.use { if (it.moveToFirst()) it.getLong(0) else null }
                ?.takeIf { it <= progress.getLong(LAST_MMS, 0) }?.let { putLong(LAST_MMS, it - 1) }
        }.apply()
    }

    /** Compares the phone's own SMS and MMS with what is stored. Nothing is changed yet. */
    fun findMissing(since: Long): List<MessageTrace> {
        if (!canImport() || !hasImported()) return emptyList()
        val onPhone = ArrayList<MessageTrace>()
        val lastSms = progress.getLong(LAST_SMS, 0) // newer ones are on their way in already
        val lastMms = progress.getLong(LAST_MMS, 0)
        read(SMS, arrayOf("_id", "date", "type", "body"), "date > $since AND type != $BOX_DRAFT AND _id <= $lastSms") { row ->
            onPhone += MessageTrace(Message.IMPORTED_SMS_PREFIX + row.getLong(0), row.getLong(1), row.getInt(2) == BOX_INBOX, row.getString(3).orEmpty(), hasFiles = false)
        }
        val firstMms = resolver.query(MMS, arrayOf("_id"), "date > ${since / 1000}", null, "_id ASC LIMIT 1")?.use { if (it.moveToFirst()) it.getLong(0) else null }
        if (firstMms != null) {
            val contents = mmsContents(firstMms - 1, lastMms)
            read(MMS, arrayOf("_id", "date", "msg_box"), "date > ${since / 1000} AND _id <= $lastMms AND msg_box != $BOX_DRAFT AND m_type IN ($MMS_SENT, $MMS_RECEIVED)") { row ->
                val content = contents[row.getLong(0)] ?: return@read
                onPhone += MessageTrace(Message.IMPORTED_MMS_PREFIX + row.getLong(0), row.getLong(1) * 1000, row.getInt(2) == BOX_INBOX, content.text.toString().trim(), content.attachments.isNotEmpty())
            }
        }
        return findMissing(onPhone, store.tracesSince(since - DAY_MS))
    }

    /** Brings these back. Returns how many are here now: what the user deleted stays away. */
    fun recover(ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        fun numbers(prefix: String) = ids.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).toLong() }
        val sms = numbers(Message.IMPORTED_SMS_PREFIX)
        val mms = numbers(Message.IMPORTED_MMS_PREFIX)
        val names = contactNames()
        val plan = planThreads(names)
        val (smsFrom, smsTo) = (sms.minOrNull() ?: 1) - 1 to (sms.maxOrNull() ?: 0)
        val (mmsFrom, mmsTo) = (mms.minOrNull() ?: 1) - 1 to (mms.maxOrNull() ?: 0)
        addUnlistedThreads(plan, names, smsFrom, smsTo, mmsFrom, mmsTo)
        store.saveImportedConversations(plan.newConversations)
        val wanted = ids.toSet()
        val chats = HashSet<String>()
        val save = { batch: List<Message> ->
            val missing = batch.filter { it.id in wanted }
            missing.mapTo(chats) { it.conversationId }
            store.saveMessages(missing)
            store.saveSentTimes(missing.filter { it.sentEarlierAt != 0L }.map { it.id to it.sentEarlierAt })
        }
        importSms(plan.threads, smsFrom, smsTo, save)
        importMms(plan.threads, names, mmsFrom, mmsTo, save)
        store.matchImportedToLive()
        store.raiseChats(chats, null)
        store.finishImport()
        return store.knownIds(ids).size
    }

    /** Once: when older messages were really sent, for those that came in late. */
    fun fillInSentTimes() {
        if (!canImport() || progress.getBoolean(SENT_TIMES_FILLED_IN, false)) return
        val late = ArrayList<Pair<MessageTrace, Long>>()
        read(SMS, arrayOf("_id", "date", "date_sent", "body"), "type = $BOX_INBOX AND date_sent > 0 AND date - date_sent >= $LATE_MS") { row ->
            late += MessageTrace(Message.IMPORTED_SMS_PREFIX + row.getLong(0), row.getLong(1), isIncoming = true, row.getString(3).orEmpty(), hasFiles = false) to row.getLong(2)
        }
        store.fillInSentTimes(late)
        progress.edit().putBoolean(SENT_TIMES_FILLED_IN, true).apply()
        EventLog.add("older messages that came in late: ${late.size}")
    }

    /** 0 unless it was sent clearly before it got here. */
    private fun sentEarlier(receivedAt: Long, sentAt: Long, box: Int): Long = if (box == BOX_INBOX && sentAt > 0 && receivedAt - sentAt >= LATE_MS) sentAt else 0

    /** Once: reads which SIM every SMS and MMS on the phone used. */
    fun fillInSims() {
        if (!canImport() || progress.getBoolean(SIMS_FILLED_IN, false)) return
        val sims = ArrayList<MessageStore.PhoneSim>()
        read(SMS, arrayOf("_id", "date", "type", "sub_id", "body"), "sub_id > 0") { row ->
            sims += MessageStore.PhoneSim(Message.IMPORTED_SMS_PREFIX + row.getLong(0), row.getLong(1), row.getInt(2) == BOX_INBOX, row.getInt(3), row.getString(4).orEmpty())
        }
        read(MMS, arrayOf("_id", "date", "msg_box", "sub_id"), "sub_id > 0") { row ->
            sims += MessageStore.PhoneSim(Message.IMPORTED_MMS_PREFIX + row.getLong(0), row.getLong(1) * 1000, row.getInt(2) == BOX_INBOX, row.getInt(3), null)
        }
        store.fillInSims(sims)
        progress.edit().putBoolean(SIMS_FILLED_IN, true).apply()
        EventLog.add("SIMs noted for older messages: ${sims.size}")
    }

    private fun newestId(uri: Uri): Long =
        resolver.query(uri, arrayOf("_id"), null, null, "_id DESC LIMIT 1")?.use { if (it.moveToFirst()) it.getLong(0) else 0 } ?: 0

    /** Up to where MMS can be read. One that is still being downloaded is read later, along with all after it. */
    private fun lastFinishedMms(newest: Long, after: Long): Long {
        if (newest <= after) return newest
        val since = System.currentTimeMillis() / 1000 - DOWNLOAD_LIMIT_S
        val waiting = ArrayList<Long>()
        val stored = ArrayList<Long>()
        read(MMS, arrayOf("_id", "m_type"), "_id > $after AND _id <= $newest AND date > $since AND msg_box = $BOX_INBOX") { row ->
            when (row.getInt(1)) { MMS_ANNOUNCED -> waiting += row.getLong(0); MMS_RECEIVED -> stored += row.getLong(0) }
        }
        if (stored.isNotEmpty()) {
            val withContent = HashSet<Long>()
            read(MMS_PARTS, arrayOf("mid", "ct"), "mid >= ${stored.min()} AND mid <= $newest") { row -> if (row.getString(1) != "application/smil") withContent += row.getLong(0) }
            waiting += stored.filter { it !in withContent }
        }
        return waiting.minOrNull()?.let { it - 1 } ?: newest
    }

    private fun countRows(uri: Uri, after: Long): Int =
        resolver.query(uri, arrayOf("_id"), "_id > $after", null, null)?.use { it.count } ?: 0

    private fun contactNames(): Map<String, String> {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyMap()
        val names = HashMap<String, String>()
        read(Phone.CONTENT_URI, arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME)) { row ->
            val name = row.getString(1)
            if (!name.isNullOrBlank()) names.putIfAbsent(normalizeAddress(row.getString(0).orEmpty()), name)
        }
        return names
    }

    private fun planThreads(names: Map<String, String>): ImportPlan {
        val addresses = HashMap<String, String>()
        read(CANONICAL_ADDRESSES, null) { row -> addresses[row.text("_id")] = row.text("address") }

        val plan = ImportPlan(HashMap(), ArrayList())
        read(THREADS, arrayOf("_id", "date", "recipient_ids", "read")) { row ->
            val people = row.getString(2).orEmpty().split(' ').mapNotNull { addresses[it] }.filter { it.isNotBlank() }
            plan.add(row.getLong(0), people, names, row.getLong(1), isUnread = row.getInt(3) == 0)
        }
        return plan
    }

    private fun ImportPlan.add(threadId: Long, people: List<String>, names: Map<String, String>, date: Long, isUnread: Boolean) {
        if (people.isEmpty()) return
        val key = addressKey(people)
        val existing = store.liveConversationFor(key)
        val conversationId = existing?.id ?: (Conversation.IMPORTED_PREFIX + threadId)
        threads[threadId] = ImportThread(conversationId, people.size > 1)
        if (existing == null) {
            newConversations += Conversation(
                id = conversationId, name = people.joinToString(", ") { names[normalizeAddress(it)] ?: it },
                isGroup = people.size > 1, isRcs = false, isUnread = isUnread, isReadOnly = false,
                lastMessageAt = date, preview = "", addressKey = key,
            )
        }
    }

    /**
     * Android leaves some chats out of its list for every app but the default SMS app, while their messages can be read.
     * Who is in those is taken from the messages themselves.
     */
    private fun addUnlistedThreads(plan: ImportPlan, names: Map<String, String>, lastSms: Long, newestSms: Long, lastMms: Long, newestMms: Long) {
        val listed = plan.threads.keys.toSet()
        read(SMS, arrayOf("thread_id", "address", "date", "read", "type"), "_id > $lastSms AND _id <= $newestSms", "_id DESC") { row ->
            val address = row.getString(1).orEmpty()
            if (row.getLong(0) in plan.threads || address.isBlank()) return@read
            plan.add(row.getLong(0), listOf(address), names, row.getLong(2), isUnread = row.getInt(3) == 0 && row.getInt(4) == BOX_INBOX)
        }
        read(MMS, arrayOf("_id", "thread_id", "date", "read", "msg_box"), "_id > $lastMms AND _id <= $newestMms AND m_type IN ($MMS_SENT, $MMS_RECEIVED)", "_id DESC") { row ->
            if (row.getLong(1) in plan.threads) return@read
            plan.add(row.getLong(1), mmsPeople(row.getLong(0)), names, row.getLong(2) * 1000, isUnread = row.getInt(3) == 0 && row.getInt(4) == BOX_INBOX)
        }
        val added = plan.threads.keys.count { it !in listed }
        if (added > 0) EventLog.add("chats Android left out of its list: $added")
    }

    /** Sender and recipients, without the user's own numbers. */
    private fun mmsPeople(id: Long): List<String> {
        val people = ArrayList<String>()
        read(Uri.parse("content://mms/$id/addr"), arrayOf("address")) { row -> row.getString(0)?.takeIf(::looksLikeAddress)?.let(people::add) }
        return store.withoutOwn(people.distinctBy(::normalizeAddress))
    }

    private fun importSms(threads: Map<Long, ImportThread>, after: Long, upTo: Long, save: (List<Message>) -> Unit) {
        val batch = ArrayList<Message>(BATCH)
        var withoutChat = 0
        read(SMS, arrayOf("_id", "thread_id", "date", "body", "type", "sub_id", "date_sent"), "_id > $after AND _id <= $upTo") { row ->
            val thread = threads[row.getLong(1)] ?: run { withoutChat++; return@read }
            val box = row.getInt(4)
            if (box == BOX_DRAFT) return@read
            batch += message(
                id = Message.IMPORTED_SMS_PREFIX + row.getLong(0), thread = thread, sentAt = row.getLong(2),
                text = row.getString(3).orEmpty(), sender = "", box = box, simId = row.getInt(5),
            ).copy(sentEarlierAt = sentEarlier(row.getLong(2), row.getLong(6), box))
            if (batch.size >= BATCH) { save(batch); batch.clear() }
        }
        if (withoutChat > 0) EventLog.add("SMS without a chat on the phone: $withoutChat")
        if (batch.isNotEmpty()) save(batch)
    }

    private fun importMms(
        threads: Map<Long, ImportThread>, names: Map<String, String>, after: Long, upTo: Long, save: (List<Message>) -> Unit,
    ) {
        if (upTo <= after) return
        val contents = mmsContents(after, upTo)
        val batch = ArrayList<Message>(BATCH)
        val range = "_id > $after AND _id <= $upTo AND m_type IN ($MMS_SENT, $MMS_RECEIVED)"
        read(MMS, arrayOf("_id", "thread_id", "date", "msg_box", "sub_id", "date_sent"), range) { row ->
            val id = row.getLong(0)
            val thread = threads[row.getLong(1)] ?: return@read
            val box = row.getInt(3)
            if (box == BOX_DRAFT) return@read
            batch += message(
                id = Message.IMPORTED_MMS_PREFIX + id, thread = thread, sentAt = row.getLong(2) * 1000,
                text = contents[id]?.text?.toString()?.trim().orEmpty(), attachments = contents[id]?.attachments.orEmpty(),
                sender = if (thread.isGroup && box == BOX_INBOX) mmsSender(id, names) else "", box = box, simId = row.getInt(4),
            ).copy(sentEarlierAt = sentEarlier(row.getLong(2) * 1000, row.getLong(5) * 1000, box))
            if (batch.size >= BATCH) { save(batch); batch.clear() }
        }
        if (batch.isNotEmpty()) save(batch)
    }

    private class MmsContent {
        val text = StringBuilder()
        val attachments = ArrayList<Attachment>()
    }

    private fun mmsContents(after: Long, upTo: Long): Map<Long, MmsContent> {
        val contents = HashMap<Long, MmsContent>()
        read(MMS_PARTS, arrayOf("mid", "ct", "text", "_id", "name"), "mid > $after AND mid <= $upTo") { row ->
            val type = row.getString(1).orEmpty()
            if (type == "application/smil") return@read
            val content = contents.getOrPut(row.getLong(0)) { MmsContent() }
            if (type == "text/plain") content.text.appendLine(row.getString(2).orEmpty())
            else content.attachments += Attachment(
                messageId = Message.IMPORTED_MMS_PREFIX + row.getLong(0), position = content.attachments.size,
                mimeType = type, name = row.getString(4).orEmpty(), size = 0, source = Attachment.PHONE + row.getLong(3),
            )
        }
        return contents
    }

    private fun mmsSender(id: Long, names: Map<String, String>): String {
        var sender = ""
        read(Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type = $ADDRESS_FROM") { sender = it.getString(0).orEmpty() }
        return names[normalizeAddress(sender)] ?: sender
    }

    private fun message(
        id: String, thread: ImportThread, sentAt: Long, text: String, sender: String, box: Int, simId: Int,
        attachments: List<Attachment> = emptyList(),
    ) = Message(
        id = id, conversationId = thread.conversationId, sentAt = sentAt, text = text, senderName = sender,
        isIncoming = box == BOX_INBOX, isSystem = false, isRcs = false, attachments = attachments, simId = maxOf(simId, 0),
        status = when (box) {
            BOX_INBOX -> DeliveryStatus.RECEIVED
            BOX_SENT -> DeliveryStatus.SENT
            else -> DeliveryStatus.NOT_SENT
        },
    )

    private inline fun read(uri: Uri, columns: Array<String>?, where: String? = null, order: String? = null, onRow: (Cursor) -> Unit) {
        resolver.query(uri, columns, where, null, order)?.use { while (it.moveToNext()) onRow(it) }
    }

    private fun Cursor.text(column: String): String = getString(getColumnIndexOrThrow(column)).orEmpty()

    private companion object {
        val SMS: Uri = Uri.parse("content://sms")
        val MMS: Uri = Uri.parse("content://mms")
        val MMS_PARTS: Uri = Uri.parse("content://mms/part")
        val THREADS: Uri = Uri.parse("content://mms-sms/conversations?simple=true")
        val CANONICAL_ADDRESSES: Uri = Uri.parse("content://mms-sms/canonical-addresses")
        const val MERGED_BROUGHT_BACK = "merged_brought_back"
        const val MERGED_WITHIN_MS = 32 * 86_400_000L
        const val SKIPPED_WITHIN_MS = 3 * 86_400_000L
        const val SKIPPED_BROUGHT_BACK = "unlisted_brought_back"
        const val LAST_SMS = "last_sms"
        const val LAST_MMS = "last_mms"
        const val FORMAT = "format"
        const val SIMS_FILLED_IN = "sims_filled_in"
        const val SENT_TIMES_FILLED_IN = "sent_times_filled_in_2"
        const val LATE_MS = 60_000L // the same as in Textra
        const val DAY_MS = 86_400_000L
        const val CURRENT_FORMAT = 2
        const val BATCH = 2000
        const val BOX_INBOX = 1
        const val BOX_SENT = 2
        const val BOX_DRAFT = 3
        const val MMS_SENT = 128
        const val MMS_ANNOUNCED = 130
        const val DOWNLOAD_LIMIT_S = 6 * 3600L
        const val MMS_RECEIVED = 132
        const val ADDRESS_FROM = 137
    }
}
