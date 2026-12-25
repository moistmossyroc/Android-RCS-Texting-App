package app.rcstext.data

import android.content.Context
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.model.GroupMember
import app.rcstext.ui.readableNumber

/** Everyone else in [chat], named as in the phone's contacts. */
fun Context.membersOf(chat: Conversation, store: MessageStore): List<GroupMember> = chat.addresses.map { address ->
    val fallback = if (chat.isGroup) readableNumber(address) else chat.name
    GroupMember(address, app.contacts.find(address)?.name ?: fallback, colorOf(address, store))
}

/** A person has one color everywhere, so one picked in their own chat counts in groups too. */
private fun Context.colorOf(address: String, store: MessageStore): Int =
    app.settings.personColor(address).takeIf { it != 0 } ?: store.conversationWith(address)?.let { app.settings.contactColor(it.id) } ?: 0
