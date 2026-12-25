package app.rcstext.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.telephony.SmsMessage
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.notify.playReceivedSound
import app.rcstext.data.membersOf
import app.rcstext.data.MessageRepository
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.model.Conversation
import app.rcstext.model.DeliveryStatus
import app.rcstext.model.Message
import app.rcstext.model.MessagePart
import app.rcstext.model.Quote
import app.rcstext.model.parts
import app.rcstext.model.picked
import app.rcstext.model.pickedFrom
import app.rcstext.model.SimChoice
import app.rcstext.utils.SendWay
import app.rcstext.utils.copyText
import app.rcstext.utils.countArrivals
import app.rcstext.utils.readableTextColor
import app.rcstext.utils.findCode
import app.rcstext.utils.visibleOn
import app.rcstext.utils.EventLog
import app.rcstext.utils.foldReactions
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import app.rcstext.utils.startOfDay
import app.rcstext.utils.textPercent
import app.rcstext.utils.withQuote

open class ThreadActivity : Activity(), MessageRepository.Listener, MessageTaps, ShowsChat {
    override val shownChatId: String? get() = conversationId
    private lateinit var conversationId: String
    private lateinit var palette: Palette
    private lateinit var adapter: MessageAdapter
    private lateinit var list: RecyclerView
    private lateinit var scrollHelp: ScrollHelp
    private lateinit var lockCover: LockCover
    private var isStarted = false
    private var isShowing = false
    private lateinit var input: EditText
    private lateinit var sendButton: ImageView
    private lateinit var plusButton: ImageView
    private lateinit var typeLabel: TextView
    private lateinit var typeButton: View
    private lateinit var counter: TextView
    private lateinit var titleText: TextView
    private lateinit var avatar: TextView
    private lateinit var selectionBar: SelectionBar
    private lateinit var popup: MessagePopup
    private lateinit var photoPanel: PhotoPanel
    private lateinit var strip: AttachedStrip
    private lateinit var replyStrip: ReplyStrip
    private lateinit var replyChips: ReplyChips
    private lateinit var pinBar: PinBar
    private lateinit var keyboardRoom: KeyboardRoom
    private val refreshPins = Runnable { if (isShowing) onDataChanged() }
    private lateinit var typingDots: TypingDots
    private val typing = TypingReporter { app.repository.setTyping(conversationId, it) }
    private lateinit var simChip: SimChip
    private lateinit var simWarning: SimWarning
    private lateinit var bridgeBanner: BridgeBanner
    private var simChoice = SimChoice(null, null)
    private val actions = MessageActions(this)
    private val selected = LinkedHashSet<MessagePart>()
    private var shownVersion = 0
    private var chat: Conversation? = null
    private var isDraftLoaded = false
    private var cameraFile: File? = null
    private var recording: VoiceRecorder? = null
    private var cropping: PickedFile? = null
    private var jumpTo: String? = null
    private var wantedWay: SendWay? = null // until Android has allowed it
    private var addressKey = ""
    private var messageLimit = PAGE_SIZE
    private var shownCount = 0

