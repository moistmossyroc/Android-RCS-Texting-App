package app.rcstext.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.SmsMessage
import app.rcstext.bridge.BridgeEvent
import app.rcstext.bridge.BridgeProcess
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.bridge.PageCursor
import app.rcstext.bridge.PageKind
import app.rcstext.app
import app.rcstext.model.Attachment
import app.rcstext.model.ConnectionState
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.GoogleRcsSettings
import app.rcstext.model.Message
import app.rcstext.model.MessageTrace
import app.rcstext.model.PickedMessage
import app.rcstext.model.SyncProgress
import app.rcstext.notify.DeliveryCheckReceiver
import app.rcstext.notify.MessageNotifier
import app.rcstext.notify.ReminderReceiver
import app.rcstext.utils.showSamePicture
import app.rcstext.utils.withQuote
import app.rcstext.utils.FileCopies
import app.rcstext.utils.findCopies
import app.rcstext.notify.ScheduledSendReceiver
import app.rcstext.notify.playSentSound
import app.rcstext.model.SimChoice
import app.rcstext.utils.chooseSim
import app.rcstext.utils.EventLog
import app.rcstext.utils.addressKey
import app.rcstext.utils.deservesNotification
import app.rcstext.utils.isRecent
import app.rcstext.utils.clearGoogleSignIn
import app.rcstext.utils.smsTexts
import app.rcstext.utils.textForReaction
import app.rcstext.utils.wifiAddress
import java.io.File
import java.util.UUID
import app.rcstext.ui.UnknownAlerts
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import app.rcstext.notify.ChatsWidget
import app.rcstext.notify.GoogleMessagesListener
import app.rcstext.model.SearchFilter
import app.rcstext.model.SearchHit
import app.rcstext.utils.BridgeProblem
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.provider.Telephony
import app.rcstext.utils.LooseSearch
import app.rcstext.utils.MmsPart
import app.rcstext.utils.RcsDownPlan
import app.rcstext.utils.RCS_PATIENCE_MS
import app.rcstext.utils.SMS_PATIENCE_MS
import app.rcstext.utils.SendFacts
import app.rcstext.utils.SendRoute
import app.rcstext.utils.SendWay
import app.rcstext.utils.SpamChoice
import app.rcstext.utils.isOffline
import app.rcstext.utils.chooseRoute
import app.rcstext.utils.mmsPartName
import app.rcstext.utils.normalizeAddress
import app.rcstext.utils.stopsRcs
import app.rcstext.utils.SyncHealth
import app.rcstext.utils.SyncLine
import app.rcstext.utils.looksLikeAddress
import java.util.concurrent.atomic.AtomicInteger
import app.rcstext.utils.findCode
import app.rcstext.utils.syncLine
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class ConnectionStatus(
    val state: ConnectionState = ConnectionState.IDLE,
    val error: String = "",
    val pairingCode: BridgeEvent.PairingCode? = null,
    val pairingEmoji: String = "",
)

private const val CODE_KEPT_MS = 86_400_000L

/** How long deleted messages can be brought back. */
const val TRASH_DAYS = 30

/** The one place screens and notifications go for data. The bridge and database run on a single worker thread. */
class MessageRepository(private val context: Context, private val notifier: MessageNotifier) {
    /** Called on the main thread whenever stored data or the connection changes. */
    fun interface Listener { fun onDataChanged() }

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val mainThread = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val store = MessageStore(context)
    private val bridge = BridgeProcess(context, worker, ::handleEvent, ::handleBridgeStopped)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rcstext:sync").apply { setReferenceCounted(false) }

    val sims = SimCards(context, ::notifyListeners)
    private val googleChatSims = HashMap<String, String>() // only used on the worker

    private val importer = HistoryImporter(context, store)
    private val importThread = Executors.newSingleThreadExecutor()
    private val syncProgress = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val olderPages = HashMap<String, PageCursor>()

    @Volatile private var importProgress: SyncProgress? = null
    @Volatile private var matchProgress: SyncProgress? = null
    private val history = HistoryLoader(
        store, worker, bridge::send, ::canTalk, phoneHistoryIsImported = importer::hasImported, onFinished = ::onHistoryFinished,
    )
    private val media = MediaSaver(context, store, worker, bridge::send, ::canTalk, ::notifyListeners, ::autoSave)
    private val waitingReactions = ArrayList<String>()
    private val readToReport = LinkedHashSet<String>()
    /** Read here while read receipts are off, so Google still counts them as unread. Chat id to the time of the newest message seen. */
    private val privatelyRead = context.getSharedPreferences("privately_read", Context.MODE_PRIVATE)
    private val typingUntil = ConcurrentHashMap<String, Long>()
    private val sendingFolder = File(context.cacheDir, "sending")
    @Volatile var googleRcs: GoogleRcsSettings? = null
        private set
    private var scheduledTimer: ScheduledFuture<*>? = null
    private class NewChat(val numbers: List<String>, val onReady: (String?) -> Unit) { var isRequested = false }
    private class HiddenAlert(val postedAt: Long, val onShown: () -> Unit)
    private val hiddenAlerts = ArrayList<HiddenAlert>() // only used on the worker
    private val phone = PhoneSender(context)
    private val waitingSince = HashMap<String, Long>() // these four are only used on the worker
    private val askedAbout = HashSet<String>()
    private val copiedAsSms = HashSet<String>()
    private val unanswered = HashSet<String>()
    private val newChats = HashMap<String, NewChat>()
    private val notifyPending = AtomicBoolean()
    @Volatile private var hiddenSince = 0L
    @Volatile private var lastNotifiedAt = 0L

    /** What is still being worked on, or null when nothing is. */
    val progress: SyncProgress? get() = importProgress ?: matchProgress ?: history.progress ?: media.progress

    /** Shown until the screen is left, so it is clear when a long job has ended. */
    @Volatile var finishedNote = ""
        private set

    private var idleShutdown: ScheduledFuture<*>? = null
    private var wokenAt = 0L
    @Volatile private var chatsLoaded = false
    @Volatile private var lastLiveAt = 0L
    @Volatile private var visibleScreens = 0
    @Volatile var openConversationId: String? = null
        private set
    @Volatile var connection = ConnectionStatus()
        private set

    val isPaired: Boolean get() = bridge.isPaired

    private val health = BridgeHealth(context, worker, ::canTalk, { bridge.isPaired }, ::restartBridge) { problem ->
        notifier.showBridgeProblem(problem)
        if (problem?.stopsRcs == true) sendByPhoneWhereNeeded()
        notifyListeners()
    }
    val bridgeProblem: BridgeProblem? get() = health.problem
    val hasVisibleScreen: Boolean get() = visibleScreens > 0

    private fun connect() {
        health.onConnecting()
        bridge.send(BridgeProtocol.connect())
    }

    private fun restartBridge() {
        bridge.stop()
        failUnanswered()
        chatsLoaded = false
        history.stop()
        media.stopDownloads()
        wakeLock.acquire(WAKE_LIMIT_MS)
        bridge.send(BridgeProtocol.connect())
        scheduleIdleShutdown()
    }

    /** The user asked for another try. */
    fun reconnect() = worker.execute { if (bridge.isPaired) { health.onConnecting(); restartBridge() } }
    fun checkHealth() = worker.execute(health::check)

    private val searchThread = Executors.newSingleThreadExecutor()
    private val searchNumber = AtomicInteger()

    /** Exact matches at once, then everything that comes close, best first. Only the latest search is answered. */
    fun search(text: String, filter: SearchFilter, deliver: (chats: List<Conversation>, messages: List<SearchHit>) -> Unit) {
        val number = searchNumber.incrementAndGet()
        fun isOutdated() = searchNumber.get() != number
        searchThread.execute {
            if (isOutdated()) return@execute
            if (text.isEmpty()) {
                val newest = store.withFiles(store.newestFor(filter, MAX_FOUND_MESSAGES), filter.kind)
                return@execute mainThread.post { if (!isOutdated()) deliver(emptyList(), newest) }.let {}
            }
            val search = LooseSearch(text)
            val digits = text.filter { it.isDigit() }.takeIf { it.length >= 3 && looksLikeAddress(text) }
            val chats = if (filter.chatId != null || filter.isNarrowed) emptyList() else store.conversations().mapNotNull { chat ->
                val score = search.match(chat.name)?.score ?: if (digits != null && digits in chat.addressKey) 100 else return@mapNotNull null
                chat to score
            }.sortedByDescending { it.second }.map { it.first }.take(MAX_FOUND_CHATS)
            fun show(found: List<SearchHit>) {
                val messages = store.withFiles(found, filter.kind)
                mainThread.post { if (!isOutdated()) deliver(chats, messages) }
            }
            show(store.search(text, MAX_FOUND_MESSAGES, filter))
            val messages = store.searchLoosely(text, MAX_FOUND_MESSAGES, filter, ::isOutdated) ?: return@execute
            val inFiles = store.searchFiles(text, MAX_FOUND_MESSAGES, filter)
            show((messages + inFiles).sortedWith(compareByDescending<SearchHit> { it.match.score }.thenByDescending { it.message.sentAt }))
        }
    }

