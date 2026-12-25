package app.rcstext.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.ContactBook
import app.rcstext.data.MessageRepository
import app.rcstext.model.ConnectionState
import app.rcstext.model.Conversation
import app.rcstext.utils.ChatFilter
import app.rcstext.utils.SpamChoice
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.rcstext.model.SyncState
import app.rcstext.utils.SyncHealth
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.shortTime
import app.rcstext.utils.visibleOn

class ChatListActivity : Activity(), MessageRepository.Listener, SwipeTarget {
    private lateinit var palette: Palette
    private var shownVersion = 0
    private lateinit var adapter: ConversationAdapter
    private lateinit var emptyText: TextView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var selectionBar: SelectionBar
    private lateinit var list: RecyclerView
    private lateinit var bridgeBanner: BridgeBanner
    private lateinit var syncButton: ImageView
    private lateinit var newButton: View
    private var syncSpin: ObjectAnimator? = null
    private var reachHeader: ReachHeader? = null
    private val selected = LinkedHashSet<String>()
    private var allChats: List<Conversation> = emptyList()
    private var filter = ChatFilter.ALL
    private lateinit var chips: FolderChips
    private val backToAll = OnBackInvokedCallback { show(ChatFilter.ALL) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shownVersion = app.settings.version
        palette = app.settings.palette(resources.configuration)
        adapter = ConversationAdapter(palette, app.settings, app.contacts, app.avatars, Thumbnails(this), selected, onLongPress = { toggle(it) }) {
            if (selected.isEmpty()) startActivity(ThreadActivity.intent(this, it.id)) else toggle(it)
        }
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            setHasFixedSize(true)
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(84)) // so the button never covers the last chat
            this.adapter = this@ChatListActivity.adapter
        }
        emptyText = label("", 16, palette.dimText).apply {
            gravity = Gravity.CENTER
            setPadding(dp(32), 0, dp(32), 0)
            setOnClickListener { askForHistory() }
        }
        // Part of the bar above it, so the color runs on into the tall title without a gap.
        statusText = label("", 14, palette.onAccent).apply {
            background = barGradient(palette.accent)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { if (!app.repository.isPaired) startActivity(Intent(context, SetupActivity::class.java)) }
        }
        progressBar = progressBar(palette).apply {
            background = barGradient(palette.accent)
            progressTintList = ColorStateList.valueOf(palette.onAccent)
            progressBackgroundTintList = ColorStateList.valueOf(palette.onAccent)
        }
        bridgeBanner = BridgeBanner(this)
        SwipeRows(adapter, app.settings, palette.text, this).attachTo(list)
        val content = column().apply {
            addView(bridgeBanner.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(statusText)
            addView(progressBar, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(FrameLayout(context).apply {
                addView(list)
                addView(emptyText)
                addView(newMessageButton().also { newButton = it; keepOutOfTheWay(it, list) }, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(18), dp(18)) })
            }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        val toolbar = toolbar(
            palette, titleWithVersion(),
            BarAction(R.drawable.ic_sync, "RCS", ::showSyncDetails),
            BarAction(R.drawable.ic_search, "Search") { startActivity(Intent(this, SearchActivity::class.java)) },
            BarAction(R.drawable.ic_more, "More", ::showMainMenu),
        )
        syncButton = toolbar.getChildAt(1) as ImageView
        chips = FolderChips(palette, onPick = ::show, onHold = ::changeFolder, onAdd = { addFolder { showChats() } })
        if (app.settings.startListLower) reachHeader = ReachHeader(palette, titleWithVersion(), toolbar.getChildAt(0), ::openUnread).also { it.attachTo(list) }
        list.adapter = ConcatAdapter(listOfNotNull(reachHeader, chips.takeIf { app.settings.showFolders }, adapter))
        selectionBar = SelectionBar(this, palette, toolbar) { select(emptyList()) }
        setScreen(palette, selectionBar.view, content, list, hasTallTitle = reachHeader != null)
        savedInstanceState?.getStringArray(FILTER)?.let { (kind, folder) -> show(ChatFilter(ChatFilter.Kind.valueOf(kind), folder)) }
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        if (app.settings.showFolders) state.putStringArray(FILTER, arrayOf(filter.kind.name, filter.folder))
    }

    /** Back leads to all chats first. */
    private fun show(chosen: ChatFilter) {
        if ((chosen == ChatFilter.ALL) != (filter == ChatFilter.ALL)) {
            if (chosen == ChatFilter.ALL) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backToAll)
            else onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backToAll)
        }
        filter = chosen
        if (selected.isNotEmpty()) select(emptyList())
        showChats(isOtherFilter = true)
    }

    private fun changeFolder(held: ChatFilter) {
        if (held.kind != ChatFilter.Kind.FOLDER) return startActivity(Intent(this, FilterSettingsActivity::class.java))
        showFolderActions(held.folder) { newName -> if (filter == held) show(newName?.let { held.copy(folder = it) } ?: ChatFilter.ALL) else showChats() }
    }

    /** With how many chats need a look. */
    private fun chipsNow(): List<Pair<ChatFilter, Int>> {
        val kinds = ChatFilter.Kind.entries.filter { kind ->
            when (kind) {
                ChatFilter.Kind.FOLDER -> false
                ChatFilter.Kind.CODES -> allChats.any { it.isCodes } || filter.kind == kind
                ChatFilter.Kind.SPAM -> app.settings.isSpamFilterOn || allChats.any { it.isSpam } || filter.kind == kind
                else -> true
            }
        }.map { ChatFilter(it) }
        val (first, last) = kinds.partition { it.kind < ChatFilter.Kind.FOLDER }
        return (first + app.settings.folders.map { ChatFilter(ChatFilter.Kind.FOLDER, it) } + last).map { chip ->
            chip to if (chip.kind == ChatFilter.Kind.ALL) 0 else allChats.count { chip.fits(it, keepCodesOut = false) && (it.isUnread || chip.kind == ChatFilter.Kind.NEEDS_REPLY) }
        }
    }

    private fun emptyLine(): String = when {
        allChats.isEmpty() && !app.repository.canImportHistory() -> "Tap here to bring in the messages on this phone"
        allChats.isEmpty() && filter == ChatFilter.ALL -> "Loading your chats\u2026"
        else -> when (filter.kind) {
            ChatFilter.Kind.UNREAD -> "You're all caught up"
            ChatFilter.Kind.NEEDS_REPLY -> "Nobody is waiting for an answer"
            ChatFilter.Kind.FOLDER -> "No chats in ${filter.folder} yet.\nHold a chat, then More, then Folders."
            ChatFilter.Kind.SPAM -> "No spam"
            ChatFilter.Kind.CODES -> "No codes"
            ChatFilter.Kind.ALL -> "No chats"
        }
    }

    /** The small number after the name is the installed version. */
    private fun titleWithVersion() = SpannableStringBuilder("Messages")
        .append("  ${AppVersion(this).name}", RelativeSizeSpan(0.5f), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    /** Straight to the chat when there is only one, a list to pick from otherwise. */
    private fun openUnread() {
        val unread = allChats.filter { it.isUnread && !it.isSpam }
        if (unread.isEmpty()) return
        if (unread.size == 1) return startActivity(ThreadActivity.intent(this, unread.single().id))
        lateinit var dialog: android.app.Dialog
        val rows = ConversationAdapter(palette, app.settings, app.contacts, app.avatars, Thumbnails(this), emptySet(), onLongPress = {}) {
            dialog.dismiss()
            startActivity(ThreadActivity.intent(this, it.id))
        }
        rows.submitList(unread)
        val list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(context); adapter = rows }
        dialog = showDialog("${unread.size} unread", list, okayText = "MARK ALL READ") { app.repository.markRead(unread.map { it.id }) }
    }

    private fun showSyncDetails() {
        app.repository.bridgeProblem?.let { return fixBridge(it) }
        if (!app.repository.isPaired) return startActivity(Intent(this, SetupActivity::class.java))
        val text = "${app.repository.syncLine.text}.\n\nEvery new message wakes this app to sync, and it also checks by itself a few times a day. It never has to stay connected."
        confirm("RCS sync", text, "Check now") { app.repository.onWakeUp() }
    }

    private fun showSync() {
        val line = app.repository.syncLine
        syncButton.setImageResource(when (line.health) {
            SyncHealth.UP_TO_DATE -> R.drawable.ic_synced
            SyncHealth.BUSY, SyncHealth.STALE -> R.drawable.ic_sync
            SyncHealth.PROBLEM -> R.drawable.ic_sync_off
        })
        syncButton.contentDescription = line.text
        syncButton.tooltipText = line.text
        if (line.health == SyncHealth.BUSY) {
            if (syncSpin == null) syncSpin = ObjectAnimator.ofFloat(syncButton, View.ROTATION, 0f, 360f).apply { duration = 1200; interpolator = LinearInterpolator(); repeatCount = ObjectAnimator.INFINITE; start() }
        } else stopSpin()
    }

    private fun stopSpin() {
        syncSpin?.cancel()
        syncSpin = null
        syncButton.rotation = 0f
    }

    private fun showMainMenu() {
        val options = listOf(
            BarAction(R.drawable.ic_notes, Conversation.NOTES_NAME) {
                app.repository.openNotes { if (!isDestroyed) startActivity(ThreadActivity.intent(this, Conversation.NOTES_ID)) }
            },
            BarAction(R.drawable.ic_calendar, "On This Day") { startActivity(Intent(this, OnThisDayActivity::class.java)) },
            BarAction(R.drawable.ic_schedule, "Reminders") { startActivity(Intent(this, RemindersActivity::class.java)) },
            BarAction(R.drawable.ic_delete, "Trash") { startActivity(Intent(this, TrashActivity::class.java)) },
            BarAction(R.drawable.ic_settings, "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) },
            BarAction(R.drawable.ic_mark_read, "Mark All as Read") { app.repository.markAllRead(); showToast("Marked all as read") },
        )
        showMenu(options)
    }

    private fun newMessageButton() = ImageView(this).apply {
        setImageResource(R.drawable.ic_new)
        imageTintList = ColorStateList.valueOf(palette.onAccent)
        scaleType = ImageView.ScaleType.CENTER
        background = ovalGradient(palette.accent)
        elevation = dp(6).toFloat()
        contentDescription = "New message"
        setOnClickListener { startActivity(Intent(context, NewChatActivity::class.java)) }
    }

    override fun isSwipeAllowed() = selected.isEmpty()

    override fun countMessages(position: Int, deliver: (Int) -> Unit) {
        val id = adapter.currentList.getOrNull(position)?.id ?: return
        app.repository.load({ it.countSince(id, 0) }, deliver)
    }

    /** The round button must not cover the button of the row. */
    override fun onSwipeOpen(row: View, isOpen: Boolean, isLeft: Boolean) {
        val size = if (isOpen && isLeft && row.bottom > newButton.top && row.top < newButton.bottom) 0f else 1f
        newButton.animate().scaleX(size).scaleY(size).setDuration(120).start()
    }

    override fun onSwipeButton(position: Int, action: SwipeAction) {
        val chat = adapter.currentList.getOrNull(position) ?: return
        val ids = listOf(chat.id)
        when (action) {
            SwipeAction.NOTHING -> Unit
            SwipeAction.READ -> { app.repository.markRead(ids); showToast("Marked as read") }
            SwipeAction.PIN -> { app.repository.setPinned(ids, !chat.isPinned); showToast(if (chat.isPinned) "Unpinned" else "Pinned") }
            SwipeAction.MUTE -> { app.repository.setMuted(ids, !chat.isMuted); showToast(if (chat.isMuted) "Unmuted" else "Muted") }
            SwipeAction.CALL -> {
                val number = chat.addressKey.takeIf { !chat.isGroup && it.isNotEmpty() && '@' !in it }
                if (number == null) showToast("No single number to call here") else openSafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
            }
            SwipeAction.DELETE -> deleteUnlocked(ids) // it took two steps already, and it can be undone
        }
    }

    private fun toggle(conversation: Conversation) =
        select(if (conversation.id in selected) selected - conversation.id else selected + conversation.id)

    private fun select(ids: Collection<String>) {
        val chosen = ids.toList()
        selected.clear()
        selected += chosen
        adapter.notifyDataSetChanged()
        showSelectionBar()
    }

    /** Each button does the opposite once every selected chat already has it. */
    private fun showSelectionBar() {
        val chats = adapter.currentList.filter { it.id in selected }
        val pin = !chats.all { it.isPinned }
        val mute = !chats.all { it.isMuted }
        val turnOff = !chats.all { it.syncState == SyncState.OFF }
        fun action(icon: Int, name: String, done: String, change: (List<String>) -> Unit) = BarAction(icon, name) {
            change(chats.map { it.id })
            select(emptyList())
            showToast(done)
        }
        val repository = app.repository
        selectionBar.show(
            selected.size, { select(adapter.currentList.map { it.id }) },
            listOf(
                action(R.drawable.ic_pin, if (pin) "Pin" else "Unpin", if (pin) "Pinned" else "Unpinned") { repository.setPinned(it, pin) },
                action(R.drawable.ic_mute, if (mute) "Mute" else "Unmute", if (mute) "Muted" else "Unmuted") { repository.setMuted(it, mute) },
                BarAction(R.drawable.ic_delete, "Delete") { confirmDelete(chats.map { it.id }) },
                BarAction(R.drawable.ic_more, "More") {
                    val lock = !chats.all { it.isPrivate }
                    val isSpam = chats.all { it.isSpam }
                    val more = listOfNotNull(
                        chats.singleOrNull()?.let { chat -> BarAction(R.drawable.ic_new, "Rename") { renameChat(chat) { select(emptyList()) } } },
                        BarAction(R.drawable.ic_folder, "Folders") { chooseFolders(chats) { select(emptyList()) } },
                        if (chats.any { it.needsReply }) action(R.drawable.ic_done, "No reply needed", "Taken off Needs reply", repository::setNoReplyNeeded) else null,
                        BarAction(R.drawable.ic_lock, if (lock) "Lock" else "Remove the lock") { changeLock(chats.map { it.id }, lock) { select(emptyList()) } },
                        action(R.drawable.ic_mark_read, "Mark as read", "Marked as read", repository::markRead),
                        if (turnOff) action(R.drawable.ic_sync_off, "Don't sync", "Sync is off") { repository.setSyncOff(it, true) }
                        else action(R.drawable.ic_sync, "Sync", "Sync is on") { repository.setSyncOff(it, false) },
                        if (isSpam) action(R.drawable.ic_done, "Not spam", "Not spam anymore") { repository.setSpamChoice(it, SpamChoice.NOT_SPAM) }
                        else action(R.drawable.ic_block, "Spam", "Moved to Spam") { repository.setSpamChoice(it, SpamChoice.SPAM) },
                        action(R.drawable.ic_block, "Blocklist", "Blocklisted in this app") { repository.setBlocked(it, true) },
                    )
                    showMenu(more)
                },
            ),
        )
    }

    private fun deleteUnlocked(ids: List<String>) = app.repository.load({ store -> ids.filter(store::hasLockedMessages) }) { locked ->
        val gone = ids - locked.toSet()
        if (gone.isNotEmpty()) app.repository.deleteChats(gone).let { undo -> showToast(if (gone.size == 1) "Chat deleted" else "${gone.size} chats deleted", "UNDO", undo) }
        if (locked.isNotEmpty()) showToast("${locked.size} not deleted: unlock their locked messages first")
        select(emptyList())
    }

    private fun confirmDelete(ids: List<String>) {
        val text = "All messages, photos and files in it go to the trash. " + inTrash()
        confirm(if (ids.size == 1) "Delete this chat?" else "Delete ${ids.size} chats?", text, "Delete") { deleteUnlocked(ids) }
    }

    override fun onStart() {
        super.onStart()
        adapter.notifyDataSetChanged() // contact colours may have changed
        app.repository.addListener(this)
        app.repository.onScreenShown(null)
        app.repository.checkHealth()
        askForSending()
        app.repository.importHistory()
        app.contacts.refresh(onRead = ::colorContacts) { adapter.notifyDataSetChanged() }
        onDataChanged()
    }

    private fun colorContacts() {
        if (!app.settings.colorsContacts) return
        val before = app.settings.version
        app.repository.load(::findContactColors) { if (before != app.settings.version && hasWindowFocus()) recreate() }
    }

    /** Not in onStart: during a back swipe Android already starts this screen while the settings are still in front. */
    override fun onResume() {
        super.onResume()
        if (shownVersion != app.settings.version) recreate()
    }

    /** Belongs to what was already allowed for reading, so Android normally grants it without asking. */
    private fun askForSending() {
        if (!app.repository.canImportHistory() || app.repository.canUsePhone || wasAskedForSending) return
        wasAskedForSending = true
        requestPermissions(SEND_PERMISSIONS, SEND_REQUEST)
    }

    private fun askForHistory() {
        if (!app.repository.canImportHistory()) {
            requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // Once is enough here. The send button's menu explains it again when SMS is picked.
        if (code == SEND_REQUEST && results.isNotEmpty() && !app.repository.canUsePhone && !app.settings.wasSmsRefusalShown) {
            app.settings.wasSmsRefusalShown = true
            explainSmsRefused()
        }
        app.repository.importHistory()
        onDataChanged()
    }

    override fun onStop() {
        stopSpin()
        app.repository.removeListener(this)
        app.repository.onScreenHidden(null)
        super.onStop()
    }

    override fun onDataChanged() {
        val connection = app.repository.connection
        val isQuiet = connection.state in QUIET // the sync button shows these
        showSync()
        val problem = app.repository.bridgeProblem
        bridgeBanner.show(problem)
        val progress = app.repository.progress
        progressBar.visibility = if (progress == null) View.GONE else View.VISIBLE
        progressBar.progress = progress?.percent ?: 0
        statusText.text = when {
            progress != null -> progress.label
            problem != null -> ""
            !app.repository.isPaired -> "Not connected. Tap here to turn on sending and RCS."
            isQuiet -> app.repository.finishedNote
            else -> connection.state.label
        }
        statusText.visibility = if (statusText.text.isEmpty()) View.GONE else View.VISIBLE
        app.repository.load({ app.repository.sorter.sort(it.conversations()) }) { chats ->
            allChats = chats
            showChats()
        }
    }

    private fun showChats(isOtherFilter: Boolean = false) {
        reachHeader?.show(allChats.count { it.isUnread && !it.isSpam }, app.repository.syncLine.text)
        chips.show(chipsNow(), filter)
        val chats = allChats.filter { filter.fits(it, app.settings.keepCodesOut && app.settings.showFolders) }
        val topRow = if (reachHeader == null) 0 else 1
        val layout = list.layoutManager as LinearLayoutManager
        // At the top of the list, a chat that moves up must come into view instead of ending up above the screen.
        val wasAtTop = list.scrollState == RecyclerView.SCROLL_STATE_IDLE && layout.findFirstCompletelyVisibleItemPosition() == topRow
        val newestChanged = chats.firstOrNull()?.id != adapter.currentList.firstOrNull()?.id
        adapter.submitList(chats) {
            if (wasAtTop && newestChanged || isOtherFilter && layout.findFirstVisibleItemPosition() > topRow) layout.scrollToPositionWithOffset(topRow, 0)
            // A selected chat can disappear, for example when it is matched to its live version.
            if (selected.isNotEmpty() && selected.retainAll(chats.mapTo(HashSet()) { it.id })) showSelectionBar()
        }
        emptyText.visibility = if (chats.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = emptyLine()
        emptyText.isClickable = allChats.isEmpty() // it lies over the folders
    }

    private companion object {
        private const val SEND_REQUEST = 2
        private const val FILTER = "filter"
        private var wasAskedForSending = false // once each time the app starts
        val QUIET = setOf(ConnectionState.CONNECTED, ConnectionState.IDLE, ConnectionState.CONNECTING, ConnectionState.PAIRED)
    }
}

private class ConversationAdapter(
    private val palette: Palette,
    private val settings: AppSettings,
    private val contacts: ContactBook,
    private val avatars: Avatars,
    private val thumbnails: Thumbnails,
    private val selected: Set<String>,
    private val onLongPress: (Conversation) -> Unit,
    private val onTap: (Conversation) -> Unit,
) : ListAdapter<Conversation, ConversationAdapter.Row>(Differ) {
    class Row(root: View, val avatar: TextView, val name: TextView, val time: TextView, val preview: TextView, val rcs: TextView, val marks: List<ImageView>, val picture: ImageView) :
        RecyclerView.ViewHolder(root)

    private val density = settings.listDensity
    private val pictureDp = density.rowDp - 28

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row = with(parent.context) {
        val avatar = label("", 18, -1).apply { gravity = Gravity.CENTER }
        val name = label("", 17, palette.text, singleLine = true)
        val time = label("", 12, palette.dimText)
        val preview = label("", 14, palette.dimText, singleLine = density.previewLines == 1).apply { maxLines = density.previewLines; ellipsize = TextUtils.TruncateAt.END }
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = roundedShape(palette.surface, dp(8).toFloat()); clipToOutline = true }
        val rcs = label("RCS", 9, palette.dimText).apply {
            background = roundedShape(0, dp(3).toFloat()).apply { setStroke(dp(1), palette.dimText) }
            setPadding(dp(3), 0, dp(3), 0)
        }
        val marks = List(4) { ImageView(this).apply { imageTintList = ColorStateList.valueOf(palette.dimText) } }
        val root = row().apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, dp(density.rowDp))
            setPadding(dp(16), 0, dp(16), 0)
            background = rippleRow(palette)
            addView(avatar, LinearLayout.LayoutParams(dp(density.circleDp), dp(density.circleDp)))
            addView(column().apply {
                setPadding(dp(16), 0, 0, 0)
                addView(row().apply { addView(name, stretch()); addView(time) })
                addView(row().apply {
                    addView(preview, stretch())
                    addView(rcs, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
                    marks.forEach { addView(it, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) }) }
                })
            }, stretch())
            addView(picture, LinearLayout.LayoutParams(dp(pictureDp), dp(pictureDp)).apply { marginStart = dp(12) })
        }
        Row(root, avatar, name, time, preview, rcs, marks, picture).also { row ->
            fun chat() = row.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let(::getItem)
            root.setOnClickListener { chat()?.let(onTap) }
            root.setOnLongClickListener { chat()?.let(onLongPress); true }
        }
    }

    override fun onBindViewHolder(row: Row, position: Int) {
        val conversation = getItem(position)
        val color = settings.avatarColor(conversation.id, conversation.name)
        val isSelected = conversation.id in selected
        row.itemView.background = if (isSelected) ColorDrawable(palette.selectedColor()) else rippleRow(palette)
        avatars.show(row.avatar, conversation.name, color, contacts.find(conversation.addressKey).takeIf { !conversation.isGroup })
        if (isSelected) row.avatar.apply {
            tag = null // a picture still loading must not replace the tick
            text = "\u2713"
            setTextColor(readableTextColor(color))
            background = ovalShape(color)
        }
        row.name.text = conversation.name.ifEmpty { "Unknown" }
        row.time.text = shortTime(conversation.lastMessageAt, System.currentTimeMillis())
        row.preview.text = if (conversation.isPrivate) "Locked" else if (conversation.draft.isNotEmpty()) "Draft: ${conversation.draft}" else conversation.preview.ifEmpty { "Attachment" }
        val newest = conversation.newestPicture?.takeIf { conversation.draft.isEmpty() }
        row.picture.visibility = if (newest == null) View.GONE else View.VISIBLE
        row.picture.setImageDrawable(null)
        if (newest == null) row.picture.tag = null else thumbnails.show(newest, row.picture, row.picture.context.dp(pictureDp))
        row.rcs.visibility = if (conversation.isRcs && settings.markRcsChats) View.VISIBLE else View.GONE
        val (lockMark, pinMark, muteMark, syncMark) = row.marks
        lockMark.showIf(conversation.isPrivate, R.drawable.ic_lock, "Locked")
        pinMark.showIf(conversation.isPinned, R.drawable.ic_pin, "Pinned")
        muteMark.showIf(conversation.isMuted, R.drawable.ic_mute, "Muted")
        val syncIcon = when (conversation.syncState) {
            SyncState.SAVED -> R.drawable.ic_saved
            SyncState.PENDING -> R.drawable.ic_sync
            SyncState.OFF -> R.drawable.ic_sync_off
        }
        syncMark.showIf(true, syncIcon, conversation.syncState.label)
        val weight = Typeface.create(settings.typeface(), if (conversation.isUnread) Typeface.BOLD else Typeface.NORMAL)
        row.name.typeface = weight
        row.preview.typeface = weight
        row.preview.setTextColor(if (conversation.isUnread) palette.text else palette.dimText)
        row.time.setTextColor(if (conversation.isUnread) visibleOn(palette.accent, palette.background) else palette.dimText)
    }

    private fun ImageView.showIf(isShown: Boolean, icon: Int, description: String) {
        visibility = if (isShown) View.VISIBLE else View.GONE
        if (!isShown) return
        setImageResource(icon)
        contentDescription = description
    }

    private object Differ : DiffUtil.ItemCallback<Conversation>() {
        override fun areItemsTheSame(old: Conversation, new: Conversation) = old.id == new.id
        override fun areContentsTheSame(old: Conversation, new: Conversation) = old == new
    }
}