    private val isNotes: Boolean get() = conversationId == Conversation.NOTES_ID
    private val canSend: Boolean get() = chat?.let { !it.isReadOnly && (!it.isImported || app.repository.canUsePhone) } == true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        conversationId = intent.getStringExtra(EXTRA_CONVERSATION) ?: return finish()
        shownVersion = app.settings.version
        val base = currentPalette()
        val contactColor = app.settings.contactColor(conversationId)
        palette = if (contactColor == 0) base else base.copy(accent = contactColor)
        popup = MessagePopup(this, palette)
        val thumbnails = Thumbnails(this)
        val bubbles = app.settings.bubbleColors(conversationId, base)
        typingDots = TypingDots(this, bubbles.received, bubbles.receivedText).apply { visibility = View.GONE }
        // Grey is hard to read on a picture.
        val hasPicture = app.settings.chatWallpaper(conversationId).let { it > 0 || it == 0L && app.settings.wallpaperSince != 0L }
        adapter = MessageAdapter(if (hasPicture) palette.copy(dimText = palette.text) else palette, bubbles, app.settings, app.repository.sims, thumbnails, selected, this)
        list = messageList()
        scrollHelp = ScrollHelp(this, palette, list, adapter, ::chooseDate)
        counter = label("", 11, palette.dimText).apply {
            gravity = Gravity.END
            setPadding(0, 0, dp(20), 0)
            visibility = View.GONE
        }
        strip = AttachedStrip(this, palette, thumbnails, ::crop) { photoPanel.refreshChosen(); showSendButton() }
        photoPanel = PhotoPanel(this, palette, panelButtons(), chosen = { strip.picked.map { it.source } }, onTap = ::togglePhoto)
        replyChips = ReplyChips(this, palette, ::insertText)
        replyStrip = ReplyStrip(this, palette, thumbnails, ::showChips)
        pinBar = PinBar(this, palette) { jumpTo = it.id; onDataChanged() }
        simChip = SimChip(this, ::openSims)
        simWarning = SimWarning(this, ::openSims)
        bridgeBanner = BridgeBanner(this)
        val composer = composer()
        val content = column().apply {
            addView(pinBar.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(scrollHelp.view, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(typingDots, LinearLayout.LayoutParams(dp(58), dp(32)).apply { setMargins(dp(14), 0, 0, dp(6)) })
            addView(replyChips.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(replyStrip.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(strip.view)
            addView(counter, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(bridgeBanner.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(simWarning.view, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(composer)
            addView(photoPanel.view, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        strip.show()
        jumpTo = intent.getStringExtra(EXTRA_MESSAGE)
        selectionBar = SelectionBar(this, palette, header()) { select(emptyList()) }
        keyboardRoom = setScreen(palette, selectionBar.view, content, list)
        keyboardRoom.panelHeight = { if (photoPanel.isOpen) photoPanel.view.height else 0 }
        lockCover = LockCover(this, conversationId, ::startShowing)
        if (savedInstanceState == null) receiveShared()
        fileThread.execute {
            val picture = loadChatWallpaper(this, conversationId, palette.background) ?: return@execute
            runOnUiThread { list.background = picture }
        }
    }

    private fun messageList() = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(context).apply { stackFromEnd = true }
        itemAnimator = null
        clipToPadding = false
        setPadding(dp(6), dp(8), dp(6), dp(8))
        this.adapter = this@ThreadActivity.adapter
        addItemDecoration(SelectionMarks(context, palette, selected, { this@ThreadActivity.adapter.partViews(it) }))
        TimePull(context, palette, this@ThreadActivity.adapter) { selected.isEmpty() }.attachTo(this)
        ReplyPull(context, palette, this@ThreadActivity.adapter, { selected.isEmpty() && canReplyTo(it) }, ::startReply).attachTo(this)
        addOnItemTouchListener(PinchToResize(context, { this@ThreadActivity.adapter.textSize }, {
            this@ThreadActivity.adapter.textSize = it
            input.textSize = it.toFloat()
            scrollHelp.showZoom(textPercent(it))
        }, ::keepTextSize))
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
                val first = (view.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                if (dy < 0 && first in 0..LOAD_AHEAD) loadOlder()
            }
        })
    }

    /** This screen has the new size already, so it needn't be drawn again for it. */
    private fun keepTextSize() {
        if (adapter.textSize == app.settings.textSizeSp) return
        val isUpToDate = shownVersion == app.settings.version
        app.settings.textSizeSp = adapter.textSize
        // The version goes up in a call Android has already put in line.
        if (isUpToDate) list.post { shownVersion = app.settings.version }
    }

    /** Back, picture, name and SIM; the name and the arrow both open the chat's own page. */
    private fun header(): View = row().apply {
        avatar = label("", 15, palette.onAccent).apply { gravity = Gravity.CENTER }
        titleText = label("", 20, palette.onAccent, singleLine = true).apply { setPadding(dp(14), 0, 0, 0) }
        addView(iconButton(R.drawable.ic_back, "Back", palette.onAccent) { goBack() }, LinearLayout.LayoutParams(dp(44), MATCH))
        addView(row().apply {
            background = rippleRow(palette.copy(accent = palette.onAccent))
            addView(avatar, LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(titleText, stretch())
            contentDescription = "Chat details"
            setOnClickListener { openDetails() }
            setOnLongClickListener { chat?.let { shown -> showChatActions(shown, ::onDataChanged) }; true }
        }, LinearLayout.LayoutParams(0, MATCH, 1f))
        addView(simChip.view, LinearLayout.LayoutParams(WRAP, dp(28)).apply { marginStart = dp(8) })
        addView(iconButton(R.drawable.ic_expand, "Open chat details", palette.onAccent, ::openDetails), LinearLayout.LayoutParams(dp(48), MATCH))
    }

    private fun openDetails() {
        startForResult(ChatInfoActivity.intent(this, conversationId), CHAT_INFO)
        noTransition()
    }

    private fun chooseDate() {
        val shown = adapter.currentList.getOrNull((list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition())
        val start = Instant.ofEpochMilli(shown?.sentAt ?: System.currentTimeMillis()).atZone(ZoneId.systemDefault()).toLocalDate()
        app.repository.load({ it.daysWithMessages(conversationId) }) { days ->
            if (!isDestroyed) chooseDay(days, start) { day ->
                app.repository.load({ it.firstMessageSince(conversationId, startOfDay(day)) }) { id -> jumpTo = id; onDataChanged() }
            }
        }
    }

    /** From an alert there is no chat list behind this screen yet. */
    private fun goBack() {
        if (isTaskRoot && !isLaunchedFromBubble) startActivity(Intent(this, ChatListActivity::class.java))
        finish()
    }

    override fun onStart() {
        super.onStart()
        isStarted = true
        if (!lockCover.isClosed()) startShowing()
    }

    /** Not while the chat is locked: it would count as read, and its alert would go away. */
    private fun startShowing() {
        if (isShowing || !isStarted) return
        isShowing = true
        app.repository.addListener(this)
        app.repository.onScreenShown(conversationId)
        app.repository.sims.refresh()
        onDataChanged()
    }

    /** Not in onStart: the chat is never hidden behind its see-through details page. */
    override fun onResume() {
        super.onResume()
        // Picked files would be lost, so then the new look waits.
        if (shownVersion != app.settings.version && strip.isEmpty) recreate()
    }

    override fun onDestroy() {
        if (isFinishing) ReadAloud.stop()
        super.onDestroy()
    }

    override fun onStop() {
        isStarted = false
        recording?.finish(isKept = true)
        if (isShowing) stopShowing()
        super.onStop()
    }

    private fun stopShowing() {
        list.removeCallbacks(refreshPins)
        isShowing = false
        typing.stop()
        popup.close()
        app.repository.removeListener(this)
        if (isDraftLoaded && input.text.toString() != chat?.draft) app.repository.setDraft(conversationId, input.text.toString())
        app.repository.onScreenHidden(conversationId)
    }

    /** Shows more of the local history, and asks Google Messages for older RCS messages. */
    private fun loadOlder() {
        app.repository.loadOlderMessages(conversationId)
        if (shownCount < messageLimit) return
        messageLimit += PAGE_SIZE
        onDataChanged()
    }

    private fun openSims() = if (app.repository.sims.canRead()) changeSim() else askForSims()

    private fun changeSim() = chooseChatSim(conversationId, simChoice.wanted, ::showSim)

    private fun showSim() = app.repository.loadSim(conversationId) { choice ->
        simChoice = choice
        drawSim()
    }

    /** The SIM and the chat are loaded separately, and either can come first. */
    private fun drawSim() {
        simChip.show(simChoice, app.repository.sims.all.size, canSend && !isNotes)
        simWarning.show(simChoice, canSend && !isNotes)
        showSendButton()
    }

    override fun onDataChanged() {
        showSim()
        bridgeBanner.show(app.repository.bridgeProblem.takeIf { !isNotes })
        typingDots.visibility = if (app.repository.isTyping(conversationId)) View.VISIBLE else View.GONE
        app.repository.load({ it.conversation(conversationId) ?: it.liveConversationFor(addressKey) }) { conversation ->
            when {
                conversation == null -> Unit
                conversation.id == conversationId -> showConversation(conversation)
                !isFinishing -> { // this imported chat was just matched to its live version
                    startActivity(intent(this, conversation.id))
                    finish()
                }
            }
        }
        app.repository.load({ it.pins(conversationId, System.currentTimeMillis()) }) { pins ->
            pinBar.show(pins)
            list.removeCallbacks(refreshPins)
            pins.filter { it.until > 0 }.minOfOrNull { it.until }?.let { list.postDelayed(refreshPins, (it - System.currentTimeMillis()).coerceAtLeast(0) + 500) }
        }
        app.repository.load({ store ->
            // Coming from search: load far enough back to include that message.
            jumpTo?.let(store::message)?.let { messageLimit = maxOf(messageLimit, store.countSince(conversationId, it.sentAt) + LOAD_AHEAD * 2) }
            val stored = store.messages(conversationId, messageLimit)
            val group = store.conversation(conversationId)?.takeIf { it.isGroup }
            Triple(stored.size, foldReactions(stored, group != null), group?.let { membersOf(it, store) }.orEmpty())
        }) { (storedCount, messages, members) ->
            adapter.setMembers(members)
            shownCount = storedCount
            val wasAtBottom = !list.canScrollVertically(1)
            val before = adapter.currentList.lastOrNull()?.sentAt ?: Long.MAX_VALUE
            val newestChanged = messages.lastOrNull()?.id != adapter.currentList.lastOrNull()?.id
            if (app.settings.playReceivedSound && messages.lastOrNull()?.let { it.isIncoming && it.sentAt > before } == true && newestChanged) playReceivedSound(this)
            val arrivals = if (app.settings.smoothMotion && jumpTo == null) countArrivals(adapter.currentList, messages) else 0
            replyChips.follow(messages.takeIf { canSend && !isNotes }.orEmpty())
            showChips()
            adapter.submitList(messages) {
                // A sent message gets a new id once Google has it.
                if (selected.isNotEmpty() && selected.retainAll(messages.flatMapTo(HashSet()) { it.parts() })) showSelectionBar()
                val target = jumpTo?.let { id -> messages.indexOfFirst { shown -> shown.id == id || shown.reactionTexts.any { it.id == id } } } ?: -1
                if (target >= 0) {
                    jumpTo = null
                    list.stopScroll()
                    (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(target, dp(80))
                    if (app.settings.smoothMotion) list.pointOut(target, adapter)
                } else if (newestChanged && (wasAtBottom || messages.lastOrNull()?.isIncoming == false)) {
                    list.scrollToPosition(messages.size - 1)
                    list.slideInNewest(arrivals, adapter)
                } else if (newestChanged) scrollHelp.noteNew(messages.takeLastWhile { it.sentAt > before }.count { it.isIncoming })
            }
        }
    }

    private fun showConversation(conversation: Conversation) {
        addressKey = conversation.addressKey
        chat = conversation
        if (!isDraftLoaded) {
            isDraftLoaded = true
            if (input.text.isEmpty() && conversation.draft.isNotEmpty()) {
                input.setText(conversation.draft)
                input.setSelection(input.text.length)
            }
        }
        val name = conversation.name.ifEmpty { "Unknown" }
        titleText.text = name
        app.avatars.show(avatar, name, app.settings.avatarColor(conversation.id, name), app.contacts.find(addressKey).takeIf { !conversation.isGroup }, palette.accent, groupSize = conversation.groupSize)
        input.hint = when {
            conversation.isNotes -> "Write a note"
            conversation.isImported && !canSend -> if (app.repository.isPaired) "Not matched to Google Messages yet" else "Connect to Google Messages to reply"
            conversation.isReadOnly -> "You can't reply to this chat"
            app.settings.sendsSeparately(conversation) -> "Message each person"
            else -> "Message $name"
        }
        typeButton.visibility = if (isNotes) View.GONE else View.VISIBLE
        showType()
        input.isEnabled = canSend
        plusButton.isEnabled = canSend
        adapter.setGroup(conversation.isGroup)
        drawSim()
        if (!isLaunchedFromBubble) app.notifier.dismiss(conversation) // that would close the bubble this is in
    }

    private fun composer(): View = row().apply {
        val isPill = app.settings.pillTextField
        setPadding(dp(2), dp(2), dp(2), dp(4))
        input = EditText(context).apply {
            textSize = app.settings.textSizeSp.toFloat()
            typeface = app.settings.typeface()
            setTextColor(palette.text)
            setHintTextColor(palette.dimText)
            background = null
            setPadding(dp(4), dp(10), dp(4), dp(10))
            maxLines = 6
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            if (app.settings.sendWithEnter) {
                // Keyboards only offer a Send key when the field isn't marked multi-line, but long text should still wrap.
                setRawInputType(inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE.inv())
                imeOptions = EditorInfo.IME_ACTION_SEND
                setOnEditorActionListener { _, action, _ -> (action == EditorInfo.IME_ACTION_SEND).also { if (it) sendTypedText() } }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable) {
                    showCounter(text.toString())
                    showSendButton()
                    showChips()
                    if (hasFocus()) typing.onTyped(isEmpty = text.isBlank()) // a draft being put back isn't typing
                }
            })
            openKeyboardOnlyOnTap()
            setOnClickListener { panelToKeyboard() }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) panelToKeyboard() }
            // GIFs, stickers and pictures from the keyboard, and pasted pictures.
            setOnReceiveContentListener(arrayOf("image/*", "video/*")) { _, content ->
                val uris = List(content.clip.itemCount) { content.clip.getItemAt(it).uri }.filterNotNull()
                attachCopies(uris)
                if (uris.isEmpty()) content else null // plain text is left to the text field itself
            }
        }
        plusButton = iconButton(R.drawable.ic_attach, "Add photos and more", palette.text) {
            if (photoPanel.isOpen) showKeyboard() else { hideKeyboard(); photoPanel.open() }
        }
        typeLabel = label("", 11, palette.dimText).apply {
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(2), dp(5), dp(2))
        }
        typeButton = FrameLayout(context).apply {
            contentDescription = "Choose RCS, SMS or MMS"
            setPadding(dp(6), 0, dp(4), 0)
            addView(typeLabel, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            setOnClickListener { chooseSendWay() }
        }
        sendButton = iconButton(R.drawable.ic_send, "Send, hold to send later", palette.dimText) { sendTypedText() }.apply {
            setOnLongClickListener { if (!isNotes) chooseSendTime(::sendTypedText); true }
        }
        val field = if (isPill) row().apply { background = roundedShape(palette.surface, dp(24).toFloat()); elevation = dp(3).toFloat() } else this
        field.addView(plusButton, LinearLayout.LayoutParams(dp(46), dp(46)))
        field.addView(input, stretch())
        field.addView(typeButton, LinearLayout.LayoutParams(WRAP, dp(46)))
        if (isPill) {
            setPadding(dp(8), dp(4), dp(8), dp(8))
            clipToPadding = false
            field.setPadding(0, dp(1), dp(8), dp(1))
            addView(field, stretch().apply { marginEnd = dp(8) })
            sendButton.elevation = dp(3).toFloat()
        }
        addView(sendButton, LinearLayout.LayoutParams(dp(if (isPill) 48 else 50), dp(if (isPill) 48 else 46)))
    }

    /** Filled in when the user fixed it, only outlined when it is picked automatically. */
    private fun showType() {
        val shown = chat ?: return
        val way = app.settings.sendWay(conversationId)
        val hasFiles = !strip.isEmpty || shown.isGroup
        val isFixed = way != SendWay.AUTO
        typeLabel.text = when {
            app.settings.sendsSeparately(shown) -> SendWay.EACH.shortLabel
            way == SendWay.SMS && hasFiles -> "MMS"
            isFixed -> way.shortLabel
            shown.isRcs -> "RCS"
            else -> if (hasFiles) "MMS" else "SMS"
        }
        typeLabel.background = roundedShape(if (isFixed) palette.highlight else 0, dp(4).toFloat()).apply { setStroke(dp(1), if (isFixed) palette.highlight else palette.dimText) }
        typeLabel.setTextColor(if (isFixed) readableTextColor(palette.highlight) else palette.dimText)
    }

    private fun chooseSendWay() {
        val shown = chat?.takeIf { canSend } ?: return
        val ways = SendWay.entries.filter {
            when (it) {
                SendWay.AUTO -> true
                SendWay.RCS -> shown.isRcs
                SendWay.SMS -> !shown.isGroup
                SendWay.MMS -> true
                SendWay.EACH -> shown.isGroup
            }
        }
        choose("Send this chat as", ways.map { it.label }, ways.indexOf(app.settings.sendWay(conversationId))) {
            if ((ways[it].isByPhone || ways[it] == SendWay.EACH) && !app.repository.canUsePhone) {
                wantedWay = ways[it]
                requestPermissions(SEND_PERMISSIONS, SEND_PERMISSION_REQUEST)
            } else useSendWay(ways[it])
        }
    }

    private fun useSendWay(way: SendWay) {
        app.settings.setSendWay(conversationId, way)
        wantedWay = null
        chat?.let(::showConversation)
        replyStrip.target?.let(::showReply)
        showType()
    }

    private fun showSendButton() {
        showType()
        val isReady = canSend && (input.text.isNotBlank() || !strip.isEmpty)
        sendButton.isEnabled = isReady
        val color = if (isReady) sendColor() else palette.dimText
        val isPill = app.settings.pillTextField
        if (isPill) sendButton.background = ovalShape(if (isReady) color else palette.surface)
        sendButton.imageTintList = android.content.res.ColorStateList.valueOf(if (isPill && isReady) readableTextColor(color) else color)
    }

    /** Only while nothing has been written or picked. */
    private fun showChips() = replyChips.setWanted(input.text.isEmpty() && strip.isEmpty && replyStrip.target == null)

    /** The user's own choice, or the color of the SIM it leaves from, or the chat's. */
    private fun sendColor(): Int {
        val simColor = simChoice.sim?.takeIf { !isNotes && app.repository.sims.all.size > 1 }?.let(app.settings::simBubbleColor) ?: 0
        return visibleOn(listOf(app.settings.sendButtonColor, simColor, palette.accent).first { it != 0 }, palette.background)
    }

    private fun keyboard() = getSystemService(InputMethodManager::class.java)
    private fun hideKeyboard() { keyboard().hideSoftInputFromWindow(input.windowToken, 0); input.clearFocus() }
    private fun panelToKeyboard() { if (photoPanel.isOpen) { keyboardRoom.hold(); photoPanel.close() } }
    private fun showKeyboard() { panelToKeyboard(); input.requestFocus(); keyboard().showSoftInput(input, 0) }

    /** The SIM is looked at again at the moment of sending. When it is gone, the text stays where it is. */
    private fun sendTypedText(sendAt: Long = 0) {
        if (isNotes) return sendNow(0, 0)
        app.repository.sims.refresh()
        app.repository.loadSim(conversationId) { choice ->
            simChoice = choice
            if (choice.isBlocked && sendAt == 0L) showSimMissing(choice) { sendNow(sendAt, it.id) } else sendNow(sendAt, 0)
        }
    }

    /** [simId] 0 is the usual one for this chat. */
    private fun sendNow(sendAt: Long, simId: Int) {
        val text = input.text.toString().trim()
        if (!canSend || text.isEmpty() && strip.isEmpty) return
        if (strip.isStillCopying) return showToast("Still adding a file, try again in a moment")
        val signature = if (isNotes) "" else app.settings.signatureFor(conversationId)
        val answered = replyStrip.take()
        val isLinked = answered != null && linksReply(answered)
        val answer = if (answered == null || isLinked) text else withQuote(answered.previewText, text)
        val fullText = if (answer.isEmpty() || signature.isEmpty()) answer else "$answer\n$signature"
        val delayed = app.settings.sendDelayFor(conversationId).takeIf { it > 0 }?.let { System.currentTimeMillis() + it * 1000L } ?: 0
        input.text.clear()
        app.repository.send(conversationId, fullText, strip.take(), if (sendAt > 0) sendAt else delayed, simId, replyToId = answered?.id?.takeIf { isLinked }.orEmpty())
        photoPanel.close()
        if (app.settings.closeKeyboardAfterSending) hideKeyboard()
    }

    // ---- photos and files

    private fun panelButtons() = listOfNotNull(
        PanelButton(R.drawable.ic_album, "Albums") {
            startForResult(Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MAX_PICKED), PICK_FILES)
        },
        PanelButton(R.drawable.ic_camera, "Camera", ::takePhoto),
        PanelButton(R.drawable.ic_mic, "Voice", ::recordVoice),
        PanelButton(R.drawable.ic_template, "Templates") { chooseTemplate(::insertText) },
        PanelButton(R.drawable.ic_file, "File") {
            startForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true),
                PICK_FILES,
            )
        },
        PanelButton(R.drawable.ic_group, "Contact") { startForResult(Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI), PICK_CONTACT) },
        PanelButton(R.drawable.ic_schedule, "Later") {
            if (input.text.isBlank() && strip.isEmpty) showToast("Write something or pick a photo first") else chooseSendTime(::sendTypedText)
        }.takeIf { !isNotes },
    )