    val syncLine: SyncLine get() = bridgeProblem?.let { SyncLine(SyncHealth.PROBLEM, it.title) } ?: syncLine(connection.state, isPaired, canTalk(), syncProgress.getLong(LAST_SYNCED, 0), System.currentTimeMillis())

    /** Google's notice about a paired device belongs to us only around the time we connected. */
    val wasJustConnected: Boolean get() = connection.state !in NOT_CONNECTED || lastLiveAt != 0L && SystemClock.elapsedRealtime() - lastLiveAt < NOTICE_WINDOW_MS

    private fun noteSynced() = syncProgress.edit().putLong(LAST_SYNCED, System.currentTimeMillis()).apply()

    fun addListener(listener: Listener) { listeners += listener }
    fun removeListener(listener: Listener) { listeners -= listener }

    /** Runs [query] off the main thread and hands the result back on it. */
    fun <T> load(query: (MessageStore) -> T, deliver: (T) -> Unit) = worker.execute {
        val result = query(store)
        mainThread.post { deliver(result) }
    }

    fun onScreenShown(conversationId: String?) {
        visibleScreens++
        openConversationId = conversationId
        sendBlocked()
        worker.execute {
            idleShutdown?.cancel(false)
            // Read is read, also while Google can't be told yet. When it can, its answer to loading the chat does it.
            if (conversationId != null && !canTalk() && store.conversation(conversationId)?.isUnread == true) markRead(listOf(conversationId))
            when {
                !bridge.isPaired -> Unit
                conversationId != null && Conversation.isOnGoogle(conversationId) && canTalk() -> bridge.send(BridgeProtocol.loadMessages(conversationId))
                else -> connect() // the open chat is loaded once this has synced
            }
        }
    }

    /** Android shows the next screen before it hides the last one, so only clear the chat if it is still this one. */
    fun onScreenHidden(conversationId: String?) {
        visibleScreens--
        if (visibleScreens == 0) { finishedNote = ""; hiddenSince = SystemClock.elapsedRealtime() }
        if (openConversationId == conversationId) openConversationId = null
        worker.execute(::scheduleIdleShutdown)
    }

    /** Google Messages posted a notification while we may be asleep. */
    fun onWakeUp() = worker.execute {
        if (!bridge.isPaired) return@execute
        wakeLock.acquire(WAKE_LIMIT_MS)
        wokenAt = SystemClock.elapsedRealtime()
        connect()
        scheduleIdleShutdown()
    }

    /** Copies new messages from the phone's own SMS/MMS history. Does nothing without permission. */
    fun importHistory() = importThread.execute {
        if (!importer.canImport()) return@execute
        runCatching {
            importer.run({ openConversationId }) { done, expected ->
                if (expected < NOTEWORTHY_IMPORT) return@run
                importProgress = SyncProgress("Importing messages", done, expected)
                notifyListeners()
            }.also { importer.fillInSims(); importer.fillInSentTimes() }
        }.onSuccess { added -> if (added >= NOTEWORTHY_IMPORT) finishedNote = "Done: %,d messages imported".format(added) }
            .onFailure {
                EventLog.add("import failed: ${it.javaClass.simpleName}")
                finishedNote = "The import stopped early. It continues next time you open the app."
            }
        importProgress = null
        worker.execute { media.start(); showFoundAlerts() }
        notifyListeners()
    }

