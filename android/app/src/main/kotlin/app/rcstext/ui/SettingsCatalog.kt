package app.rcstext.ui

import android.app.Activity
import app.rcstext.utils.LooseSearch
import app.rcstext.utils.clockLabel
import app.rcstext.utils.cssColor
import app.rcstext.utils.vibrationName

/** Where a setting is found. [title] is the one its row has there. */
enum class SettingsPlace(val label: String, val screen: Class<out Activity>) {
    MAIN("Settings", SettingsActivity::class.java), LOOK("Customize Look", LookSettingsActivity::class.java),
    ALERTS("Customize Notifications", NotificationSettingsActivity::class.java), FILTERS("Folders and Spam", FilterSettingsActivity::class.java),
    RCS("RCS", RcsSettingsActivity::class.java), SMS("SMS", SmsSettingsActivity::class.java), MMS("MMS", MmsSettingsActivity::class.java),
    BACKUP("Backup", BackupActivity::class.java),
}

/**
 * [words] are what else someone may type to find it. A setting with [keys], its names in AppSettings, can be listed as changed
 * and put back, and then [value] says what it is set to.
 */
class CatalogEntry(val place: SettingsPlace, val title: String, val words: String = "", vararg val keys: String, val value: ((AppSettings) -> String)? = null)

private fun onOff(isOn: Boolean) = if (isOn) "On" else "Off"
private fun colorName(color: Int) = if (color == 0) "Automatic" else cssColor(color).uppercase()

