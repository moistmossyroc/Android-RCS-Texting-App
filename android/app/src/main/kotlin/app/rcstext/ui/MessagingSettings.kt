package app.rcstext.ui

import android.app.Activity
import android.os.Bundle
import app.rcstext.app
import app.rcstext.utils.AccentRule
import app.rcstext.utils.RcsDownPlan

/** RCS comes first: it is what this app adds to Textra. */
class RcsSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val page = SettingsPage(this, "RCS")
        val phone = app.repository.googleRcs
        fun offInGoogle(isOn: Boolean?) = if (isOn == false) " Turned off in Google Messages right now, so it has no effect until you turn it on there." else ""
        page.section("Status")
        val sims = app.repository.sims.googleSims
        if (sims.isEmpty()) page.row("Not Known Yet", summary = "Shows once this app has connected to Google Messages.")
        sims.forEach { page.row(it.name.ifEmpty { "SIM" }, if (it.hasRcs) "RCS On" else "RCS Off") }
        page.section("Privacy")
        page.switch("Send Read Receipts", settings.sendReadReceipts, "Let others see when you read their message. When off, Google Messages keeps showing the chat as unread." + offInGoogle(phone?.sendsReceipts)) { settings.sendReadReceipts = it }
        page.switch("Show When I'm Typing", settings.sendTyping, "Let others see that you are writing to them." + offInGoogle(phone?.showsTyping)) { settings.sendTyping = it }
        page.section("Sending")
        page.switch("Never Fall Back to SMS", settings.onlyRcs, "In an RCS chat, a message that can't go out as RCS isn't sent as SMS or MMS instead.") { settings.onlyRcs = it; recreate() }
        if (!settings.onlyRcs) page.choice("When RCS Is Down", RcsDownPlan.entries, settings.rcsDownPlan, { it.label }, "For RCS chats. SMS and MMS chats always go out through the phone itself then.") { settings.rcsDownPlan = it }
        page.choice("Tell Me When RCS Is Slow", listOf(0, 5, 15, 60), settings.slowRcsMinutes, { if (it == 0) "Off" else if (it == 60) "After 1 hour" else "After $it minutes" }, "Offers to send it as SMS when it hasn't been delivered by then. Not for groups. Nothing is sent by itself.") { settings.slowRcsMinutes = it }
        page.choice("Photo Size", PhotoSize.entries, settings.rcsPhotoSize, { it.label }, "RCS can carry the original. Videos and GIFs are never changed.") { settings.rcsPhotoSize = it }
        page.section("In Chats")
        page.switch("Show When Others Type", settings.showTyping) { settings.showTyping = it }
        page.switch("Show Delivered and Read", settings.showRcsStatus, "Under the messages you send. Problems always show.") { settings.showRcsStatus = it }
        page.color("Sent RCS Bubble Color", settings.rcsBubbleColor.takeIf { it != 0 } ?: settings.bubbleColors("", currentPalette()).sent) { settings.rcsBubbleColor = it }
        page.switch("Mark RCS Chats", settings.markRcsChats, "A small RCS label in the chat list.") { settings.markRcsChats = it }
        page.show()
    }
}

class SmsSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val page = SettingsPage(this, "SMS")
        page.section("General")
        page.switch("Show Delivery Status", settings.showSmsStatus, "Sent or Delivered, for SMS and MMS. To get Delivered, turn on delivery reports in Google Messages.") { settings.showSmsStatus = it }
        page.switch("Show SMS Character Counter", settings.showCounter, "Show counter (once message is 2 lines or more).") { settings.showCounter = it }
        page.choice(
            "Strip Accents & Diacritics", AccentRule.entries, settings.accentRule, { it.label },
            "Remove accents and curly quotes before sending. Never, Always or only if it results in fewer SMS.",
        ) { settings.accentRule = it }
        page.switch("Split Long SMS Messages", settings.splitLongSms, "Send a long text as separate messages, cut between words. Not for groups.") { settings.splitLongSms = it }
        page.show()
    }
}

class MmsSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val page = SettingsPage(this, "MMS")
        page.section("Groups")
        page.choice("Group Messages", listOf(false, true), settings.splitsGroups, { if (it) "Separately, to each person" else "One group, as MMS" }, "For SMS and MMS groups. Separately, nobody sees who else got it, and answers come in each person's own chat. One group can differ: tap MMS or RCS next to Send.", shortName = { if (it) "Separately" else "Group MMS" }) { settings.splitsGroups = it }
        page.section("General")
        page.switch("Auto Save", settings.autoSaveSince > 0, "Copy every picture and video you receive from now on to the gallery, also from RCS.") {
            settings.autoSaveSince = if (it) System.currentTimeMillis() else 0
        }
        page.choice("Carrier Send Limit", PhotoSize.entries, settings.mmsPhotoSize, { if (it == PhotoSize.ORIGINAL) "No Limit" else it.label }, "Pictures are made smaller to fit. With no limit, Google Messages decides.") {
            settings.mmsPhotoSize = it
        }
        page.switch("Save Storage Space", settings.saveStorageSpace, "When a picture is made smaller for sending, keep only the smaller copy in this app.") { settings.saveStorageSpace = it }
        page.show()
    }
}
