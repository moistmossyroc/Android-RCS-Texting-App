package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.window.OnBackInvokedDispatcher
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.membersOf
import app.rcstext.model.Conversation
import app.rcstext.model.GroupMember
import app.rcstext.model.SyncState
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.readableTextColor

fun themeColorName(chat: Conversation): String = if (chat.isGroup) "Group Theme Color" else "Contact Theme Color"

/** Behind the arrow at the top of a chat, like in Textra: mute, pin, delete, call, its look, its photos and who is in it. */
class ChatInfoActivity : Activity(), ShowsChat {
    override val shownChatId: String? get() = intent.getStringExtra(EXTRA_CONVERSATION)
    private var roll: RollDown? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) roll = RollDown(this)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { finish() }
    }

    /** Rolls back up into the chat's header first. */
    override fun finish() {
        val closing = roll ?: RollDown(this).also { roll = it }
        closing.close { super.finish(); noTransition() }
    }

    override fun onStart() {
        super.onStart()
        reload()
    }

    private fun reload() {
        val id = intent.getStringExtra(EXTRA_CONVERSATION) ?: return finish()
        app.repository.load({ store -> store.conversation(id)?.let { Triple(it, store.picturesIn(id).size, membersOf(it, store)) } }) { found ->
            if (found == null) finish() else if (!isDestroyed) show(found.first, found.second, found.third)
        }
    }

    private fun show(chat: Conversation, pictureCount: Int, people: List<GroupMember>) {
        val base = currentPalette()
        val palette = app.settings.contactColor(chat.id).takeIf { it != 0 }?.let { base.copy(accent = it) } ?: base
        val page = SettingsPage(this, chat.name)
        val nameRow = nameRow(chat, palette)
        page.add(nameRow)
        val button = mainButton(chat, palette)?.also(page::addOnEdge)
        page.section("General", hasLine = false)
        page.row("Rename", summary = "Only in this app. The contact stays as it is.") { rename(chat) }
        page.row("Customize this chat") { startActivity(ChatSettingsActivity.intent(this, chat.id)) }
        if (!chat.isNotes) page.color(themeColorName(chat), palette.accent) { app.settings.setChatColor(chat, it) }
        page.row("Search in this chat") { startActivity(SearchActivity.intent(this, chat.id, chat.name)) }
        page.row("Folders", summary = chat.folders.joinToString(", ").ifEmpty { "None" }) { chooseFolders(listOf(chat), ::reload) }
        page.row("Lock", if (chat.isPrivate) "On" else "Off", "Opens with your fingerprint or PIN. Alerts don't say who wrote or what.") { changeLock(listOf(chat.id), !chat.isPrivate, ::reload) }
        page.row("Go to a Date") { setResult(RESULT_GO_TO_DATE); finish() }
        page.row("Media", value = "$pictureCount", summary = "Photos, videos, links and files.") {
            startActivity(ChatMediaActivity.intent(this, chat.id))
        }
        page.row("Chat Stats", summary = "How much, when, and who answers faster.") { startActivity(ChatStatsActivity.intent(this, chat.id)) }
        page.row("Add to Home Screen", summary = "Opens this chat with one tap.") { addToHomeScreen(chat) }
        page.row("Share This Chat", summary = "As a text file, or as a PDF with photos.") { shareChat(chat) }
        if (people.isNotEmpty()) page.section(if (people.size == 1) "Person in Chat" else "${people.size} People in Chat")
        val groupColor = app.settings.bubbleColors(chat.id, base).received
        people.forEach { page.add(personRow(it, palette, groupColor.takeIf { chat.isGroup })) }
        val header = header(chat, palette)
        page.show(header)
        val opening = roll ?: RollDown(this).also { it.skipOpening(); roll = it }
        opening.open(header, nameRow, header.getChildAt(header.childCount - 1), button)
    }

    private fun header(chat: Conversation, palette: Palette): ViewGroup = row().apply {
        val repository = app.repository
        val ids = listOf(chat.id)
        background = barGradient(palette.accent)
        fun add(icon: Int, name: String, onClick: () -> Unit) =
            addView(iconButton(icon, name, palette.onAccent, onClick), LinearLayout.LayoutParams(dp(44), MATCH))
        add(R.drawable.ic_back, "Back", ::finish)
        addView(View(context), stretch())
        add(R.drawable.ic_mute, if (chat.isMuted) "Unmute" else "Mute") { repository.setMuted(ids, !chat.isMuted); showToast(if (chat.isMuted) "Unmuted" else "Muted"); reload() }
        add(R.drawable.ic_pin, if (chat.isPinned) "Unpin" else "Pin") { repository.setPinned(ids, !chat.isPinned); showToast(if (chat.isPinned) "Unpinned" else "Pinned"); reload() }
        add(R.drawable.ic_delete, "Delete") { confirmDelete(chat) }
        if (!chat.isNotes) add(R.drawable.ic_more, "More") {
            val isSyncOff = chat.syncState == SyncState.OFF
            showMenu(listOf(
                BarAction(if (isSyncOff) R.drawable.ic_sync else R.drawable.ic_sync_off, if (isSyncOff) "Sync" else "Don't sync") {
                    repository.setSyncOff(ids, !isSyncOff); showToast(if (isSyncOff) "Sync is on" else "Sync is off"); reload()
                },
                BarAction(R.drawable.ic_block, if (chat.isBlocked) "Remove from Blocklist" else "Blocklist") {
                    repository.setBlocked(ids, !chat.isBlocked)
                    showToast(if (chat.isBlocked) "Removed from Blocklist" else "Blocklisted in this app. Undo it in Settings.")
                    if (chat.isBlocked) reload() else { setResult(RESULT_OK); finish() }
                },
            ))
        }
        add(R.drawable.ic_expand, "Back to the chat", ::finish)
    }

    private fun nameRow(chat: Conversation, palette: Palette): ViewGroup = row().apply {
        background = barGradient(palette.accent)
        setPadding(dp(16), dp(8), dp(16), dp(20))
        val name = chat.name.ifEmpty { "Unknown" }
        val avatar = label("", 22, palette.onAccent).apply { gravity = Gravity.CENTER }
        app.avatars.show(avatar, name, app.settings.avatarColor(chat.id, name), app.contacts.find(chat.addressKey).takeIf { !chat.isGroup }, palette.accent, groupSize = chat.groupSize)
        addView(avatar, LinearLayout.LayoutParams(dp(54), dp(54)))
        addView(label(name, 21, palette.onAccent).apply { maxLines = 3; setPadding(dp(16), 0, dp(12), 0) }, stretch())
    }

    /** Rename for a group, call for one person. */
    private fun mainButton(chat: Conversation, palette: Palette): View? {
        val address = chat.addresses.singleOrNull()?.takeIf { looksLikeAddress(it) && '@' !in it }
        val button = when {
            chat.isGroup -> iconButton(R.drawable.ic_new, "Rename this group", readableTextColor(palette.highlight)) { rename(chat) }
            address != null -> iconButton(R.drawable.ic_call, "Call", readableTextColor(palette.highlight)) { call(address) }
            else -> return null
        }
        return button.apply { background = ovalShape(palette.highlight) }
    }

    private fun rename(chat: Conversation) = renameChat(chat, ::reload)

    /** [groupColor] is what this person's messages look like without a color of their own. Null leaves the color out. */
    private fun personRow(person: GroupMember, palette: Palette, groupColor: Int?): View = row().apply {
        val number = readableNumber(person.address)
        val avatar = label("", 18, palette.onAccent).apply { gravity = Gravity.CENTER }
        minimumHeight = dp(68)
        setPadding(dp(16), dp(8), dp(4), dp(8))
        background = rippleRow(palette)
        addView(avatar, LinearLayout.LayoutParams(dp(46), dp(46)))
        app.avatars.show(avatar, person.name, person.color.takeIf { it != 0 } ?: app.settings.avatarColor("", person.name), app.contacts.find(person.address))
        addView(column().apply {
            setPadding(dp(16), 0, dp(8), 0)
            addView(label(person.name, 17, palette.text, singleLine = true))
            if (person.name != number) addView(label(number, 14, palette.dimText))
        }, stretch())
        if (groupColor != null) {
            val shown = person.color.takeIf { it != 0 } ?: groupColor
            addView(iconButton(0, "Color for ${person.name}", palette.text) { pickColor(person, shown) }.apply {
                setImageDrawable(ovalShape(shown).apply { setSize(dp(30), dp(30)) })
                imageTintList = null
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        addView(iconButton(R.drawable.ic_more, "More for ${person.name}", palette.dimText) { showNumberActions(person.address) }, LinearLayout.LayoutParams(dp(44), dp(48)))
        setOnClickListener { showNumberActions(person.address) }
        setOnLongClickListener { copyNumber(person.address); true }
    }

    private fun pickColor(person: GroupMember, current: Int) {
        fun save(color: Int) = app.repository.load({ it.conversationWith(person.address) }) { ownChat ->
            app.settings.setPersonColor(person.address, color)
            ownChat?.let { app.settings.setContactColor(it.id, color) }
            if (!isDestroyed) reload()
        }
        val preview = { picks: List<ColorPick> ->
            val colors = BubbleColors(picks[0].color, picks[0].color, picks[0].shownTextColor, picks[0].shownTextColor)
            column().apply { addView(previewBubble("Make me beautiful", 17, colors, app.settings.bubbleShape, true), LinearLayout.LayoutParams(WRAP, WRAP)) }
        }
        ColorDialog(this, person.name, listOf(ColorTab("Color", ColorPick(current))), preview, { save(0) }) { picks -> picks[0]?.let { save(it.color) } }.show()
    }

    private fun call(address: String) = openSafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", address, null)))

    private fun confirmDelete(chat: Conversation) = app.repository.load({ it.hasLockedMessages(chat.id) }) { hasLocked ->
        if (hasLocked) return@load showToast("To delete locked messages, unlock them first")
        val text = "All its messages, photos and files go to the trash. " + inTrash()
        confirm("Delete this chat?", text, "Delete") { val undo = app.repository.deleteChats(listOf(chat.id)); showToast("Chat deleted", "UNDO", undo); setResult(RESULT_OK); finish() }
    }

    companion object {
        const val RESULT_GO_TO_DATE = RESULT_FIRST_USER
        private const val EXTRA_CONVERSATION = "conversation"
        fun intent(context: Context, conversationId: String): Intent =
            Intent(context, ChatInfoActivity::class.java).putExtra(EXTRA_CONVERSATION, conversationId)
    }
}