/** Every row on the settings pages. SettingsCatalogTest fails when one is missing. */
val SETTINGS_CATALOG: List<CatalogEntry> = with(SettingsPlace.MAIN) {
    listOf(
        CatalogEntry(this, "About", "version update"),
        CatalogEntry(this, "Connection and Permissions", "pair google sign in log battery access unpair qr"),
        CatalogEntry(this, "Health", "working problem late battery used missed status"),
        CatalogEntry(this, "Changed Settings", "default reset undo what is on"),
        CatalogEntry(this, "Saved on This Phone", "storage photos videos files media"),
        CatalogEntry(this, "Backup", "computer pc nas folder zip restore"),
        CatalogEntry(this, "Find Words in Pictures", "ocr read screenshots search", "reads_pictures") { onOff(it.readsPictures) },
        CatalogEntry(this, "Chat Stats", "numbers count charts"),
        CatalogEntry(this, "Clean Up", "space storage large copies delete"),
        CatalogEntry(this, "Trash", "deleted restore undo"),
        CatalogEntry(this, "Look for Missing Messages", "lost gone check"),
        CatalogEntry(this, "Customize Look", "colors theme font style"),
        CatalogEntry(this, "Themes", "colors dark ready-made"),
        CatalogEntry(this, "Customize Notifications", "alerts sound"),
        CatalogEntry(this, "Home Screen Widget", "launcher"),
        CatalogEntry(this, "Badge App Icon", "dot number unread launcher", "badge") { onOff(it.showBadge) },
        CatalogEntry(this, "RCS", "chat features"), CatalogEntry(this, "SMS", "text"), CatalogEntry(this, "MMS", "pictures"),
        CatalogEntry(this, "Choose SIM", "card dual"),
        CatalogEntry(this, "Send From", "sim card default dual"),
        CatalogEntry(this, "Your Mobile Number", "own phone copy"),
        CatalogEntry(this, "Only Send From the Chosen SIM", "swap card dual", "only_chosen_sim") { onOff(it.onlyChosenSim) },
        CatalogEntry(this, "Send using Enter", "return key keyboard", "send_enter") { onOff(it.sendWithEnter) },
        CatalogEntry(this, "Send Delay", "undo wait take back", "send_delay") { sendDelayLabel(it.sendDelaySeconds) },
        CatalogEntry(this, "Signatures", "name below text", "signature") { it.signature.ifEmpty { "None" } },
        CatalogEntry(this, "Templates", "quick texts often canned"),
        CatalogEntry(this, "Play Sent Sound", "noise tone", "sent_sound") { onOff(it.playSentSound) },
        CatalogEntry(this, "Play Received Sound", "noise tone", "received_sound") { onOff(it.playReceivedSound) },
        CatalogEntry(this, "Close Keyboard after Sending", "hide", "close_keyboard") { onOff(it.closeKeyboardAfterSending) },
        CatalogEntry(this, "Folders and Spam", "filter codes junk"),
        CatalogEntry(this, "Unknown Contact Notifications", "strangers silent", "unknown_alerts") { it.unknownAlerts.shortLabel },
        CatalogEntry(this, "Blocklisted", "block number ban"),
        CatalogEntry(this, "Swipe Right", "gesture", "swipe_right") { it.swipeRight.label },
        CatalogEntry(this, "Swipe Left", "gesture", "swipe_left") { it.swipeLeft.label },
        CatalogEntry(this, "Quick Compose", "new message drawer", "quick_compose") { onOff(it.quickCompose) },
        CatalogEntry(this, "Suggest Replies", "smart answers", "smart_reply") { onOff(it.suggestsReplies) },
        CatalogEntry(this, "Translate To", "language", "translate_to") { it.translateTo.ifEmpty { "Phone's language" } },
        CatalogEntry(this, "Downloaded Languages", "translate delete"),
        CatalogEntry(this, "Mobile Contacts Only", "landline numbers", "mobile_only") { onOff(it.mobileContactsOnly) },
    )
} + with(SettingsPlace.LOOK) {
    listOf(
        CatalogEntry(this, "Day and Night", "dark light automatic theme schedule", "auto_theme") { it.autoTheme.label },
        CatalogEntry(this, "Night Starts", "theme time", "night_start") { clockLabel(it.nightStart) },
        CatalogEntry(this, "Night Ends", "theme time", "night_end") { clockLabel(it.nightEnd) },
        CatalogEntry(this, "Screen Color", "dark mode black white light background", "dark_mode") { it.darkMode.label },
        CatalogEntry(this, "Own Screen Color", "background", "background") { colorName(it.backgroundColor) },
        CatalogEntry(this, "Layered Tiles", "cards layers rows adaptive", "layered_tiles") { onOff(it.layersTiles) },
        CatalogEntry(this, "Fade Bars into the Screen", "gradient melt top black", "fade_bars") { onOff(it.fadesBars) },
        CatalogEntry(this, "Gradient", "bar flat shading", "gradient") { it.gradientLevel.label },
        CatalogEntry(this, "Contact Circles", "avatar picture initials", "avatar_style") { it.avatarStyle.label },
        CatalogEntry(this, "Circle Color", "avatar", "avatar_own_color") { colorName(it.avatarOwnColor) },
        CatalogEntry(this, "Circle Edge", "avatar glow", "circle_edge") { it.circleEdge.label },
        CatalogEntry(this, "Circle in Chats", "avatar bar outline", "bar_circle") { it.barCircle.label },
        CatalogEntry(this, "Color Each Contact", "photo automatic", "color_contacts") { onOff(it.colorsContacts) },
        CatalogEntry(this, "Theme Colors", "main accent second", "accent", "highlight") { "${colorName(it.accentColor)}, ${colorName(it.highlightColor)}" },
        CatalogEntry(this, "Secondary Buttons", "icon menu color", "button_color") { colorName(it.buttonColor) },
        CatalogEntry(this, "Bubble Colors", "sent received text", "bubble_sent", "bubble_received", "text_bubble_sent_", "text_bubble_received_") {
            listOf(it.receivedBubbleColor, it.sentBubbleColor, it.bubbleTextColor("", true), it.bubbleTextColor("", false)).let { colors -> if (colors.all { color -> color == 0 }) "Automatic" else colors.take(2).joinToString(", ", transform = ::colorName) }
        },
        CatalogEntry(this, "Send Button", "color arrow", "send_color") { colorName(it.sendButtonColor) },
        CatalogEntry(this, "Color Bubbles by SIM", "card dual", "color_by_sim") { onOff(it.colorBySim) },
        CatalogEntry(this, "Frosted Bars", "blur glass", "frosted_bars") { onOff(it.frostedBars) },
        CatalogEntry(this, "Follow the Time of Day", "bar color morning", "bars_by_time") { onOff(it.barsFollowTime) },
        CatalogEntry(this, "Floating Text Field", "round input pill", "pill_field") { onOff(it.pillTextField) },
        CatalogEntry(this, "Picture", "chat background wallpaper photo", "wallpaper") { if (it.wallpaperSince == 0L) "None" else "Yours" },
        CatalogEntry(this, "Shade", "chat background wallpaper dark", "wallpaper_shade") { it.wallpaperShade.label },
        CatalogEntry(this, "Bubble Style", "shape round arrow square", "bubble_shape") { it.bubbleShape.label },
        CatalogEntry(this, "Group Bubbles", "together status line", "group_bubbles") { onOff(it.groupBubbles) },
        CatalogEntry(this, "Big Emoji", "large smiley", "big_emoji") { onOff(it.bigEmoji) },
        CatalogEntry(this, "Emoji Style", "font smiley apple google", "emoji_style") { it.emojiStyle.label },
        CatalogEntry(this, "Emoji Skin Tone", "reactions hand", "skin_tone") { it.skinTone.label },
        CatalogEntry(this, "Smooth Motion", "animation", "smooth_motion") { onOff(it.smoothMotion) },
        CatalogEntry(this, "App Icon", "launcher color"),
        CatalogEntry(this, "Row Height", "chat list density compact roomy", "list_density") { it.listDensity.label },
        CatalogEntry(this, "Photos in the List", "thumbnail preview", "list_photos") { onOff(it.showsListPhotos) },
        CatalogEntry(this, "One-Handed List", "thumb reach lower", "list_lower") { onOff(it.startListLower) },
        CatalogEntry(this, "Text Font", "typeface letters", "text_font") { it.textFont.label },
        CatalogEntry(this, "Text Size", "larger smaller letters zoom", "text_size") { "${it.textSizeSp}" },
    )
} + with(SettingsPlace.ALERTS) {
    listOf(
        CatalogEntry(this, "Vibration", "buzz pattern", "vibration") { vibrationName(it.vibration) },
        CatalogEntry(this, "Android Settings", "sound ringtone channel pop-up"),
        CatalogEntry(this, "Icon", "status bar", "alert_icon") { it.alertIcon.label },
        CatalogEntry(this, "Wake the Screen", "light up display", "wake_screen") { onOff(it.wakesScreen) },
        CatalogEntry(this, "Repeat", "again remind", "alert_repeats") { if (it.alertRepeats == 0) "Off" else "${it.alertRepeats} times" },
        CatalogEntry(this, "Repeat After", "again minutes", "alert_repeat_minutes") { "${it.alertRepeatMinutes} minutes" },
        CatalogEntry(this, "Quiet Hours", "night silent do not disturb sleep", "quiet_hours") { onOff(it.hasQuietHours) },
        CatalogEntry(this, "Quiet From", "night silent sleep", "quiet_start") { clockLabel(it.quietStart) },
        CatalogEntry(this, "Quiet Until", "morning silent sleep", "quiet_end") { clockLabel(it.quietEnd) },
        CatalogEntry(this, "Add a New Message Button", "quick settings tile panel"),
        CatalogEntry(this, "Add a Quiet Button", "quick settings tile panel silent"),
        CatalogEntry(this, "Hide Google Messages' Notifications", "twice double", "hide_google") { onOff(it.hideGoogleNotifications) },
        CatalogEntry(this, "Hide \"Device pairing\"", "google notice", "hide_pairing") { onOff(it.hidePairingNotice) },
        CatalogEntry(this, "Silence Google Messages", "twice double sound"),
        CatalogEntry(this, "Chat Bubbles", "float over apps heads", "chat_bubbles") { onOff(it.chatBubbles) },
        CatalogEntry(this, "Allow Bubbles", "float"),
        CatalogEntry(this, "Popup", "quick reply window", "quick_reply") { it.quickReply.label },
        CatalogEntry(this, "Button 1", "notification action", "alert_button_0") { it.alertButtons[0].label },
        CatalogEntry(this, "Button 2", "notification action", "alert_button_1") { it.alertButtons[1].label },
        CatalogEntry(this, "Button 3", "notification action", "alert_button_2") { it.alertButtons[2].label },
        CatalogEntry(this, "Show Contact", "privacy name lock screen", "alert_contact") { onOff(it.showContactInAlerts) },
        CatalogEntry(this, "Show Message Text", "privacy preview lock screen", "alert_text") { onOff(it.showTextInAlerts) },
    )
} + with(SettingsPlace.FILTERS) {
    listOf(
        CatalogEntry(this, "Folders above the List", "tabs unread needs reply", "show_folders") { onOff(it.showFolders) },
        CatalogEntry(this, "Keep Codes out of All", "one-time verification", "keep_codes_out") { onOff(it.keepCodesOut) },
        CatalogEntry(this, "Delete Codes after a Day", "one-time verification", "delete_codes_since") { onOff(it.deleteCodesSince > 0) },
        CatalogEntry(this, "Spam Filter", "junk scam", "spam_filter") { onOff(it.isSpamFilterOn) },
        CatalogEntry(this, "Everyone I Don't Know", "spam strangers strict", "spam_unknown") { onOff(it.isEveryoneUnknownSpam) },
        CatalogEntry(this, "Words", "spam list", "spam_words") { "${it.spamWords.size} words" },
    )
} + with(SettingsPlace.RCS) {
    listOf(
        CatalogEntry(this, "Not Known Yet", "rcs status"),
        CatalogEntry(this, "Send Read Receipts", "seen privacy", "rcs_receipts") { onOff(it.sendReadReceipts) },
        CatalogEntry(this, "Show When I'm Typing", "indicator privacy", "rcs_send_typing") { onOff(it.sendTyping) },
        CatalogEntry(this, "Never Fall Back to SMS", "only rcs", "rcs_only") { onOff(it.onlyRcs) },
        CatalogEntry(this, "When RCS Is Down", "fallback broken", "rcs_down_plan") { it.rcsDownPlan.label },
        CatalogEntry(this, "Tell Me When RCS Is Slow", "not delivered resend", "slow_rcs_minutes") { if (it.slowRcsMinutes == 0) "Off" else "${it.slowRcsMinutes} minutes" },
        CatalogEntry(this, "Photo Size", "quality compress", "rcs_photo") { it.rcsPhotoSize.label },
        CatalogEntry(this, "Show When Others Type", "indicator dots", "rcs_show_typing") { onOff(it.showTyping) },
        CatalogEntry(this, "Show Delivered and Read", "status receipts", "rcs_status") { onOff(it.showRcsStatus) },
        CatalogEntry(this, "Sent RCS Bubble Color", "", "rcs_bubble") { colorName(it.rcsBubbleColor) },
        CatalogEntry(this, "Mark RCS Chats", "label badge", "rcs_mark") { onOff(it.markRcsChats) },
    )
} + with(SettingsPlace.SMS) {
    listOf(
        CatalogEntry(this, "Show Delivery Status", "sent delivered report", "sms_status") { onOff(it.showSmsStatus) },
        CatalogEntry(this, "Show SMS Character Counter", "length parts", "counter") { onOff(it.showCounter) },
        CatalogEntry(this, "Strip Accents & Diacritics", "quotes letters", "accent_rule") { it.accentRule.label },
        CatalogEntry(this, "Split Long SMS Messages", "parts cut", "split_sms") { onOff(it.splitLongSms) },
    )
} + with(SettingsPlace.MMS) {
    listOf(
        CatalogEntry(this, "Group Messages", "separately each person", "split_groups") { if (it.splitsGroups) "Separately" else "One group" },
        CatalogEntry(this, "Auto Save", "gallery pictures download", "auto_save_since") { onOff(it.autoSaveSince > 0) },
        CatalogEntry(this, "Carrier Send Limit", "picture size compress", "mms_photo") { if (it.mmsPhotoSize == PhotoSize.ORIGINAL) "No Limit" else it.mmsPhotoSize.label },
        CatalogEntry(this, "Save Storage Space", "smaller copy", "save_space") { onOff(it.saveStorageSpace) },
    )
} + with(SettingsPlace.BACKUP) {
    listOf(
        CatalogEntry(this, "Connect a Computer", "pc windows home nas pair"),
        CatalogEntry(this, "Back Up to It Now", "computer pc nas"), CatalogEntry(this, "Restore from It", "computer pc nas"),
        CatalogEntry(this, "Reach It from Anywhere", "computer pc tunnel cloudflare tailscale mobile data"),
        CatalogEntry(this, "Reply from the Computer", "pc windows desktop write", "replies_from_computer") { onOff(it.repliesFromComputer) },
        CatalogEntry(this, "Folder", "daily automatic"), CatalogEntry(this, "Back Up Now", "folder daily"), CatalogEntry(this, "Restore from a Folder", "import"),
        CatalogEntry(this, "Save a Backup", "zip export file"), CatalogEntry(this, "Restore a Backup", "zip import file"),
        CatalogEntry(this, "Last Backup", "status when"), CatalogEntry(this, "Google sign-in, SIM choices and trash", "not in the backup"),
    )
}

/** What was typed first in the title, then in the other words. Forgives typing mistakes, like the search for messages. */
fun findSettings(typed: String): List<CatalogEntry> {
    if (typed.isBlank()) return emptyList()
    val search = LooseSearch(typed)
    return SETTINGS_CATALOG.mapNotNull { entry ->
        val score = maxOf(search.match(entry.title)?.score?.plus(100) ?: 0, search.match("${entry.title} ${entry.words} ${entry.place.label}")?.score ?: 0)
        if (score == 0) null else entry to score
    }.sortedByDescending { it.second }.map { it.first }
}

/** A setting that isn't as it was in the beginning. */
class ChangedSetting(val entry: CatalogEntry, val now: String, val before: String)

fun changedSettings(settings: AppSettings, untouched: AppSettings): List<ChangedSetting> = SETTINGS_CATALOG.mapNotNull { entry ->
    val value = entry.value ?: return@mapNotNull null
    ChangedSetting(entry, value(settings), value(untouched)).takeIf { it.now != it.before }
}
