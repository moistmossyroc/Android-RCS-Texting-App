package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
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
import app.rcstext.utils.EventTime
import app.rcstext.utils.findDetails
import app.rcstext.utils.findEventTimes
import app.rcstext.utils.findParcels
import app.rcstext.utils.normalizeAddress

fun mapUri(address: String): Uri = Uri.parse("geo:0,0?q=" + Uri.encode(address.replace('\n', ' ')))
fun readableNumber(address: String): String = if ('@' in address) address else PhoneNumberUtils.formatNumber(address, "US") ?: address
private fun dialUri(number: String): Uri = Uri.fromParts("tel", number.filter { it.isDigit() || it == '+' }, null)

/** Underlines web links, email addresses, tracking numbers, phone numbers, street addresses and, with [sentAt], dates. */
fun withLinks(text: String, sentAt: Long = 0): CharSequence {
    val spannable = SpannableString(text)
    // No link or email address without a dot, and the search for them is slow.
    if ('.' in text) Linkify.addLinks(spannable, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES)
    fun link(start: Int, end: Int, url: String) {
        if (spannable.getSpans(start, end, URLSpan::class.java).isEmpty()) spannable.setSpan(URLSpan(url), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    findParcels(text).forEach { link(it.start, it.end, it.url) }
    if (sentAt > 0) findEventTimes(text, sentAt).forEach { link(it.start, it.end, eventUri(it, text)) }
    findDetails(text).filter { spannable.getSpans(it.start, it.end, URLSpan::class.java).isEmpty() }.forEach { detail ->
        val target = if (detail.kind == TextDetail.Kind.PHONE) dialUri(detail.text) else mapUri(detail.text)
        spannable.setSpan(URLSpan(target.toString()), detail.start, detail.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return spannable
}

private fun eventUri(event: EventTime, text: String): String = Uri.Builder().scheme(EVENT_SCHEME).authority("new")
    .appendQueryParameter("begin", event.begin.toString()).appendQueryParameter("day", event.isAllDay.toString()).appendQueryParameter("text", text).build().toString()

private const val EVENT_SCHEME = "mmr-event"

/** The calendar app opens with a new entry filled in. Nothing is saved until the user does that there. */
private fun Activity.addToCalendar(event: Uri) {
    val begin = event.getQueryParameter("begin")?.toLongOrNull() ?: return
    val isAllDay = event.getQueryParameter("day").toBoolean()
    openSafely(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + if (isAllDay) 86_400_000L else 3_600_000L)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, isAllDay).putExtra(CalendarContract.Events.DESCRIPTION, event.getQueryParameter("text")))
}

/** A phone number asks what to do. An address opens in the maps app, and everything else where it belongs. */
fun Activity.openLink(url: String) {
    val target = Uri.parse(url)
    if (target.scheme == "tel") showNumberActions(target.schemeSpecificPart) else if (target.scheme == EVENT_SCHEME) addToCalendar(target) else openSafely(Intent(Intent.ACTION_VIEW, target))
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

/** Only in this app: nobody else sees it, and the contact stays as it is. */
fun Activity.renameChat(chat: Conversation, onDone: () -> Unit) = askText("Rename chat (empty for the original name)", chat.name) {
    app.repository.rename(chat.id, it)
    showToast(if (it.isEmpty()) "Back to the original name" else "Renamed")
    onDone()
}

/** Behind holding the name at the top of a chat. */
fun Activity.showChatActions(chat: Conversation, onChanged: () -> Unit) {
    val address = chat.addressKey.split(',').singleOrNull()?.takeIf { it.isNotEmpty() && !chat.isGroup }
    showActions(chat.name.ifEmpty { "Unknown" }, listOfNotNull(
        address?.takeIf { '@' !in it }?.let { BarAction(R.drawable.ic_call, "Call") { openSafely(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null))) } },
        address?.let { copyAction(it) },
        BarAction(R.drawable.ic_new, "Rename") { renameChat(chat, onChanged) },
        BarAction(R.drawable.ic_copy, "Copy name") { copyText(chat.name); showToast("Copied") },
        address?.let { contactAction(it) },
        BarAction(R.drawable.ic_pin, if (chat.isPinned) "Unpin" else "Pin") { app.repository.setPinned(listOf(chat.id), !chat.isPinned); onChanged() },
        BarAction(R.drawable.ic_mute, if (chat.isMuted) "Unmute" else "Mute") { app.repository.setMuted(listOf(chat.id), !chat.isMuted); onChanged() },
        BarAction(R.drawable.ic_float, "Float this chat") {
            if (app.notifier.bubbles.isAllowed) {
                app.notifier.float(chat)
                // Android only opens a bubble for an app in use, so this waits until it has.
                if (this is ThreadActivity) window.decorView.postDelayed(::finish, 700)
            } else showToast("Bubbles are off in Android", "TURN ON", ::openBubbleSettings)
        }.takeIf { app.settings.chatBubbles && !chat.isPrivate && !chat.isNotes },
        BarAction(R.drawable.ic_search, "Search in this chat") { startActivity(SearchActivity.intent(this, chat.id, chat.name)) },
        BarAction(R.drawable.ic_settings, "Customize this chat") { startActivity(ChatSettingsActivity.intent(this, chat.id)) },
    ))
}
