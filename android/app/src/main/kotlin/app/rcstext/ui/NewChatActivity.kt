package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Contact
import app.rcstext.model.Conversation
import app.rcstext.utils.contactMatches
import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.normalizeAddress

/** Search or scroll, tap someone, and the chat opens. For a group, turn on the group button or hold a name. */
class NewChatActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var adapter: EntryAdapter
    private lateinit var input: EditText
    private lateinit var chosenText: TextView
    private lateinit var groupButton: ImageView
    private lateinit var openButton: ImageView
    private val chosen = LinkedHashMap<String, Contact>()
    private var isGroup = false
    private var isStarting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = app.settings.palette(resources.configuration)
        adapter = EntryAdapter(palette)
        chosenText = label("", 15, palette.highlight).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@NewChatActivity.adapter
        }
        val content = column().apply {
            addView(chosenText)
            addView(list, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }
        setScreen(palette, searchBar(), content)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        input.requestFocus()
        app.contacts.refresh { showPeople() }
        showPeople()
    }

    private fun searchBar(): View = row().apply {
        input = searchField(palette, "Search name or number") { showPeople() }.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            background = null
            setTextColor(palette.onAccent)
            setHintTextColor(palette.onAccent and 0x00FFFFFF or 0xB0000000.toInt())
            setPadding(dp(8), 0, dp(8), 0)
            setOnEditorActionListener { _, _, _ -> openTyped(); true }
        }
        groupButton = iconButton(R.drawable.ic_group, "Group message", palette.onAccent) { setGroup(!isGroup) }
        openButton = iconButton(R.drawable.ic_done, "Open the chat", palette.onAccent) { openChat(chosen.values.map { it.address }) }
        addView(iconButton(R.drawable.ic_back, "Back", palette.onAccent) { finish() }, LinearLayout.LayoutParams(dp(48), MATCH))
        addView(input, LinearLayout.LayoutParams(0, MATCH, 1f))
        addView(groupButton, LinearLayout.LayoutParams(dp(48), MATCH))
        addView(openButton, LinearLayout.LayoutParams(dp(48), MATCH))
    }

    private fun setGroup(isOn: Boolean) {
        isGroup = isOn
        if (!isOn) chosen.clear()
        showPeople()
    }

    /** The typed number first, then everyone who matches. */
    private fun people(): List<Contact> {
        val query = input.text.toString()
        val typed = query.trim().takeIf(::looksLikeAddress)?.let { Contact(it, it, "Use this number", "") }
        return listOfNotNull(typed) + app.contacts.all.filter { (it.isMobile || !app.settings.mobileContactsOnly) && contactMatches(it.name, it.address, query) }
    }

    private fun notesEntry(): ListEntry? {
        if (isGroup || !Conversation.NOTES_NAME.contains(input.text.toString().trim(), ignoreCase = true)) return null
        return ListEntry(
            Conversation.NOTES_NAME, "Kept only in this app", isSelected = false,
            drawAvatar = { app.avatars.show(it, Conversation.NOTES_NAME, app.settings.avatarColor(Conversation.NOTES_ID, Conversation.NOTES_NAME), null) },
            onTap = { app.repository.openNotes { if (!isDestroyed) showChat(Conversation.NOTES_ID) } },
        )
    }

    private fun showChat(conversationId: String) {
        startActivity(ThreadActivity.intent(this, conversationId).putShared(sharedText(), sharedFiles()))
        finish()
    }

    private fun showPeople() {
        adapter.show(listOfNotNull(notesEntry()) + people().map { contact ->
            ListEntry(
                contact.name, listOf(contact.label, contact.address).distinct().filter { it != contact.name }.joinToString("  "),
                isSelected = normalizeAddress(contact.address) in chosen,
                drawAvatar = { app.avatars.show(it, contact.name, app.settings.avatarColor("", contact.name), contact) },
                onHold = { isGroup = true; toggle(contact) },
                onTap = { if (isGroup) toggle(contact) else openChat(listOf(contact.address)) },
            )
        })
        chosenText.visibility = if (isGroup) View.VISIBLE else View.GONE
        chosenText.text = if (chosen.isEmpty()) "Group: tap everyone who should be in it" else "To: " + chosen.values.joinToString(", ") { it.name }
        groupButton.alpha = if (isGroup) 1f else 0.7f
        openButton.visibility = if (chosen.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun toggle(contact: Contact) {
        val key = normalizeAddress(contact.address)
        if (chosen.remove(key) == null) chosen[key] = contact
        if (input.text.isEmpty()) showPeople() else input.text.clear() // which also refreshes the list
    }

    /** The keyboard's Go key: a typed number, or the only person found. */
    private fun openTyped() {
        val person = people().let { found -> found.firstOrNull { it.label == "Use this number" } ?: found.singleOrNull() }
        when {
            person != null && isGroup -> toggle(person)
            person != null -> openChat(listOf(person.address))
            chosen.isNotEmpty() -> openChat(chosen.values.map { it.address })
        }
    }

    private fun openChat(numbers: List<String>) {
        if (isStarting) return
        if (!app.repository.isPaired && !app.repository.canUsePhone) return showToast("Connect to Google Messages first, in Settings")
        isStarting = true
        // Chats that exist open at once. Only a new one has to wait for Google Messages.
        input.postDelayed({ if (isStarting && !isDestroyed) showToast("Starting the chat") }, 600)
        app.repository.startChat(numbers) { conversationId ->
            isStarting = false
            if (isFinishing || isDestroyed) return@startChat
            if (conversationId == null) return@startChat showToast("Google Messages couldn't start this chat")
            showChat(conversationId)
        }
    }

    private fun sharedText(): String = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()

    /** Other apps come in through the ShareTarget alias. They may only hand over files of their own, never ours. */
    private fun sharedFiles(): List<Uri> {
        val clip = intent.clipData
        val files = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            ?: listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
                .ifEmpty { if (clip == null) emptyList() else List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull() }
        val isFromOtherApp = componentName.className.endsWith("ShareTarget") || intent.component?.className?.endsWith("ShareTarget") == true
        return files.filter { it.scheme == "content" && (!isFromOtherApp || it.authority != "$packageName.files") }
    }

    // Keeps the bridge connected while this screen is open.
    override fun onStart() { super.onStart(); app.repository.onScreenShown(null) }
    override fun onStop() { app.repository.onScreenHidden(null); super.onStop() }

}
