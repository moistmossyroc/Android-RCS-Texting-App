package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
import android.text.util.Linkify
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.utils.TextDetail
import app.rcstext.utils.copyText
import app.rcstext.utils.findDetails
import app.rcstext.utils.normalizeAddress

fun mapUri(address: String): Uri = Uri.parse("geo:0,0?q=" + Uri.encode(address.replace('\n', ' ')))
fun readableNumber(address: String): String = if ('@' in address) address else PhoneNumberUtils.formatNumber(address, "US") ?: address
private fun dialUri(number: String): Uri = Uri.fromParts("tel", number.filter { it.isDigit() || it == '+' }, null)

/** Underlines web links, email addresses, phone numbers and street addresses. */
fun withLinks(text: String): CharSequence {
    val spannable = SpannableString(text)
    // No link or email address without a dot, and the search for them is slow.
    if ('.' in text) Linkify.addLinks(spannable, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES)
    findDetails(text).filter { spannable.getSpans(it.start, it.end, URLSpan::class.java).isEmpty() }.forEach { detail ->
        val target = if (detail.kind == TextDetail.Kind.PHONE) dialUri(detail.text) else mapUri(detail.text)
        spannable.setSpan(URLSpan(target.toString()), detail.start, detail.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return spannable
}

/** A phone number asks what to do. An address opens in the maps app, and everything else where it belongs. */
fun Activity.openLink(url: String) {
    val target = Uri.parse(url)
    if (target.scheme == "tel") showNumberActions(target.schemeSpecificPart) else openSafely(Intent(Intent.ACTION_VIEW, target))
}

/** Call, message or copy. Works for an email address too, except for calling. */
fun Activity.showNumberActions(address: String) {
    val options = listOfNotNull(
        BarAction(R.drawable.ic_call, "Call") { openSafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", address, null))) }.takeIf { '@' !in address },
        BarAction(R.drawable.ic_message_line, "Message") {
            app.repository.startChat(listOf(address)) { id ->
                if (isDestroyed) return@startChat
                if (id == null) showToast("Google Messages couldn't start this chat") else startActivity(ThreadActivity.intent(this, id))
            }
        },
        copyAction(address),
        contactAction(address),
    )
    showActions(app.contacts.find(normalizeAddress(address))?.name ?: readableNumber(address), options)
}

private fun Activity.copyAction(address: String) = BarAction(R.drawable.ic_copy, if ('@' in address) "Copy address" else "Copy number") { copyNumber(address) }

/** Opens the contact, or offers to make one. */
private fun Activity.contactAction(address: String): BarAction {
    val isKnown = app.contacts.find(normalizeAddress(address)) != null
    return BarAction(R.drawable.ic_group, if (isKnown) "Open contact" else "Add to contacts") {
        openSafely(Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts(if ('@' in address) "mailto" else "tel", address, null)))
    }
}

fun Activity.copyNumber(address: String) { copyText(readableNumber(address)); showToast("Copied ${readableNumber(address)}") }

/** Behind holding one of the user's own numbers. */
fun Activity.showOwnNumberActions(name: String, number: String) = showActions(name, listOf(
    copyAction(number),
    BarAction(R.drawable.ic_share, "Share") { openSafely(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, readableNumber(number)), null)) },
))

/** Behind holding the name at the top of a chat. */
fun Activity.showChatActions(chat: Conversation, onChanged: () -> Unit) {
    val address = chat.addressKey.split(',').singleOrNull()?.takeIf { it.isNotEmpty() && !chat.isGroup }
    showActions(chat.name.ifEmpty { "Unknown" }, listOfNotNull(
        address?.takeIf { '@' !in it }?.let { BarAction(R.drawable.ic_call, "Call") { openSafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null))) } },
        address?.let { copyAction(it) },
        BarAction(R.drawable.ic_copy, "Copy name") { copyText(chat.name); showToast("Copied") },
        address?.let { contactAction(it) },
        BarAction(R.drawable.ic_pin, if (chat.isPinned) "Unpin" else "Pin") { app.repository.setPinned(listOf(chat.id), !chat.isPinned); onChanged() },
        BarAction(R.drawable.ic_mute, if (chat.isMuted) "Unmute" else "Mute") { app.repository.setMuted(listOf(chat.id), !chat.isMuted); onChanged() },
        BarAction(R.drawable.ic_search, "Search in this chat") { startActivity(SearchActivity.intent(this, chat.id, chat.name)) },
        BarAction(R.drawable.ic_settings, "Customize this chat") { startActivity(ChatSettingsActivity.intent(this, chat.id)) },
    ))
}
