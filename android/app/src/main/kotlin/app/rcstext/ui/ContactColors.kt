package app.rcstext.ui

import android.content.Context
import app.rcstext.app
import app.rcstext.data.MessageStore
import app.rcstext.model.Conversation
import app.rcstext.utils.colorFor
import app.rcstext.utils.photoColor
import org.json.JSONObject

/** The colors worked out for chats, with what each was worked out from. Can be made again any time, so it isn't in backups. */
class FoundColors(context: Context, private val onChange: () -> Unit) {
    private val stored = context.getSharedPreferences("contact_colors", Context.MODE_PRIVATE)
    private class Found(val source: String, val color: Int)
    @Volatile private var all: Map<String, Found> = JSONObject(stored.getString("all", null) ?: "{}").let { json ->
        json.keys().asSequence().associateWith { id -> json.getJSONArray(id).let { Found(it.getString(0), it.getInt(1)) } }
    }

    operator fun get(conversationId: String): Int = all[conversationId]?.color ?: 0

    /** [sources] says for every chat what its color comes from. Only new and changed ones are worked out. Not on the main thread. */
    fun update(sources: Map<String, String>, colorOf: (id: String) -> Int) {
        val before = all
        if (sources.size == before.size && sources.all { (id, source) -> before[id]?.source == source }) return
        all = sources.mapValues { (id, source) -> before[id]?.takeIf { it.source == source } ?: Found(source, colorOf(id)) }
        stored.edit().putString("all", JSONObject(all.mapValues { org.json.JSONArray().put(it.value.source).put(it.value.color) }).toString()).apply()
        onChange()
    }
}

/** Looks for new contacts, photos and names. Called from the store's thread. */
fun Context.findContactColors(store: MessageStore) {
    if (!app.settings.colorsContacts) return
    val chats = store.conversations().filter { !it.isNotes }.associateBy { it.id }
    app.settings.foundColors.update(chats.mapValues { (_, chat) -> photoOf(chat).ifEmpty { chat.name } }) { id ->
        val chat = chats.getValue(id)
        photoOf(chat).takeIf { it.isNotEmpty() }?.let(app.avatars::pixelsOf)?.let(::photoColor)?.takeIf { it != 0 } ?: colorFor(chat.name, CONTACT_COLORS)
    }
}

private fun Context.photoOf(chat: Conversation): String = if (chat.isGroup) "" else app.contacts.find(chat.addressKey)?.photoUri.orEmpty()

private val CONTACT_COLORS = Palette.COLORS.filterIndexed { index, _ -> Palette.COLOR_NAMES[index] != "Orange" }.toIntArray()