    /** Where the cursor is, with a space to what is there already. */
    private fun insertText(added: String) {
        val at = input.selectionStart.coerceAtLeast(0)
        val needsSpace = at > 0 && !input.text[at - 1].isWhitespace()
        input.text.insert(at, if (needsSpace) " $added" else added)
        showKeyboard()
    }

    private fun togglePhoto(photo: RecentPhoto) {
        val picked = strip.picked.firstOrNull { it.source == photo.uri }
        when {
            picked != null -> strip.remove(picked)
            strip.picked.size >= MAX_PICKED -> showToast("$MAX_PICKED at a time is the most")
            else -> attachCopies(listOf(photo.uri))
        }
    }

    private fun recordVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RECORD_REQUEST)
        // An MMS holds about 1 MB, five minutes of the smaller kind.
        val isMms = chat?.isRcs == false && !isNotes || app.settings.sendWay(conversationId).isByPhone
        recording = VoiceRecorder(this, if (isMms) 24_000 else 64_000) { file ->
            recording = null
            strip.add(PickedFile(null, sentAttachment(file, "audio/mp4", "Voice memo.m4a")))
        }.also { it.start() }
    }

    private fun takePhoto() {
        val file = File(mediaFolder(this).apply { mkdirs() }, "sent-${UUID.randomUUID()}.jpg")
        cameraFile = file
        val target = FileProvider.getUriForFile(this, "$packageName.files", file)
        startForResult(
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, target)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION), TAKE_PHOTO,
        )
    }

    private fun crop(item: PickedFile) {
        cropping = item
        startForResult(CropActivity.intent(this, item.file?.path ?: return), CROP)
    }

    @Suppress("DEPRECATION")
    private fun startForResult(target: Intent, code: Int) {
        try { startActivityForResult(target, code) } catch (_: ActivityNotFoundException) { showToast("No app can do this") }
    }

    @Deprecated("The replacement needs androidx.activity, which this app does without")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val isDone = resultCode == RESULT_OK
        when (requestCode) {
            TAKE_PHOTO -> cameraFile?.let { photo ->
                cameraFile = null
                if (isDone && photo.length() > 0) strip.add(PickedFile(null, sentAttachment(photo, "image/jpeg", photo.name))) else photo.delete()
            }
            PICK_FILES -> if (isDone && data != null) {
                attachCopies(data.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } } ?: listOfNotNull(data.data))
            }
            PICK_CONTACT -> data?.data?.takeIf { isDone }?.let(::attachContact)
            CROP -> data?.getStringExtra(CropActivity.EXTRA_FILE)?.let { useCropped(File(mediaFolder(this), it)) }
            // Done: the chat was deleted or blocklisted there.
            CHAT_INFO -> if (isDone) goBack() else if (resultCode == ChatInfoActivity.RESULT_GO_TO_DATE) chooseDate()
        }
    }

    private fun attachContact(contact: Uri) {
        val key = runCatching {
            contentResolver.query(contact, arrayOf(ContactsContract.Contacts.LOOKUP_KEY), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: return showToast("That contact couldn't be read")
        attachCopies(listOf(Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, Uri.encode(key))))
    }

    private fun useCropped(file: File) {
        val item = cropping?.takeIf { it in strip.picked } ?: return
        item.file?.let { File(mediaFolder(this), it.path).delete() }
        item.file = sentAttachment(file, if (file.extension == "png") "image/png" else "image/jpeg", item.file?.name ?: file.name)
        strip.show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == PhotoPanel.PERMISSION_REQUEST) photoPanel.load()
        if (code == MICROPHONE_REQUEST && results.isNotEmpty() && results[0] != PackageManager.PERMISSION_GRANTED) showToast("Without the microphone allowed, Android can't write out recordings")
        if (code == RECORD_REQUEST && results.isNotEmpty()) { if (results[0] == PackageManager.PERMISSION_GRANTED) recordVoice() else showToast("Allow the microphone to record voice memos") }
        if (code == SEND_PERMISSION_REQUEST && results.isNotEmpty()) {
            if (app.repository.canUsePhone) { wantedWay?.let(::useSendWay); app.repository.sendBlocked() } else { wantedWay = null; explainSmsRefused() }
        }
        if (code == SIM_PERMISSION_REQUEST) {
            // After two refusals Android no longer asks, so then its own page is the only way.
            if (!app.repository.sims.canRead() && !shouldShowRequestPermissionRationale(Manifest.permission.READ_PHONE_STATE)) showToast("Allow Phone for this app in Android's settings to see your SIMs")
            app.repository.sims.refresh()
            onDataChanged()
        }
    }

    /** Copied right away: permission to read the original can end, and the chat needs its own copy. */
    private fun attachCopies(uris: List<Uri>) = uris.forEach { uri ->
        val item = PickedFile(uri)
        strip.add(item)
        fileThread.execute {
            val copy = runCatching { copyPicked(uri) }.onFailure { EventLog.addError("attaching a file", it) }.getOrNull()
            runOnUiThread {
                item.file = copy
                when {
                    copy == null -> { strip.remove(item); showToast("That file couldn't be read") }
                    item !in strip.picked -> File(mediaFolder(this), copy.path).delete() // taken off again meanwhile
                    else -> strip.show()
                }
            }
        }
    }

    private fun copyPicked(uri: Uri): Attachment {
        val mime = contentResolver.getType(uri)?.replace("x-vcard", "vcard") ?: "application/octet-stream" // Google only knows the new name
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: if ("vcard" in mime) "vcf" else "bin"
        val file = File(mediaFolder(this).apply { mkdirs() }, "sent-${UUID.randomUUID()}.$extension")
        checkNotNull(contentResolver.openInputStream(uri)).use { input -> file.outputStream().use(input::copyTo) }
        return sentAttachment(file, mime, name)
    }

    private fun sentAttachment(file: File, mime: String, name: String) = Attachment(
        messageId = "", position = 0, mimeType = mime, name = name, size = file.length(),
        source = Attachment.SENT_FROM_HERE + file.name, path = file.name,
    )

    // ---- tapping, holding and selecting messages

    override fun onTap(message: Message, part: MessagePart, bubble: View) = when {
        selected.isNotEmpty() -> toggle(message, part)
        message.status == DeliveryStatus.SCHEDULED -> changeScheduled(message, bubble)
        message.isSystem -> Unit
        message.status == DeliveryStatus.NO_SIM -> decideHeld(message)
        message.status == DeliveryStatus.FAILED -> decideFailed(message)
        message.status == DeliveryStatus.NEEDS_SMS -> decideBlocked(message)
        else -> showPopup(message, bubble, part)
    }

    override fun onHold(message: Message, part: MessagePart?) = toggle(message, part)
    override fun onAttachment(message: Message, attachment: Attachment, picture: View) = openAttachment(attachment, picture)
    override fun onLink(url: String) = openLink(url)

    private fun decideFailed(message: Message) = showActions("Not sent", listOfNotNull(
        BarAction(R.drawable.ic_send, "Resend") { app.repository.retry(message.id) },
        BarAction(R.drawable.ic_message_line, phoneActionName(message)) { app.repository.sendAsSms(message.id) }.takeIf { canGoByPhone(message) },
        BarAction(R.drawable.ic_copy, "Copy") { actions.copy(listOf(message)) }.takeIf { message.text.isNotEmpty() },
        BarAction(R.drawable.ic_delete, "Delete") { actions.confirmDelete(listOf(message.picked())) {} },
    ))

    private fun decideBlocked(message: Message) = showActions("Waiting for SMS", listOfNotNull(
        BarAction(R.drawable.ic_message_line, "Allow SMS") { requestPermissions(SEND_PERMISSIONS, SEND_PERMISSION_REQUEST) },
        BarAction(R.drawable.ic_copy, "Copy") { actions.copy(listOf(message)) }.takeIf { message.text.isNotEmpty() },
        BarAction(R.drawable.ic_delete, "Delete") { actions.confirmDelete(listOf(message.picked())) {} },
    ))

    private fun canGoByPhone(message: Message) = message.canGoByPhone && !isNotes && app.repository.canUsePhone
    /** Offered in the chat a little sooner than the alert comes. */
    private fun canCopyAsSms(message: Message) = message.isUndeliveredRcs && !isNotes && chat?.isGroup == false && app.repository.canUsePhone && System.currentTimeMillis() - message.sentAt > SLOW_AFTER_MS
    private fun phoneActionName(message: Message) =
        if (message.attachments.isEmpty() && chat?.isGroup != true && app.settings.sendWay(conversationId) != SendWay.MMS) "Send as SMS" else "Send as MMS"

    private fun decideHeld(message: Message) {
        app.repository.sims.refresh()
        val sim = app.repository.sims.find(message.simId)
        val names = listOf(if (sim?.isAvailable == true) "Send from ${sim.name}" else "Try ${sim?.name ?: "the SIM"} again") +
            app.repository.sims.all.filter { it.isAvailable && it.id != message.simId }.map { "Send from ${it.name}" } + "Delete"
        val others = app.repository.sims.all.filter { it.isAvailable && it.id != message.simId }
        choose("Not sent", names, -1) { index ->
            when (index) {
                0 -> app.repository.retry(message.id)
                names.lastIndex -> actions.confirmDelete(listOf(message.picked())) {}
                else -> app.repository.retry(message.id, others[index - 1].id)
            }
        }
    }

    /** [part] is what was tapped, null for the whole message. */
    private fun showPopup(message: Message, bubble: View, part: MessagePart? = null) {
        val picked = message.picked(part)
        val one = listOf(picked.chosen)
        val choices = buildList {
            if (canReplyTo(message)) add(PopupAction(R.drawable.ic_reply, "Reply") { startReply(message) })
            if (canGoByPhone(message)) add(PopupAction(0, phoneActionName(message)) { app.repository.sendAsSms(message.id) })
            if (canCopyAsSms(message)) add(PopupAction(0, phoneActionName(message)) { app.repository.sendCopyAsSms(message.id); showToast("Sending it as SMS too") })
            val code = if (message.isIncoming) findCode(message.text) else null
            if (code != null) add(PopupAction(R.drawable.ic_copy, "Copy $code") { copyText(code, isSecret = true) })
            if (message.text.isNotEmpty()) add(PopupAction(0, "Copy") { actions.copy(one) })
            add(PopupAction(R.drawable.ic_share, "Share") { actions.share(one) })
            add(PopupAction(R.drawable.ic_forward, "Forward") { actions.forward(one) })
            add(PopupAction(R.drawable.ic_delete, "Delete") { actions.confirmDelete(listOf(picked)) {} })
            if (!message.isUnsent) add(PopupAction(R.drawable.ic_schedule, "Remind me") { chooseReminder(message) })
            val pin = pinBar.pins.firstOrNull { it.message.id == message.id }
            if (!message.isUnsent) add(PopupAction(R.drawable.ic_pin, if (pin == null) "Pin to the top" else "Unpin") { if (pin == null) choosePinTime(message) else takePinOff(pin) })
            if (ReadAloud.isReading) add(PopupAction(R.drawable.ic_stop, "Stop reading") { ReadAloud.stop() })
            else if (message.text.isNotBlank()) add(PopupAction(R.drawable.ic_speaker, "Read aloud") { readAloud(listOf(message)) })
            if (message.text.isNotBlank()) add(PopupAction(R.drawable.ic_translate, "Translate") { translate(message.text) })
            add(PopupAction(R.drawable.ic_info, "Show info") { actions.showInfo(message) })
            if (code == null) add(PopupAction(R.drawable.ic_select, "Select messages") { toggle(message, part) })
        }
        val onReact: ((String) -> Unit)? = if (canReactTo(message)) { emoji -> app.repository.react(message, emoji) } else null
        popup.show(bubble, list, message.isIncoming, message.reactions.firstOrNull { it.isMine }?.emoji, onReact, choices)
    }

    private fun canReplyTo(message: Message) = canReactTo(message)

    /** Only RCS knows which message another one answers. Anything else quotes it in the text. */
    private fun linksReply(message: Message) = message.takesRealReactions && chat?.isRcs == true && !app.settings.sendWay(conversationId).isNeverRcs

    private fun startReply(message: Message) { showReply(message); showKeyboard() }
    private fun showReply(message: Message) = replyStrip.show(message, if (chat?.isGroup == true) message.senderName else chat?.name.orEmpty(), if (message.isIncoming) adapter.colorOf(message) else palette.accent, linksReply(message))

    override fun onQuote(quote: Quote) { jumpTo = quote.messageId; onDataChanged() }

    private fun canReactTo(message: Message) = canSend && !isNotes && !message.isSystem && !message.isUnsent

    private fun toggle(message: Message, part: MessagePart?) {
        val parts = message.picked(part).parts
        select(if (selected.containsAll(parts)) selected - parts else selected + parts)
    }

    private fun select(parts: Collection<MessagePart>) {
        val chosen = parts.toList()
        selected.clear()
        selected += chosen
        adapter.notifyDataSetChanged()
        showSelectionBar()
    }

    private fun showSelectionBar() {
        val picked = pickedFrom(adapter.currentList, selected)
        val chosen = picked.map { it.chosen }
        val single = picked.singleOrNull()?.message
        val clear = { select(emptyList()) }
        val onReact = if (single != null && canReactTo(single)) ({ showPopupFor(single) }) else null
        selectionBar.show(
            selected.size, { select(adapter.currentList.flatMap { it.parts() }) },
            listOf(
                BarAction(R.drawable.ic_share, "Share") { actions.share(chosen); clear() },
                BarAction(R.drawable.ic_forward, "Forward") { actions.forward(chosen); clear() },
                BarAction(R.drawable.ic_delete, "Delete") { actions.confirmDelete(picked, clear) },
                BarAction(R.drawable.ic_more, "More") { actions.showMore(picked, onReact, clear) },
            ),
        )
    }

    /** For photos, where a tap opens the photo: hold it, then More > React. */
    private fun showPopupFor(message: Message) = list.post {
        val position = adapter.currentList.indexOfFirst { it.id == message.id }
        val row = list.findViewHolderForAdapterPosition(position) as? MessageAdapter.Row
        if (row != null) showPopup(message, adapter.bubbleOf(row))
    }.let {}

    // ---- scheduled messages and the text field

    private fun changeScheduled(message: Message, bubble: View) {
        // A short send delay leaves no time for a menu: one tap takes it back.
        if (message.sentAt - System.currentTimeMillis() < MENU_NEEDS_MS) return takeBack(message)
        popup.show(bubble, list, isIncoming = false, mine = null, onReact = null, actions = listOf(
            PopupAction(R.drawable.ic_schedule, "Change time") { chooseSendTime { app.repository.reschedule(message.id, it) } },
            PopupAction(0, "Edit") { takeBack(message) },
            PopupAction(0, "Send now") { app.repository.reschedule(message.id, 1); app.repository.sendDue() },
        ))
    }

    private fun takeBack(message: Message) = app.repository.takeBack(message.id) { original ->
        if (original == null) return@takeBack showToast("Already sent")
        val typed = input.text.toString()
        val signature = app.settings.signatureFor(conversationId)
        val text = if (signature.isEmpty()) original.text else original.text.removeSuffix("\n$signature")
        input.setText(listOf(text, typed).filter { it.isNotEmpty() }.joinToString("\n"))
        input.setSelection(input.text.length)
        if (original.replyToId.isNotEmpty()) app.repository.load({ it.message(original.replyToId) }) { it?.let(::startReply) }
        original.attachments.forEach { strip.add(PickedFile(null, it)) }
    }

    private fun showCounter(text: String) {
        val isNeeded = app.settings.showCounter && !isNotes && chat?.isRcs == false && input.lineCount > 1
        counter.visibility = if (isNeeded) View.VISIBLE else View.GONE
        if (!isNeeded) return
        val (parts, _, left) = SmsMessage.calculateLength(text, false)
        counter.text = "$left / $parts"
    }

    /** Text and files that were forwarded here or shared from another app. */
    private fun receiveShared() {
        intent.getStringExtra(EXTRA_SHARED_TEXT)?.takeIf { it.isNotEmpty() }?.let { isDraftLoaded = true; input.setText(it) }
        intent.getParcelableArrayListExtra(EXTRA_SHARED_FILES, Uri::class.java)?.takeIf { it.isNotEmpty() }?.let(::attachCopies)
    }

    companion object {
        private const val EXTRA_CONVERSATION = "conversation"
        private const val EXTRA_MESSAGE = "message"
        private const val EXTRA_SHARED_TEXT = "shared_text"
        private const val EXTRA_SHARED_FILES = "shared_files"
        private const val SLOW_AFTER_MS = 120_000L
        private const val MENU_NEEDS_MS = 15_000L
        private const val SEND_PERMISSION_REQUEST = 5
        private const val RECORD_REQUEST = 6
        private const val PICK_FILES = 1
        private const val TAKE_PHOTO = 2
        private const val CROP = 3
        private const val CHAT_INFO = 4
        private const val PICK_CONTACT = 5
        private const val MAX_PICKED = 10
        private const val PAGE_SIZE = 200
        private const val LOAD_AHEAD = 20

        /** For the widget: goes on top of an intent that already names this screen. */
        fun fillIn(conversationId: String): Intent = Intent().putExtra(EXTRA_CONVERSATION, conversationId)
        /** The data URI makes Android treat each chat's notification intent as a different one. */
        fun intent(context: Context, conversationId: String, message: Message? = null, screen: Class<out ThreadActivity> = ThreadActivity::class.java): Intent = Intent(context, screen)
            .setData(android.net.Uri.fromParts("rcstext", conversationId, null))
            .putExtra(EXTRA_CONVERSATION, conversationId)
            .putExtra(EXTRA_MESSAGE, message?.id)

        fun putShared(target: Intent, text: String, files: List<Uri>): Intent {
            files.firstOrNull()?.let { first ->
                // Passes on the permission to read files that belong to another app.
                target.clipData = ClipData.newRawUri(null, first).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }
                target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return target.putExtra(EXTRA_SHARED_TEXT, text).putParcelableArrayListExtra(EXTRA_SHARED_FILES, ArrayList(files))
                .putExtra(Intent.EXTRA_TEXT, text).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files))
        }
    }
}

fun Intent.putShared(text: String, files: List<Uri>): Intent = ThreadActivity.putShared(this, text, files)
