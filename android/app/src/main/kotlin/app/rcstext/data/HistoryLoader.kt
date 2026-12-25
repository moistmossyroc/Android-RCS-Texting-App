package app.rcstext.data

import android.os.SystemClock
import app.rcstext.bridge.BridgeEvent
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.bridge.PageCursor
import app.rcstext.bridge.PageKind
import app.rcstext.model.SyncProgress
import app.rcstext.utils.EventLog
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Gets messages we don't have yet from Google Messages, one page at a time. First anything missed while the app was
 * closed, then, once, the complete RCS history. Progress is stored after every page, so it can stop at any moment.
 * Runs on [worker] only.
 */
class HistoryLoader(
    private val store: MessageStore,
    private val worker: ScheduledExecutorService,
    private val send: (String) -> Unit,
    private val canTalk: () -> Boolean,
    private val phoneHistoryIsImported: () -> Boolean,
    private val onFinished: (note: String) -> Unit,
) {
    private class Request(val conversationId: String, val kind: PageKind)

    /** Chats with a gap, and where to continue in each. The gaps themselves are remembered by [store]. */
    private val missed = LinkedHashMap<String, PageCursor?>()
    private val history = ArrayDeque<String>()
    private var current: Request? = null
    private var failuresInARow = 0
    private var generation = 0
    private var pages = 0
    private var startedAt = 0L

    @Volatile var progress: SyncProgress? = null
        private set
    val isBusy: Boolean get() = current != null

    fun start() {
        if (current != null) return
        failuresInARow = 0
        pages = 0
        startedAt = SystemClock.elapsedRealtime()
        missed.clear()
        store.chatsWithMissedMessages().associateWithTo(missed) { null }
        if (missed.isNotEmpty()) EventLog.add("catching up on ${missed.size} chats")
        history.clear()
        history += store.chatsWithoutFullHistory()
        if (history.isNotEmpty()) EventLog.add("full history: ${history.size} chats to go")
        updateProgress()
        requestNext()
    }

    /** Sync was turned back on for these chats. */
    fun resume(conversationIds: Collection<String>) {
        if (current == null) return start()
        history += conversationIds.filter { it !in history }
    }

    fun stop() {
        generation++
        current = null
        progress = null
    }

    fun onPage(page: BridgeEvent.Messages) {
        val request = current?.takeIf { it.conversationId == page.conversationId && it.kind == page.kind } ?: return
        failuresInARow = 0
        if (++pages % LOG_EVERY == 0 || pages <= 5) {
            EventLog.add(
                "history: page $pages after ${SystemClock.elapsedRealtime() - startedAt} ms, ${page.messages.size} messages, " +
                    "${page.messages.sumOf { it.attachments.size }} files, ${history.size} chats to go, ${progress?.percent}%",
            )
        }
        if (request.kind == PageKind.CATCH_UP) saveMissed(page) else saveHistory(page)
        scheduleNext()
    }

    fun onFailed(failed: BridgeEvent.MessagesFailed) {
        val request = current?.takeIf { it.conversationId == failed.conversationId && it.kind == failed.kind } ?: return
        if (request.kind == PageKind.CATCH_UP) missed.remove(request.conversationId)
        else { store.countHistoryFailure(request.conversationId); history.removeFirstOrNull() }
        if (++failuresInARow >= MAX_FAILURES) {
            EventLog.add("loading history paused after $MAX_FAILURES failures")
            stop()
            return onFinished("Loading history paused. It continues next time you open the app.")
        }
        scheduleNext()
    }

    /** Keeps going back until it reaches the newest message we had before the gap. */
    private fun saveMissed(page: BridgeEvent.Messages) {
        val id = page.conversationId
        store.saveMessages(page.messages)
        store.removeImportedDuplicates(id)
        val oldest = page.messages.minOfOrNull { it.sentAt } ?: 0
        if (oldest <= store.missedSince(id) || page.next == null || page.next == missed[id]) {
            missed.remove(id)
            store.setMissedSince(id, 0)
        } else {
            missed[id] = page.next
        }
    }

    private fun saveHistory(page: BridgeEvent.Messages) {
        // SMS and MMS were already copied from the phone itself, which is faster and complete.
        val wanted = if (phoneHistoryIsImported()) {
            val known = store.knownIds(page.messages.map { it.id })
            page.messages.filter { it.isRcs || it.isSystem || it.id in known }
        } else {
            page.messages
        }
        store.saveMessages(wanted)
        store.removeImportedDuplicates(page.conversationId)
        val previous = store.historyCursor(page.conversationId)
        val isDone = page.next == null || page.messages.isEmpty() || page.next == previous
        store.setHistoryCursor(page.conversationId, page.next, isDone)
        if (isDone) history.removeFirstOrNull()
    }

    private fun scheduleNext() {
        if (pages % PROGRESS_EVERY == 0 || history.isEmpty()) updateProgress()
        val scheduledFor = generation
        worker.schedule({ if (scheduledFor == generation) EventLog.catching("loading history") { requestNext() } }, PAUSE_MS, TimeUnit.MILLISECONDS)
    }

    private fun requestNext() {
        if (!canTalk()) return stop()
        // Sync can be turned off for a chat that is already waiting here.
        missed.keys.removeAll(store::isSyncOff)
        while (history.firstOrNull()?.let(store::isSyncOff) == true) history.removeFirst()
        val missedChat = missed.entries.firstOrNull()
        val historyChat = history.firstOrNull()
        when {
            missedChat != null -> request(missedChat.key, PageKind.CATCH_UP, missedChat.value)
            historyChat != null -> request(historyChat, PageKind.HISTORY, store.historyCursor(historyChat))
            else -> {
                val hadHistory = progress != null
                stop()
                if (hadHistory) EventLog.add("full history saved")
                onFinished(if (hadHistory) "Done: your full RCS history is saved on this phone" else "")
            }
        }
    }

    private fun request(conversationId: String, kind: PageKind, cursor: PageCursor?) {
        current = Request(conversationId, kind)
        send(BridgeProtocol.loadMessages(conversationId, kind, cursor))
    }

    private fun updateProgress() {
        progress = if (history.isEmpty()) progress?.takeIf { missed.isNotEmpty() || current != null }
        else store.historyProgress().let { (done, total) -> SyncProgress("Saving full RCS history", done, total) }
    }

    private companion object {
        const val MAX_FAILURES = 3
        const val PAUSE_MS = 50L
        const val LOG_EVERY = 50
        const val PROGRESS_EVERY = 5
    }
}