    init {
        store.simIdFor = { googleId -> sims.findGoogle(googleId)?.id ?: 0 }
        worker.execute(::removeOldDoubles)
        worker.execute(::joinSplitChats)
        worker.execute(::joinSplitPhotos)
        worker.execute { EventLog.catching("checking forgotten sends") { store.failForgottenByPhone(System.currentTimeMillis() - FORGOTTEN_MS) } }
        worker.execute { EventLog.catching("removing doubles") { store.removeDoublePlaceholders(onReplaced = ::deleteFiles).let { if (it > 0) EventLog.add("messages shown twice, fixed: $it") } } }
        worker.execute { if (syncProgress.contains(LAST_SYNCED) || syncProgress.contains(ALL_CHATS_LOADED)) health.wasWorking() }
        worker.execute { EventLog.catching("setting the reminder alarm", ::waitForNextReminder) }
        emptyOldTrash()
        sendDue()
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = worker.execute { if (store.queuedMessages().isNotEmpty()) startSending() }
        })
    }

    /** Once: up to 0.28 a text that ended in a space was kept twice, as Google's and as the phone's own. */
    private fun removeOldDoubles() {
        if (syncProgress.getBoolean(SPACES_CHECKED, false)) return
        EventLog.catching("removing old doubles") {
            EventLog.add("old doubles removed: ${store.removeAllImportedDuplicates()}")
            syncProgress.edit().putBoolean(SPACES_CHECKED, true).apply()
        }
    }

    /** Once: until 0.35 a sent RCS photo with a caption was shown twice, large on the caption and as Google's small copy. */
    private fun joinSplitPhotos() {
        if (syncProgress.getBoolean(PHOTOS_CHECKED, false)) return
        EventLog.catching("joining split photos") {
            val pairs = store.splitPhotos()
            val same = pairs.filter { (own, copy) -> showSamePicture(File(mediaFolder(context), own.path), File(mediaFolder(context), copy.path)) }
            same.forEach { (own, copy) -> store.joinSplitPhoto(own, copy); deleteFiles(listOf(copy.path)) }
            EventLog.add("sent photos shown twice: ${pairs.size} looked at, ${same.size} were the same and are joined")
            syncProgress.edit().putBoolean(PHOTOS_CHECKED, true).apply()
        }
    }

    private fun joinSplitChats() {
        runCatching { store.joinSplitChats() }.onFailure { EventLog.add("joining chats failed: ${it.javaClass.simpleName}") }
        EventLog.add(store.describeDuplicates())
        EventLog.catching("looking for lookalikes") { EventLog.add(store.describeLookalikes()) }
        store.describeSameNamePairs().forEach(EventLog::add)
        notifyListeners()
    }

    fun canImportHistory(): Boolean = importer.canImport()

    /** Asks Google Messages for the page before the oldest one we have loaded. */
    fun loadOlderMessages(conversationId: String) = worker.execute {
        val cursor = olderPages.remove(conversationId) ?: return@execute // also stops the same page being asked for twice
        if (canTalk()) bridge.send(BridgeProtocol.loadMessages(conversationId, PageKind.OLDER, cursor))
        else olderPages[conversationId] = cursor
    }

    fun pair() = worker.execute {
        wakeLock.acquire(PAIRING_LIMIT_MS)
        bridge.send(BridgeProtocol.pair(wifiAddress(context)))
    }

    /** Pairs through the Google Account, using the sign-in from GoogleSignInActivity. */
    fun pairWithGoogle(cookies: Map<String, String>, token: String) = worker.execute {
        wakeLock.acquire(PAIRING_LIMIT_MS)
        bridge.send(BridgeProtocol.pairWithGoogle(cookies, token))
    }

    /** What the phone has and this app doesn't, since [since]. Hands over null when that can't be told. */
    fun findMissing(since: Long, onFound: (List<MessageTrace>?) -> Unit) = importThread.execute {
        val missing = runCatching { importer.findMissing(since) }.onFailure { EventLog.addError("looking for missing messages", it) }.getOrNull()
        mainThread.post { onFound(missing) }
    }

    fun recover(missing: List<MessageTrace>, onDone: (count: Int) -> Unit) = importThread.execute {
        val count = runCatching { importer.recover(missing.map { it.id }) }.onFailure { EventLog.addError("bringing messages back", it) }.getOrDefault(0)
        noteCheck(found = count, isSure = true)
        worker.execute(media::start)
        notifyListeners()
        mainThread.post { onDone(count) }
    }

    /** Once a day. A large number is more likely to be a mistake of ours, so then the user decides. */
    fun checkForMissing() {
        if (System.currentTimeMillis() - syncProgress.getLong(LAST_CHECK, 0) < CHECK_EVERY_MS) return
        findMissing(System.currentTimeMillis() - CHECKED_MS) { missing ->
            EventLog.add("daily check: ${missing?.size ?: "failed"} missing, ${missing?.count { it.id.startsWith(Message.IMPORTED_MMS_PREFIX) }} MMS, ${missing?.count { it.isIncoming }} received, ${missing?.count { it.hasFiles }} with files")
            when {
                missing == null -> Unit
                missing.size in 1..MOST_WITHOUT_ASKING -> recover(missing) {}
                else -> noteCheck(missing.size, isSure = missing.isEmpty())
            }
        }
    }

    fun noteCheck(found: Int, isSure: Boolean) = syncProgress.edit().putLong(LAST_CHECK, System.currentTimeMillis()).putInt(CHECK_FOUND, if (isSure) found else -found).apply()

    /** When it last ran, and how many it brought back. Below 0: that many may be missing. */
    val lastCheck: Pair<Long, Int> get() = syncProgress.getLong(LAST_CHECK, 0) to syncProgress.getInt(CHECK_FOUND, 0)

    // ---- cleaning up

    /** Reads files of the same size to tell whether they are the same, so it can take a while. */
    fun findCopies(onFound: (List<FileCopies>) -> Unit) = importThread.execute {
        val found = runCatching {
            val settled = store.settledFiles()
            findCopies(mediaFolder(context).listFiles().orEmpty().filter { it.name in settled })
        }.onFailure { EventLog.addError("looking for copies", it) }.getOrDefault(emptyList())
        mainThread.post { onFound(found) }
    }

    /** Every message keeps its picture. It is only stored once from then on. */
    fun mergeCopies(copies: List<FileCopies>, onDone: () -> Unit) = change {
        val settled = store.settledFiles() // one of them may have been picked for sending meanwhile
        copies.filter { it.kept in settled }.forEach { group ->
            val extra = group.extra.filter { it in settled }
            store.useSameFile(group.kept, extra)
            deleteFiles(extra)
        }
        EventLog.add("copies of files merged: ${copies.sumOf { it.extra.size }}")
        mainThread.post(onDone)
    }

    // ---- the trash and reminders

    fun restore(batch: Long, onDone: () -> Unit) = change { store.restore(batch); waitForNextReminder(); media.start(); mainThread.post(onDone) }
    fun throwOut(batches: List<Long>, onDone: () -> Unit) = change { deleteFiles(store.throwOut(batches)); mainThread.post(onDone) }
    fun emptyOldTrash() = worker.execute {
        val old = store.trashOlderThan(System.currentTimeMillis() - TRASH_KEPT_MS)
        if (old.isNotEmpty()) EventLog.catching("emptying the trash") { deleteFiles(store.throwOut(old)); EventLog.add("thrown out of the trash: ${old.size}") }
    }

    /** [time] 0 takes the reminder away. */
    fun remind(messageId: String, time: Long, onlyUnanswered: Boolean? = null) = change { store.setReminder(messageId, time, onlyUnanswered); waitForNextReminder() }

    private fun waitForNextReminder() = ReminderReceiver.setAlarm(context, store.reminders().firstOrNull()?.message?.remindAt)

    fun showDueReminders() = change {
        store.dropAnsweredReminders()
        store.reminders(upTo = System.currentTimeMillis()).forEach { due ->
            notifier.showReminder(due)
            store.setReminder(due.message.id, 0)
        }
        waitForNextReminder()
    }

    // ---- RCS that doesn't arrive

    /** Wakes up again once a message that just left should have been delivered. */
    private fun watchDelivery(message: Message?) {
        val patience = context.app.settings.slowRcsMinutes * 60_000L
        if (patience == 0L || message?.isRcs != true || store.conversation(message.conversationId)?.isGroup != false) return
        DeliveryCheckReceiver.setAlarm(context, System.currentTimeMillis() + patience)
    }

    /** What is stored may be old, so the chats are loaded again first. Nothing is sent by itself. */
    fun checkDelivery(onDone: () -> Unit) = worker.execute {
        val isWatched = bridge.isPaired && slowRcs().isNotEmpty()
        worker.schedule(onDone, 9, TimeUnit.SECONDS) // Android allows a receiver no more. The wake lock carries on.
        if (!isWatched) return@execute
        onWakeUp()
        worker.schedule({ if (canTalk()) slowRcs().map { it.conversationId }.distinct().forEach { bridge.send(BridgeProtocol.loadMessages(it)) } }, 12, TimeUnit.SECONDS)
        worker.schedule({
            if (!canTalk()) return@schedule // the banner about the connection tells more than this could
            slowRcs().groupBy { it.conversationId }.forEach { (chat, messages) ->
                askedAbout += messages.map { it.id }
                if (openConversationId != chat) notifier.showUndelivered(messages.last(), phone.canSend())
            }
        }, 24, TimeUnit.SECONDS)
    }

    private fun slowRcs(): List<Message> {
        val now = System.currentTimeMillis()
        val patience = context.app.settings.slowRcsMinutes * 60_000L
        return if (patience == 0L) emptyList() else store.undelivered(now - SLOW_RCS_LIMIT_MS, now - patience + 5_000).filter { it.id !in askedAbout }
    }

    /** The RCS one can't be called back, so it may still arrive as well. The user knows. */
    fun sendCopyAsSms(messageId: String) = worker.execute {
        val original = store.message(messageId)?.takeIf { it.isUndeliveredRcs && copiedAsSms.add(it.id) } ?: return@execute
        val id = Message.UNSENT_PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)
        val copy = quoted(original).copy(
            id = id, localId = "", isRcs = false, sentAt = System.currentTimeMillis(), status = DeliveryStatus.QUEUED, reactions = emptyList(),
            attachments = original.attachments.filter { it.path.isNotEmpty() }.take(1).map { it.copy(messageId = id, position = 0) },
        )
        store.saveMessages(listOf(copy))
        sendByPhone(copy)
    }

    /** Slow. Not for the main thread. */
    fun writeBackup(target: Uri, onProgress: (Int, Int) -> Unit): Boolean = writeBackup(context, store, target, onProgress)
    fun readBackup(source: Uri, onProgress: (Int) -> Unit): RestoreResult? = readBackup(context, store, source, onProgress).also { notifyListeners() }
    fun writeToFolder(folder: Uri, shouldStop: () -> Boolean, onProgress: (Int, Int) -> Unit): FolderBackupResult = writeToFolder(context, store, folder, shouldStop, onProgress)
    fun readFromFolder(folder: Uri, onProgress: (Int) -> Unit): RestoreResult? = readFromFolder(context, store, folder, onProgress).also { notifyListeners() }

    fun writeToComputer(computer: HomeComputer, shouldStop: () -> Boolean, onProgress: (Int, Int) -> Unit): ComputerResult = writeToComputer(context, store, computer, shouldStop, onProgress)
    fun readFromComputer(computer: HomeComputer, onProgress: (Int) -> Unit): RestoreResult? = readFromComputer(context, store, computer, onProgress).also { notifyListeners() }

    val pictures by lazy { PictureReader(context, store) }
    /** The latest pictures, so they can be found right after they came in. The rest is read while charging. */
    fun readNewPictures() { if (context.app.settings.readsPictures) importThread.execute { pictures.readSome(NEW_PICTURES) } }
    fun saveSpokenText(attachment: Attachment, text: String) = change { store.saveFileText(attachment, text) }

    fun saveNow(attachment: Attachment) = worker.execute { media.saveNow(attachment) }

    /** Hides at once and deletes a few seconds later. The result takes it back. If the app dies in between, nothing is lost. */
    private fun deleteSoon(hide: (Boolean) -> Unit, delete: () -> Unit): () -> Unit {
        val isDecided = AtomicBoolean()
        change { hide(true) }
        worker.schedule({ if (isDecided.compareAndSet(false, true)) change { delete(); hide(false) } }, UNDO_MS, TimeUnit.MILLISECONDS)
        return { if (isDecided.compareAndSet(false, true)) change { hide(false) } }
    }

    /** To the trash, with their files. Google Messages keeps its own copies. */
    fun delete(picked: Collection<PickedMessage>): () -> Unit {
        val (whole, partly) = picked.partition { it.isWhole }
        val all = whole.flatMap { it.message.reactionTexts + it.message }
        val ids = all.map { it.id }.toSet()
        val parts = partly.flatMap { it.parts }.toSet()
        return deleteSoon({ isHidden ->
            store.hiddenMessages = if (isHidden) store.hiddenMessages + ids else store.hiddenMessages - ids
            store.hiddenParts = if (isHidden) store.hiddenParts + parts else store.hiddenParts - parts
        }) {
            store.moveToTrash(all, partly.flatMap { one -> one.parts.map { one.message to it } }, System.currentTimeMillis())
            if (picked.any { it.message.conversationId == Conversation.NOTES_ID }) store.refreshNotes()
        }
    }

    fun deleteChats(ids: Collection<String>): () -> Unit {
        val now = System.currentTimeMillis()
        return deleteSoon({ store.hiddenChats = if (it) store.hiddenChats + ids else store.hiddenChats - ids.toSet() }) {
            store.deleteChats(ids, now)
            notifier.bubbles.forget(ids.toList())
        }
    }

    /** Decides what is spam, what only sends codes, and who waits for an answer. Off the main thread only. */
    val sorter by lazy { ChatSorter(store, context.app.contacts, context.app.settings) }
    private fun isQuiet(chat: Conversation?, message: Message) = chat?.isSilent == true || sorter.isSpamAlert(chat, message.senderName, message.text)

    fun isPrivate(conversationId: String): Boolean = store.isPrivate(conversationId)
    fun setPrivate(ids: Collection<String>, isPrivate: Boolean) = change {
        store.setPrivate(ids, isPrivate)
        if (isPrivate) ids.mapNotNull(store::conversation).forEach { notifier.dismiss(it, evenIfFloating = true) } // the open alert still shows the text
    }
    fun setSpamChoice(ids: Collection<String>, choice: SpamChoice) = change { store.setSpamChoice(ids, choice) }
    fun setNoReplyNeeded(ids: Collection<String>) = change { store.setAnswered(ids, System.currentTimeMillis()) }
    fun setFolder(ids: Collection<String>, folder: String, isIn: Boolean) = change { store.setFolder(ids, folder, isIn) }
    fun renameFolder(folder: String, newName: String?) = change { store.renameFolder(folder, newName) }

    /** To the trash, once they are a day old. Only from senders that send little else, so "the gate code is 4821" from a friend stays. */
    fun deleteOldCodes() = change {
        val since = context.app.settings.deleteCodesSince
        if (since == 0L) return@change
        val now = System.currentTimeMillis()
        val old = sorter.sort(store.conversations()).filter { it.isCodes }.flatMap { store.receivedBetween(it.id, since, now - CODE_KEPT_MS) }.filter { findCode(it.text) != null }
        if (old.isEmpty()) return@change
        store.moveToTrash(old, emptyList(), now)
        EventLog.add("old codes moved to the trash: ${old.size}")
    }

    fun setPinned(ids: Collection<String>, isPinned: Boolean) = change { store.setPinned(ids, isPinned) }
    fun setMuted(ids: Collection<String>, isMuted: Boolean) = change { store.setMuted(ids, isMuted) }
    fun setSyncOff(ids: Collection<String>, isOff: Boolean) = change {
        store.setSyncOff(ids, isOff)
        if (!isOff && canTalk()) { history.resume(ids); media.start() }
    }
    fun setMessagesSyncOff(ids: Collection<String>, isOff: Boolean) = change {
        store.setMessagesSyncOff(ids, isOff)
        if (!isOff) media.start()
    }
    fun setLocked(ids: Collection<String>, isLocked: Boolean) = change { store.setLocked(ids, isLocked) }
    fun setBlocked(ids: Collection<String>, isBlocked: Boolean) = change { store.setBlocked(ids, isBlocked) }
    fun setDraft(conversationId: String, draft: String) = change { store.setDraft(conversationId, draft) }
    fun rename(conversationId: String, name: String) = change { store.setCustomName(conversationId, name) }

    fun markAllRead() = worker.execute { markRead(store.unreadIds()) }

    /** Shown as read at once. Google Messages is told as soon as we are connected. */
    fun markRead(ids: Collection<String>) = change {
        ids.forEach(store::markRead)
        readToReport += ids.filter { !it.startsWith(Conversation.IMPORTED_PREFIX) && !keepReadPrivate(it) }
        if (readToReport.isNotEmpty() && bridge.isPaired) startSending()
    }

    /** True when the others may not know. Then only this app remembers that the chat was read. */
    private fun keepReadPrivate(conversationId: String): Boolean {
        val chat = store.conversation(conversationId) ?: return false
        if (!chat.isRcs || context.app.settings.sendsReceipts(conversationId)) return false
        privatelyRead.edit().putLong(conversationId, chat.lastMessageAt).apply()
        return true
    }

    private fun saveLiveChats(chats: List<Conversation>) = store.saveLiveConversations(
        chats.map { if (it.isUnread && it.lastMessageAt <= privatelyRead.getLong(it.id, 0)) it.copy(isUnread = false) else it },
    )

    fun isTyping(conversationId: String): Boolean = (typingUntil[conversationId] ?: 0) > SystemClock.elapsedRealtime()

    /** Tells an RCS chat that the user is typing. Does nothing while not connected: it isn't worth waking up for. */
    fun setTyping(conversationId: String, isTyping: Boolean) = worker.execute {
        if (!context.app.settings.sendsTyping(conversationId) || googleRcs?.showsTyping == false || !canTalk()) return@execute
        if (store.conversation(conversationId)?.isRcs != true) return@execute
        bridge.send(BridgeProtocol.typing(conversationId, isTyping, simChoice(conversationId).sim?.googleId.orEmpty()))
    }

    private fun noteTyping(event: BridgeEvent.Typing) {
        if (!event.isTyping || !context.app.settings.showTyping) { typingUntil.remove(event.conversationId); return }
        typingUntil[event.conversationId] = SystemClock.elapsedRealtime() + TYPING_SHOWN_MS
        worker.schedule(::notifyListeners, TYPING_SHOWN_MS + 100, TimeUnit.MILLISECONDS)
    }

    private fun autoSave(file: Attachment) {
        val since = context.app.settings.autoSaveSince
        if (since == 0L || !(file.isImage || file.isVideo) || file.source.startsWith(Attachment.GOOGLE_PREVIEW)) return
        val message = store.message(file.messageId) ?: return
        if (message.isIncoming && message.sentAt >= since) importThread.execute { copyToGallery(context, file) }
    }

    private fun reportRead() {
        readToReport.forEach { id ->
            store.newestGoogleId(id)?.let { bridge.send(BridgeProtocol.markRead(id, it)) }
            store.markRead(id)
        }
        readToReport.clear()
    }

    /** [until] null takes it off, 0 keeps it for good. */
    fun setPin(messageId: String, until: Long?) = change { store.setPin(messageId, until, System.currentTimeMillis()) }

    private fun change(action: () -> Unit) = worker.execute {
        EventLog.catching("changing messages", action)
        notifyListeners()
    }

    /** Not those another message still has, such as one that was sent again. */
    private fun deleteFiles(names: List<String>) = names.filterNot(store::isFileUsed).forEach { File(mediaFolder(context), it).delete() }

    /** Removes the Google sign-in only. Everything saved on the phone stays. */
    fun unpair() = worker.execute {
        syncProgress.edit().clear().apply()
        health.forget()
        bridge.send(BridgeProtocol.unpair())
        chatsLoaded = false
        matchProgress = null
        history.stop()
        media.stopDownloads()
        olderPages.clear()
        notifyListeners()
    }

    /**
     * Android hides texts with one-time codes from apps like this one. The message itself comes from Google Messages, or
     * from the phone's own SMS, a moment later. [onShown] runs once our alert with the real text is up.
     */
    fun showHiddenAlert(postedAt: Long, onShown: () -> Unit) {
        worker.execute {
            hiddenAlerts += HiddenAlert(postedAt, onShown)
            worker.schedule({ giveUpOnHidden(postedAt) }, HIDDEN_LIMIT_MS, TimeUnit.MILLISECONDS)
        }
        importHistory()
    }

    private fun showFoundAlerts() {
        val oldest = hiddenAlerts.minOfOrNull { it.postedAt } ?: return
        val found = store.incomingSince(oldest - HIDDEN_CLOCK_SLACK_MS).filterNot { it.isEmptyIncoming }
        val (codes, others) = found.partition { findCode(it.text) != null }
        // After a code, Android also hides the ordinary texts that follow it in the same chat.
        val plain = others.filter { it.sentAt >= oldest - PLAIN_CLOCK_SLACK_MS && it.conversationId != openConversationId && !notifier.wasTextShown(it.previewText) }
        (codes + plain).forEach { message ->
            val alert = hiddenAlerts.firstOrNull { message.sentAt >= it.postedAt - HIDDEN_CLOCK_SLACK_MS } ?: return
            val chat = store.conversation(message.conversationId)
            val isWanted = message.conversationId != openConversationId && !isQuiet(chat, message)
            if (isWanted && !notifier.showHidden(message, chat)) return@forEach
            hiddenAlerts -= alert
            mainThread.post(alert.onShown)
        }
    }

    private fun giveUpOnHidden(postedAt: Long) {
        showFoundAlerts()
        val alert = hiddenAlerts.firstOrNull { it.postedAt == postedAt } ?: return
        hiddenAlerts -= alert
        // Google posts an alert again after a restart. That one was already shown with its text.
        if (store.incomingSince(postedAt - REPOST_WINDOW_MS).any { findCode(it.text) != null && notifier.wasShown(it.id) }) return mainThread.post(alert.onShown).let {}
        EventLog.add("the hidden text didn't come")
        notifier.show("New message", "New message", "Android hid its text. It is in Google Messages.", postedAt, null)
    }

    fun openNotes(onReady: () -> Unit) = worker.execute {
        store.openNotes(System.currentTimeMillis())
        notifyListeners()
        mainThread.post(onReady)
    }

    private fun saveNote(text: String, files: List<Attachment>) {
        val id = "note_" + UUID.randomUUID()
        store.saveNote(Message(
            id = id, conversationId = Conversation.NOTES_ID, sentAt = System.currentTimeMillis(), text = text, senderName = "",
            isIncoming = false, isSystem = false, isRcs = false, simId = 0, status = DeliveryStatus.RECEIVED,
            attachments = files.mapIndexed { index, file -> file.copy(messageId = id, position = index) },
        ))
        notifyListeners()
    }

    /** Which SIM a message in this chat leaves from. */
    fun loadSim(conversationId: String, deliver: (SimChoice) -> Unit) = load({ simChoice(conversationId) }, deliver)

    private fun simChoice(conversationId: String): SimChoice {
        val settings = context.app.settings
        val googleSim = sims.findGoogle(googleChatSims[conversationId].orEmpty())?.id ?: 0
        return chooseSim(sims.all, listOf(settings.chatSim(conversationId), settings.defaultSim, googleSim, store.lastSim(conversationId)), settings.onlyChosenSim)
    }

    /**
     * Shows the message at once and sends it as soon as the bridge is connected. Extra files go as messages of their own.
     * [isExact] leaves the text alone, whatever the SMS settings say.
     */
    fun send(
        conversationId: String, text: String, files: List<Attachment> = emptyList(), sendAt: Long = 0, simId: Int = 0, isExact: Boolean = false, replyToId: String = "",
    ) = worker.execute { sendNow(conversationId, text, files, sendAt, simId, isExact, replyToId, store::saveMessages) }

    /** [store], only for what the home computer shows. */
    val storeForComputer: MessageStore get() = store

    fun hasTakenReply(id: String): Boolean = store.hasTakenReply(id)

    /** Whether the computer should ring for it: never for what is silent here, or open on this phone right now. */
    fun deservesComputerAlert(conversationId: String, sender: String, text: String): Boolean {
        val settings = context.app.settings
        val chat = store.conversation(conversationId) ?: return false
        val isUnknown = !chat.isGroup && context.app.contacts.isUnknown(chat.addressKey) && settings.unknownAlerts != UnknownAlerts.NORMAL
        val isQuiet = settings.isQuietNow() && !settings.isUrgent(conversationId)
        return openConversationId != conversationId && !isQuiet && !isUnknown && !chat.isSilent && !sorter.isSpamAlert(chat, sender, text)
    }

    /** Finds or starts a chat for the home computer. Waits for Google Messages, so never on the main thread. Null when it can't be. */
    fun chatForComputer(numbers: List<String>): String? {
        val answer = CompletableFuture<String?>()
        startChat(numbers) { answer.complete(it) }
        return runCatching { answer.get(NEW_CHAT_LIMIT_MS + 10_000, TimeUnit.MILLISECONDS) }.getOrNull()
    }

    /**
     * Does what was asked for on the home computer, in [conversationId], with [files] already on this phone. False when it can't
     * be done from here. Waits until it is safely stored, so it is never done twice.
     */
    fun doForComputer(reply: ComputerReply, conversationId: String, files: List<Attachment>): Boolean = worker.submit<Boolean> {
        if (store.hasTakenReply(reply.id)) return@submit true // the computer didn't hear that we had it
        val chat = store.conversation(conversationId)
        if (chat == null || reply.isTooOld || store.isPrivate(chat.id) || store.isBlocked(chat.id)) return@submit false
        when (reply.kind) {
            ComputerReply.READ -> { if (chat.isUnread && chat.lastMessageAt <= reply.readUpTo) markRead(listOf(chat.id)); true }
            ComputerReply.REACT -> {
                val message = store.message(reply.messageId)
                if (message == null || message.conversationId != chat.id || chat.isReadOnly) return@submit false
                store.saveReply(reply.id, emptyList())
                react(message, reply.emoji)
                true
            }
            ComputerReply.TEXT -> if (chat.isReadOnly || reply.text.isBlank() && files.isEmpty()) false else { writeForComputer(reply, chat, files); true }
            else -> false
        }
    }.get()

    private fun writeForComputer(reply: ComputerReply, chat: Conversation, files: List<Attachment>) {
        val settings = context.app.settings
        if (chat.isNotes) { store.saveReply(reply.id, emptyList()); return saveNote(reply.text, files) }
        val answered = store.message(reply.replyToId)
        val isLinked = answered?.takesRealReactions == true && chat.isRcs && !settings.sendWay(chat.id).isNeverRcs
        val text = if (answered == null || isLinked) reply.text else withQuote(answered.previewText, reply.text)
        val signature = settings.signatureFor(chat.id)
        sendNow(chat.id, if (text.isEmpty() || signature.isEmpty()) text else "$text\n$signature", files, replyToId = if (isLinked) reply.replyToId else "") { store.saveReply(reply.id, it) }
    }

    private fun sendNow(
        conversationId: String, text: String, files: List<Attachment> = emptyList(), sendAt: Long = 0, simId: Int = 0, isExact: Boolean = false, replyToId: String = "",
        save: (List<Message>) -> Unit,
    ) {
        if (conversationId == Conversation.NOTES_ID) return saveNote(text, files)
        val chat = store.conversation(conversationId)
        val settings = context.app.settings
        val isRcs = chat?.isRcs == true && !settings.sendWay(conversationId).isNeverRcs
        val isPlainSms = !isRcs && !isExact && files.isEmpty() && chat?.isGroup != true
        val texts = if (isPlainSms) smsTexts(text, settings.accentRule, settings.splitLongSms) { SmsMessage.calculateLength(it, false)[0] } else listOf(text)
        val parts = if (files.isEmpty()) texts.map { it to null } else files.mapIndexed { index, file -> (if (index == 0) text else "") to file }
        sims.refresh()
        val usedSim = simId.takeIf { it != 0 } ?: simChoice(conversationId).let { it.sim ?: it.wanted }?.id ?: 0
        val isLater = sendAt > System.currentTimeMillis()
        val now = if (isLater) sendAt else System.currentTimeMillis()
        val messages = parts.mapIndexed { index, (part, file) ->
            val localId = "tmp_" + UUID.randomUUID().toString().replace("-", "").take(12)
            Message(
                id = localId, conversationId = conversationId, sentAt = now + index, text = part,
                senderName = "", isIncoming = false, isSystem = false, isRcs = isRcs, simId = usedSim,
                status = if (isLater) DeliveryStatus.SCHEDULED else DeliveryStatus.QUEUED,
                attachments = listOfNotNull(file?.copy(messageId = localId, position = 0)), replyToId = if (index == 0 && isRcs) replyToId else "",
            )
        }
        save(messages)
        notifyListeners()
        if (isLater) waitForNextScheduled() else startSending()
    }

    /** Sends everything whose time has come. Called by the timer, by Android's alarm and after a restart. */
    fun sendDue() = worker.execute {
        val count = store.queueDue(System.currentTimeMillis())
        if (count > 0) {
            EventLog.add("sending $count scheduled")
            notifyListeners()
            startSending()
        }
        waitForNextScheduled()
    }

    /** The alarm works even when the app is closed or the phone sleeps. The timer is exact to the second for a send delay. */
    private fun waitForNextScheduled() {
        scheduledTimer?.cancel(false)
        val next = store.nextScheduledAt()
        ScheduledSendReceiver.setAlarm(context, next)
        val delay = (next ?: return) - System.currentTimeMillis()
        if (delay < 60_000) scheduledTimer = worker.schedule(::sendDue, delay.coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    fun reschedule(messageId: String, time: Long) = change { store.reschedule(messageId, time); waitForNextScheduled() }

    /** Hands an unsent message back for editing, or null when it has already gone. */
    fun takeBack(messageId: String, onResult: (Message?) -> Unit) = worker.execute {
        val message = store.takeBack(messageId)
        waitForNextScheduled()
        notifyListeners()
        mainThread.post { onResult(message) }
    }

    fun react(message: Message, emoji: String) = worker.execute {
        if (message.conversationId == Conversation.NOTES_ID) return@execute
        val mine = message.reactions.firstOrNull { it.isMine }
        val action = when { mine == null -> "add"; mine.emoji == emoji -> "remove"; else -> "switch" }
        if (!message.takesRealReactions) {
            return@execute send(message.conversationId, textForReaction(message, emoji, isRemoval = action == "remove"), isExact = true)
        }
        waitingReactions += BridgeProtocol.react(message.conversationId, message.id, emoji, action)
        startSending()
    }

    /** With a [simId] it goes out from that SIM this time. */
    fun retry(messageId: String, simId: Int = 0) = worker.execute {
        val failed = store.message(messageId)?.takeIf { it.status == DeliveryStatus.FAILED || it.status == DeliveryStatus.NO_SIM } ?: return@execute
        if (simId != 0) store.setSim(messageId, simId)
        if (failed.isUnsent || failed.attachments.size <= 1) {
            renew(failed)
            notifyListeners()
            startSending()
        } else {
            send(failed.conversationId, failed.text, failed.attachments.filter { it.path.isNotEmpty() }, simId = simId.takeIf { it != 0 } ?: failed.simId)
            worker.execute { removeReplaced(failed) } // after its files are in the new ones
        }
    }

    /** Back in the queue. A failed one Google already knows has its own id, so a new message takes its place. */
    private fun renew(failed: Message): Message {
        if (failed.isUnsent) {
            store.setStatus(failed.id, DeliveryStatus.QUEUED)
            return failed
        }
        val id = Message.UNSENT_PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)
        val simId = store.message(failed.id)?.simId ?: failed.simId
        val again = failed.copy(
            id = id, localId = "", sentAt = System.currentTimeMillis(), status = DeliveryStatus.QUEUED, reactions = emptyList(), simId = simId, replyToId = store.replyTo(failed.id),
            attachments = failed.attachments.filter { it.path.isNotEmpty() }.map { it.copy(messageId = id, position = 0) },
        )
        store.saveMessages(listOf(again))
        removeReplaced(failed)
        return again
    }

    private fun removeReplaced(failed: Message) {
        deleteFiles(store.deleteMessage(failed))
        notifyListeners()
    }

    /**
     * Finds the chat with these people or starts one, then hands its id to [onReady] on the main thread, or null when
     * Google Messages couldn't. Nothing is sent to anyone yet.
     */
    fun startChat(numbers: List<String>, onReady: (conversationId: String?) -> Unit) = worker.execute {
        val existing = store.liveConversationFor(addressKey(numbers))
        if (existing != null) {
            mainThread.post { onReady(existing.id) }
            return@execute
        }
        if (isBroken && phone.canSend()) {
            val id = startPhoneChat(numbers)
            mainThread.post { onReady(id) }
            return@execute
        }
        val requestId = UUID.randomUUID().toString()
        newChats[requestId] = NewChat(numbers, onReady)
        worker.schedule({ finishNewChat(requestId, null) }, NEW_CHAT_LIMIT_MS, TimeUnit.MILLISECONDS)
        startSending()
    }

    private fun finishNewChat(requestId: String, conversation: Conversation?) {
        val request = newChats.remove(requestId) ?: return
        if (conversation != null) saveLiveChats(listOf(conversation))
        EventLog.add(if (conversation == null) "new chat failed" else "new chat ready")
        val id = conversation?.id ?: if (phone.canSend()) startPhoneChat(request.numbers) else null
        mainThread.post { request.onReady(id) }
    }

    /** A chat Google Messages doesn't know of. It joins Google's own once there is one. */
    private fun startPhoneChat(numbers: List<String>): String? = runCatching {
        val key = addressKey(numbers)
        store.conversationWith(key)?.let { return it.id }
        val id = Conversation.IMPORTED_PREFIX + Telephony.Threads.getOrCreateThreadId(context, numbers.toSet())
        store.saveConversations(listOf(Conversation(
            id = id, name = numbers.joinToString(", ") { context.app.contacts.find(normalizeAddress(it))?.name ?: it }, isGroup = numbers.size > 1, isRcs = false,
            isUnread = false, isReadOnly = false, lastMessageAt = System.currentTimeMillis(), preview = "", addressKey = key,
        )))
        EventLog.add("new chat without Google Messages")
        id
    }.onFailure { EventLog.addError("starting a chat on the phone", it) }.getOrNull()

    val canUsePhone: Boolean get() = phone.canSend()
    /** RCS is down for real, not just connecting. */
    val isBroken: Boolean get() = !bridge.isPaired || bridgeProblem?.stopsRcs == true

    private fun startSending() {
        store.queuedMessages().forEach(::sendSeparately)
        if (canTalk() && !isOffline(context)) return flushQueue()
        wakeLock.acquire(WAKE_LIMIT_MS)
        if (bridge.isPaired) {
            connect()
            scheduleIdleShutdown()
        }
        sendByPhoneWhereNeeded()
        listOf(SMS_PATIENCE_MS, RCS_PATIENCE_MS).forEach { patience ->
            worker.schedule({ if (canTalk()) flushQueue() else sendByPhoneWhereNeeded() }, patience + 500, TimeUnit.MILLISECONDS)
        }
    }

    /** In a group that is written to one by one, the message stays in the group's chat as a note of what went to everyone's own chat. */
    private fun sendSeparately(message: Message) {
        val group = store.conversation(message.conversationId)?.takeIf(context.app.settings::sendsSeparately) ?: return
        val own = sims.googleSims.map { normalizeAddress(it.phone) }
        val people = store.othersIn(group).filter { it !in own }
        val chats = people.map { address -> startPhoneChat(listOf(context.app.contacts.find(address)?.address ?: address)) }
        if (people.isEmpty() || null in chats) { // better nobody than only some
            store.setStatus(message.id, DeliveryStatus.FAILED)
            EventLog.add("couldn't open a chat with everyone in a group")
        } else {
            store.setStatus(message.id, DeliveryStatus.SENT_EACH)
            EventLog.add("group message goes to ${chats.size} separately")
            chats.filterNotNull().forEach { send(it, message.text, message.attachments, simId = message.simId) }
        }
        notifyListeners()
    }

    /** SMS and MMS don't have to wait for Google Messages. RCS chats only turn into SMS when the user said so. */
    private fun sendByPhoneWhereNeeded() {
        val queued = store.queuedMessages()
        waitingSince.keys.retainAll(queued.mapTo(HashSet()) { it.id })
        queued.forEach { message ->
            val route = routeOf(message)
            if (route == SendRoute.PHONE) sendByPhone(message)
            if (route == SendRoute.BLOCKED) holdForPermission(message)
            if (route == SendRoute.ASK && askedAbout.add(message.id)) notifier.showRcsWaiting(message.conversationId)
        }
    }

    private fun holdForPermission(message: Message) {
        if (message.status == DeliveryStatus.NEEDS_SMS) return
        store.setStatus(message.id, DeliveryStatus.NEEDS_SMS)
        EventLog.add("message waits, Android doesn't allow SMS. " + phone.describePermission())
        if (openConversationId != message.conversationId) notifier.showNotSent(message.conversationId, "Android doesn't let this app send SMS. Tap to fix it.")
        notifyListeners()
    }

    /** For when SMS may have been allowed a moment ago. */
    fun sendBlocked() = worker.execute {
        if (phone.canSend() && store.queuedMessages().any { it.status == DeliveryStatus.NEEDS_SMS }) startSending()
    }

    private fun routeOf(message: Message): SendRoute {
        val settings = context.app.settings
        return chooseRoute(SendFacts(
            isRcs = message.isRcs, isOnGoogle = Conversation.isOnGoogle(message.conversationId), isConnected = canTalk(), isBroken = isBroken,
            waitedMs = SystemClock.elapsedRealtime() - waitingSince.getOrPut(message.id) { SystemClock.elapsedRealtime() },
            plan = if (settings.onlyRcs) RcsDownPlan.WAIT else settings.rcsDownPlan, canUsePhone = phone.canSend(),
            isOffline = isOffline(context), way = settings.sendWay(message.conversationId),
        ))
    }

    /** The user decided not to wait for RCS. Never for a message that may already be on its way. */
    fun sendAsSms(messageId: String) = worker.execute {
        store.message(messageId)?.takeIf { it.canGoByPhone }?.let { sendByPhone(renew(quoted(it))) }
    }

    /** An answer that was meant for RCS says in its text what it answers. */
    private fun quoted(message: Message): Message = store.message(store.replyTo(message.id))?.let { message.copy(text = withQuote(it.previewText, message.text)) } ?: message

    private fun sendByPhone(message: Message) {
        val chat = store.conversation(message.conversationId) ?: return
        val sim = sims.find(message.simId)?.let { chooseSim(sims.all, listOf(it.id), context.app.settings.onlyChosenSim).sim }
        if (message.simId != 0 && sim == null) return holdForSim(message).also { notifyListeners() }
        val own = sims.googleSims.map { normalizeAddress(it.phone) }
        val people = store.othersIn(chat).filter { it !in own }
        if (sim != null && sim.id != message.simId) store.setSim(message.id, sim.id)
        val id = store.handToPhone(message.id)
        runCatching {
            // Better not sent than sent to someone who isn't meant.
            check(people.isNotEmpty() && (chat.isGroup || people.size == 1)) { "unclear who is in this chat" }
            val addresses = people.map { context.app.contacts.find(it)?.address ?: it }
            val isSms = message.attachments.isEmpty() && addresses.size == 1 && context.app.settings.sendWay(chat.id) != SendWay.MMS
            if (isSms) phone.sendSms(id, addresses.single(), message.text, sim?.id ?: 0)
            else sendMms(id, message, addresses, sim?.id ?: 0)
            EventLog.add("handed to the phone as " + if (isSms) "SMS" else "MMS")
        }.onFailure {
            EventLog.addError("sending by phone", it)
            store.setStatus(id, DeliveryStatus.FAILED)
        }
        notifyListeners()
    }

    private fun sendMms(id: String, message: Message, addresses: List<String>, simId: Int) {
        val limit = phone.largestMms(simId)
        val mine = context.app.settings.mmsPhotoSize.bytes
        val (file, path) = fileToSend(message.copy(id = id, attachments = message.attachments.map { it.copy(messageId = id) }), if (mine == 0L) limit else minOf(mine, limit))
        val parts = listOfNotNull(
            message.text.takeIf { it.isNotEmpty() }?.let { MmsPart("text/plain", mmsPartName(0, "text.txt"), it.toByteArray()) },
            file?.let { MmsPart(it.mimeType, mmsPartName(1, it.name), File(path).readBytes()) },
        )
        if (parts.sumOf { it.data.size.toLong() } > limit) {
            notifier.showNotSent(message.conversationId, "That file is too large for MMS. It can go out once RCS works again.")
            error("too large for MMS")
        }
        phone.sendMms(id, addresses, parts, simId)
    }

    fun onSentByPhone(messageId: String, isOkay: Boolean, isLast: Boolean) = change {
        if (!isOkay || isLast) store.noteSentByPhone(messageId, isOkay)
        if (isLast) phone.cleanUp(messageId)
        if (isOkay && isLast && visibleScreens > 0 && context.app.settings.playSentSound) mainThread.post { playSentSound(context) }
        worker.schedule(::importHistory, PHONE_STORES_MS, TimeUnit.MILLISECONDS)
    }

    /** The default SMS app stores a new message a moment after everyone hears of it. An alert only comes from here if nothing else gave one. */
    fun onPhoneMessage() {
        wakeLock.acquire(WAKE_LIMIT_MS)
        val since = System.currentTimeMillis() - PHONE_ALERT_WINDOW_MS
        listOf(2_000L, 6_000L).forEach { worker.schedule(::importHistory, it, TimeUnit.MILLISECONDS) }
        worker.schedule({
            store.incomingSince(since).filter { !it.isRcs && !it.isEmptyIncoming && it.conversationId != openConversationId && !notifier.wasShown(it.id) && !notifier.wasTextShown(it.previewText) }.asReversed().forEach { message ->
                val chat = store.conversation(message.conversationId)
                if (chat?.isUnread == true && !isQuiet(chat, message)) notifier.showHidden(message, chat)
            }
        }, 7_500, TimeUnit.MILLISECONDS)
    }

    /** The bridge is gone before it said how these went. If one did arrive, its real version takes this one's place. */
    private fun failUnanswered() {
        unanswered.forEach { id -> if (store.message(id)?.status == DeliveryStatus.SENDING) store.setStatus(id, DeliveryStatus.FAILED) }
        unanswered.clear()
    }

    /** The bridge can only send to chats it has loaded since it started. */
    private fun canTalk() = connection.state == ConnectionState.CONNECTED && chatsLoaded

    private fun flushQueue() {
        reportRead()
        waitingReactions.forEach(bridge::send)
        waitingReactions.clear()
        newChats.filterValues { !it.isRequested }.forEach { (requestId, request) ->
            request.isRequested = true
            bridge.send(BridgeProtocol.startChat(requestId, request.numbers))
        }
        sendByPhoneWhereNeeded() // chats Google Messages doesn't know
        val queued = store.queuedMessages().filter { routeOf(it) == SendRoute.GOOGLE }
        if (queued.isNotEmpty()) sims.refresh()
        var isWaitingForSims = false
        queued.forEach { message ->
            val sim = sims.find(message.simId)?.let { chooseSim(sims.all, listOf(it.id), context.app.settings.onlyChosenSim).sim }
            if (sim != null && sim.googleId.isEmpty() && !sims.hasGoogleSims) {
                isWaitingForSims = true // stays queued until the list is here
                return@forEach
            }
            if (message.simId != 0 && (sim == null || sim.googleId.isEmpty())) return@forEach holdForSim(message)
            if (sim != null && sim.id != message.simId) store.setSim(message.id, sim.id)
            store.setStatus(message.id, DeliveryStatus.SENDING)
            unanswered += message.id
            val settings = context.app.settings
            val (file, path) = fileToSend(message, (if (message.isRcs) settings.rcsPhotoSize else settings.mmsPhotoSize).bytes)
            val isOnlyRcs = message.isRcs && (settings.onlyRcs || settings.sendWay(message.conversationId) == SendWay.RCS)
            bridge.send(BridgeProtocol.send(message.id, message.conversationId, message.text, file, path, sim?.googleId.orEmpty(), isOnlyRcs, store.replyTo(message.id)))
        }
        if (isWaitingForSims) worker.schedule({
            sims.hasGoogleSims = true // it never came, so the message is held and the user told
            if (canTalk()) flushQueue()
        }, SIM_LIST_LIMIT_MS, TimeUnit.MILLISECONDS)
        notifyListeners()
    }

    /** The file as it goes out, made smaller first when the settings ask for it, and where it is. */
    private fun fileToSend(message: Message, limit: Long): Pair<Attachment?, String> {
        val file = message.attachments.firstOrNull() ?: return null to ""
        val settings = context.app.settings
        val original = File(mediaFolder(context), file.path)
        val smaller = File(sendingFolder.apply { mkdirs() }, "${message.id}.jpg")
        val isFine = limit == 0L || original.length() <= limit || !PictureShrinker.canShrink(file.mimeType)
        if (isFine || !PictureShrinker.shrink(original, limit, smaller)) return file to original.path
        val sent = file.copy(mimeType = "image/jpeg", name = file.name.substringBeforeLast('.') + ".jpg", size = smaller.length())
        if (!settings.saveStorageSpace) return sent to smaller.path
        val kept = File(original.parentFile, "${message.id}-small.jpg")
        smaller.copyTo(kept, overwrite = true)
        if (!store.setSaved(file, kept.name, kept.length(), sent.mimeType)) { kept.delete(); return sent to smaller.path }
        // The same file can belong to a message that was sent on.
        if (!store.isFileUsed(original.name)) original.delete()
        return sent.copy(path = kept.name) to kept.path
    }

    private fun holdForSim(message: Message) {
        store.setStatus(message.id, DeliveryStatus.NO_SIM)
        EventLog.add("message held: its SIM isn't available")
        val name = sims.find(message.simId)?.name ?: "The chosen SIM"
        notifier.showSimProblem(message.conversationId, "Message not sent", "$name isn't available, so nothing was sent. Tap to decide.")
    }

    /** Google Messages has the last word on which SIM is used, so check what it did. */
    private fun checkSim(message: Message) {
        if (message.isIncoming || message.localId.isEmpty()) return
        val wanted = store.message(message.localId)?.simId?.let(sims::find) ?: return
        val used = sims.findGoogle(message.googleSimId) ?: return
        if (used.id == wanted.id) return
        EventLog.add("WARNING: sent from another SIM than asked")
        notifier.showSimProblem(message.conversationId, "Sent from the wrong SIM", "Google Messages used ${used.name} instead of ${wanted.name}.")
    }

    private fun noteSims(chats: List<Conversation>) = chats.forEach { if (it.googleSimId.isNotEmpty()) googleChatSims[it.id] = it.googleSimId }

    private fun handleEvent(event: BridgeEvent) {
        when (event) {
            is BridgeEvent.Log -> EventLog.add(event.text)
            is BridgeEvent.State -> {
                EventLog.add("state: ${event.state.wireName}" + if (event.error.isEmpty()) "" else " (${event.error})")
                connection = ConnectionStatus(event.state, event.error)
                lastLiveAt = SystemClock.elapsedRealtime()
                health.onState(event.state)
                // From here on the bridge has the only copy of the sign-in.
                if (event.state == ConnectionState.PAIRED) mainThread.post(::clearGoogleSignIn)
            }
            is BridgeEvent.PairingCode -> connection = connection.copy(pairingCode = event)
            is BridgeEvent.PairingEmoji -> connection = connection.copy(pairingEmoji = event.emoji)
            is BridgeEvent.Sims -> {
                sims.setGoogleSims(event.sims)
                if (canTalk()) flushQueue()
            }
            is BridgeEvent.Conversations -> {
                noteSims(event.conversations)
                saveLiveChats(event.conversations)
                val missed = event.conversations.map { store.noteMissed(it.id, it.lastMessageAt) }
                chatsLoaded = true
                noteSynced()
                health.onSynced()
                mainThread.post { GoogleMessagesListener.hidePairingNotice() }
                EventLog.add("synced ${event.conversations.size} chats${sinceWakeUp()}")
                wokenAt = 0
                flushQueue()
                openConversationId?.takeIf(Conversation::isOnGoogle)?.let { bridge.send(BridgeProtocol.loadMessages(it)) }
                // Every chat we were sent has news, so there may be more: go through the whole list.
                startMatchingChats(checkAll = missed.isNotEmpty() && missed.all { it })
                media.start()
                if (wakeLock.isHeld) wakeLock.release()
            }
            is BridgeEvent.ConversationsPage -> {
                noteSims(event.conversations)
                saveLiveChats(event.conversations)
                event.conversations.forEach { store.noteMissed(it.id, it.lastMessageAt) }
                matchProgress = matchProgress?.let { it.copy(done = it.done + event.conversations.size) }
            }
            is BridgeEvent.ConversationListEnded -> {
                matchProgress = null
                joinSplitChats()
                if (event.isComplete) syncProgress.edit().putBoolean(ALL_CHATS_LOADED, true).apply()
                finishedNote = if (event.isComplete) "Done: all your chats are ready"
                else "Matching stopped early. It continues next time you open the app."
                EventLog.add(if (event.isComplete) "all chats matched" else "chat matching stopped early")
                history.start()
            }
            is BridgeEvent.ConversationUpdated -> {
                noteSims(listOf(event.conversation))
                if (event.conversation.addressKey.isEmpty()) EventLog.add("chat update came without numbers")
                saveLiveChats(listOf(event.conversation))
                markReadIfOpen(event.conversation.id)
            }
            is BridgeEvent.Messages -> {
                if (event.kind == PageKind.CATCH_UP || event.kind == PageKind.HISTORY) {
                    history.onPage(event)
                    showFoundAlerts()
                    media.start()
                    return notifyListeners()
                }
                store.saveMessages(event.messages)
                showFoundAlerts()
                store.removeImportedDuplicates(event.conversationId)
                media.start()
                if (event.kind == PageKind.OLDER || event.conversationId !in olderPages) {
                    event.next?.let { olderPages[event.conversationId] = it }
                }
                markReadIfOpen(event.conversationId)
                if (event.conversationId == openConversationId) EventLog.add("open chat: ${event.messages.size} messages loaded")
            }
            is BridgeEvent.MessagesFailed -> history.onFailed(event)
            is BridgeEvent.MediaResult -> media.onDownloaded(event)
            is BridgeEvent.MessageReceived -> handleMessage(event)
            is BridgeEvent.ChatStarted -> finishNewChat(event.requestId, event.conversation)
            is BridgeEvent.Typing -> noteTyping(event)
            is BridgeEvent.RcsSettings -> googleRcs = event.settings
            is BridgeEvent.ReactionResult -> EventLog.add(if (event.isAccepted) "reaction accepted" else "reaction refused")
            is BridgeEvent.SendResult -> {
                unanswered -= event.localId
                File(sendingFolder, "${event.localId}.jpg").delete()
                if (event.error == null && visibleScreens > 0 && context.app.settings.playSentSound) mainThread.post { playSentSound(context) }
                EventLog.add(if (event.error == null) "send accepted" else "send failed: ${event.error}")
                if (event.error == null) watchDelivery(store.message(event.localId))
                when {
                    event.isSimMissing -> store.message(event.localId)?.let(::holdForSim)
                    event.error != null -> store.setStatus(event.localId, DeliveryStatus.FAILED)
                }
            }
            is BridgeEvent.DnsLookup, BridgeEvent.Ignored -> return
        }
        notifyListeners()
    }

    /** Once per pairing: walks every Google Messages chat and joins it to its imported history. */
    private fun startMatchingChats(checkAll: Boolean) {
        if (matchProgress != null) return
        if (!checkAll && syncProgress.getBoolean(ALL_CHATS_LOADED, false)) return history.start()
        matchProgress = SyncProgress("Matching chats to Google Messages", 0, store.summary().chats)
        bridge.send(BridgeProtocol.loadAllConversations())
    }

    private fun onHistoryFinished(note: String) {
        if (note.isNotEmpty()) finishedNote = note
        val saved = store.mediaSummary()
        EventLog.add("files: ${saved.saved} of ${saved.total} saved, ${saved.failed} failed or unavailable")
        media.start()
        notifyListeners()
    }

    private fun markReadIfOpen(conversationId: String) {
        if (openConversationId == conversationId) markReadEverywhere(conversationId)
    }

    private fun markReadEverywhere(conversationId: String) {
        val conversation = store.conversation(conversationId)?.takeIf { it.isUnread } ?: return
        if (conversation.isImported || !canTalk() || keepReadPrivate(conversationId)) return store.markRead(conversationId)
        store.newestGoogleId(conversationId)?.let { bridge.send(BridgeProtocol.markRead(conversationId, it)) } // none when all came in as plain SMS
        store.markRead(conversationId)
    }

    private fun handleMessage(event: BridgeEvent.MessageReceived) {
        val message = store.recognize(event.message)
        checkSim(message)
        if (message.isIncoming) typingUntil.remove(message.conversationId)
        store.saveMessages(listOf(message))
        showFoundAlerts()
        store.removeImportedDuplicates(message.conversationId)
        if (message.attachments.isNotEmpty()) media.start()
        if (!isRecent(message, System.currentTimeMillis())) return // history being loaded
        if (message.isEmptyIncoming) return EventLog.add("a message without content yet, no alert")
        // The phone's own copy of an SMS says which SIM received it.
        if (message.isIncoming && !message.isRcs) worker.schedule(::importHistory, NOTIFICATION_GRACE_MS, TimeUnit.MILLISECONDS)
        EventLog.add(
            (if (message.isIncoming) "incoming " else "outgoing ") + (if (message.isRcs) "RCS" else "SMS/MMS") +
                ", ${message.status}${sinceWakeUp()}",
        )
        if (!event.isOld && deservesNotification(message, System.currentTimeMillis()) && !isQuiet(store.conversation(message.conversationId), message)) {
            // Google's notification normally arrives first. Only step in if it never does.
            worker.schedule({
                if (openConversationId != message.conversationId) {
                    val chat = store.conversation(message.conversationId)
                    notifier.showFromBridge(chat?.name.orEmpty().ifEmpty { event.conversationName }.ifEmpty { message.senderName }, message, chat)
                }
            }, NOTIFICATION_GRACE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun handleBridgeStopped(reason: String) {
        EventLog.add(reason)
        chatsLoaded = false
        matchProgress = null
        history.stop()
        media.stopDownloads()
        connection = ConnectionStatus(ConnectionState.ERROR, reason)
        failUnanswered()
        health.onBridgeStopped()
        notifyListeners()
    }

    private fun scheduleIdleShutdown() {
        idleShutdown?.cancel(false)
        idleShutdown = worker.schedule(::shutDownIfIdle, IDLE_MS, TimeUnit.MILLISECONDS)
    }

    private fun shutDownIfIdle() {
        if (visibleScreens > 0) return
        val isWorking = history.isBusy || media.isDownloading
        if (isWorking && SystemClock.elapsedRealtime() - hiddenSince < WORK_LIMIT_MS) return scheduleIdleShutdown()
        if (connection.state == ConnectionState.PAIRING) return scheduleIdleShutdown()
        EventLog.add("closing bridge after idle")
        if (canTalk()) noteSynced() // everything up to now came in live
        lastLiveAt = SystemClock.elapsedRealtime()
        bridge.stop()
        health.onClosed()
        chatsLoaded = false
        matchProgress = null
        history.stop()
        media.stopDownloads()
        connection = ConnectionStatus()
        notifyListeners()
    }

    /** Shows a single change at once, and a stream of them a few times a second. */
    private fun notifyListeners() {
        if (!notifyPending.compareAndSet(false, true)) return
        val delay = (lastNotifiedAt + NOTIFY_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0)
        mainThread.postDelayed({
            notifyPending.set(false)
            lastNotifiedAt = SystemClock.uptimeMillis()
            listeners.forEach(Listener::onDataChanged)
            ChatsWidget.refresh(context)
        }, delay)
    }

    private fun sinceWakeUp() =
        if (wokenAt == 0L) "" else ", ${SystemClock.elapsedRealtime() - wokenAt} ms after wake-up"

    private companion object {
        val NOT_CONNECTED = setOf(ConnectionState.IDLE, ConnectionState.UNPAIRED, ConnectionState.ERROR)
        const val NEW_PICTURES = 40
        const val PHOTOS_CHECKED = "split_photos_checked"
        const val SPACES_CHECKED = "spaces_checked"
        const val LAST_CHECK = "last_check_at"
        const val CHECK_FOUND = "last_check_found"
        const val CHECK_EVERY_MS = 20 * 3_600_000L
        const val CHECKED_MS = 30 * 86_400_000L
        const val MOST_WITHOUT_ASKING = 25
        const val TRASH_KEPT_MS = TRASH_DAYS * 86_400_000L
        const val SLOW_RCS_LIMIT_MS = 12 * 3_600_000L
        const val UNDO_MS = 6_000L
        const val FORGOTTEN_MS = 1_800_000L // Android itself gives up on an MMS well before this
        const val PHONE_STORES_MS = 2_500L
        const val PHONE_ALERT_WINDOW_MS = 45_000L
        const val MAX_FOUND_CHATS = 10
        const val MAX_FOUND_MESSAGES = 200
        const val REPOST_WINDOW_MS = 10 * 60_000L
        const val HIDDEN_LIMIT_MS = 25_000L
        const val HIDDEN_CLOCK_SLACK_MS = 60_000L
        const val PLAIN_CLOCK_SLACK_MS = 15_000L
        const val LAST_SYNCED = "last_synced_at"
        const val NOTICE_WINDOW_MS = 10 * 60_000L
        const val TYPING_SHOWN_MS = 20_000L // in case the "stopped typing" never comes
        const val NOTEWORTHY_IMPORT = 100 // the few new texts picked up on each start need no announcement
        const val NEW_CHAT_LIMIT_MS = 75_000L
        const val NOTIFY_INTERVAL_MS = 300L
        const val WORK_LIMIT_MS = 30 * 60_000L // keep saving this long after the app is closed
        const val ALL_CHATS_LOADED = "all_chats_loaded"
        const val IDLE_MS = 90_000L
        const val WAKE_LIMIT_MS = 60_000L
        const val PAIRING_LIMIT_MS = 330_000L
        const val SIM_LIST_LIMIT_MS = 15_000L
        const val NOTIFICATION_GRACE_MS = 5_000L
    }
}
