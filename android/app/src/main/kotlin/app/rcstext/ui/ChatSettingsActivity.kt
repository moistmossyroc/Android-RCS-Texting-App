package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import app.rcstext.app
import app.rcstext.model.Conversation

/** One chat's own settings, like Textra's "Customize" page. */
class ChatSettingsActivity : Activity(), ShowsChat {
    override val shownChatId: String? get() = intent.getStringExtra(EXTRA_CONVERSATION)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_CONVERSATION) ?: return finish()
        app.repository.load({ it.conversation(id) }) { chat -> if (chat == null) finish() else if (!isDestroyed) show(chat) }
    }

    private fun show(chat: Conversation) {
        val settings = app.settings
        val id = chat.id
        val base = settings.palette(resources.configuration)
        val page = SettingsPage(this, "For ${chat.name.ifEmpty { "Unknown" }}")
        page.section("Look")
        page.color(themeColorName(chat), settings.contactColor(id).takeIf { it != 0 } ?: base.accent) { settings.setChatColor(chat, it) }
        val bubbles = settings.bubbleColors(id, base)
        page.bubbleColors(bubbles) {
            showBubbleColorDialog(bubbles, onReset = {
                listOf(true, false).forEach { settings.setChatBubbleColor(id, it, 0); settings.setBubbleTextColor(id, it, 0) }
            }) { isIncoming, pick ->
                settings.setChatBubbleColor(id, isIncoming, pick.color)
                settings.setBubbleTextColor(id, isIncoming, pick.textColor)
            }
        }
        val wallpaper = settings.chatWallpaper(id)
        page.row("Background", when (wallpaper) { 0L -> "Default"; NO_WALLPAPER -> "None"; else -> "Its own" }, "The picture behind the messages.") {
            choose("Background", listOf("Same as every chat", "None", "Choose a picture"), -1) { choice ->
                if (choice == 2) return@choose pickWallpaper(PICK_WALLPAPER)
                settings.setChatWallpaper(id, if (choice == 0) 0 else NO_WALLPAPER)
                deleteWallpaper(this, id)
                recreate()
            }
        }
        if (wallpaper > 0) page.choice("Shade", WallpaperShade.entries, settings.chatWallpaperShade(id), { it.label }, "Keeps text readable.") { settings.setChatWallpaperShade(id, it) }
        page.row("Chat Name", summary = chat.name) {
            askText("Name for this chat (empty for the original)", chat.name) { app.repository.rename(id, it); recreate() }
        }
        page.section("Notifications")
        val urgentHint = if (settings.isUrgent(id) && !app.notifier.canPassDoNotDisturb) "Rings when the phone is silent, but not yet during Do Not Disturb. Turn that on below."
        else "Rings at your alarm volume and lights up the screen, also when the phone is silent, during Do Not Disturb and in your quiet hours."
        page.switch("Emergency Contact", settings.isUrgent(id), urgentHint) { isOn ->
            settings.setUrgent(id, isOn)
            if (isOn && chat.isMuted) app.repository.setMuted(listOf(id), false)
            if (isOn && !app.notifier.canPassDoNotDisturb) askForDoNotDisturb()
        }
        if (settings.isUrgent(id) && !app.notifier.canPassDoNotDisturb) page.row("Allow During Do Not Disturb", summary = "Android asks for this once, for the whole app.") { askForDoNotDisturb() }
        page.row("Vibration", chatVibrationName(settings.chatVibration(id))) {
            chooseVibration(settings.chatVibration(id), canFollow = true) { chosen ->
                settings.setChatVibration(id, chosen)
                app.notifier.applyAlertSettings(chat)
                recreate()
            }
        }
        page.row("Android Settings", summary = "Sound and pop-up for this chat.") { startActivity(app.notifier.settingsIntent(chat)) }
        page.switch("Mute", chat.isMuted, "No notifications for this chat.") { app.repository.setMuted(listOf(id), it) }
        if (chat.isRcs) {
            fun name(isOn: Boolean?) = when (isOn) { null -> "Default"; true -> "On"; false -> "Off" }
            page.section("RCS Privacy")
            page.choice("Send Read Receipts", listOf(null, true, false), settings.chatReceipts(id), ::name, "Default is ${name(settings.sendReadReceipts)}.") { settings.setChatReceipts(id, it) }
            page.choice("Show When I'm Typing", listOf(null, true, false), settings.chatTyping(id), ::name, "Default is ${name(settings.sendTyping)}.") { settings.setChatTyping(id, it) }
        }
        page.section("Sending")
        page.choice("Send Delay", listOf(null) + SEND_DELAYS, settings.chatSendDelay(id), { if (it == null) "Default" else sendDelayLabel(it) }) { settings.setChatSendDelay(id, it) }
        page.row("Signatures", summary = settings.chatSignature(id)?.ifEmpty { "None" } ?: "Default") {
            choose("Signature", listOf("Default", "None", "Its own"), -1) { choice ->
                if (choice < 2) { settings.setChatSignature(id, if (choice == 0) null else ""); recreate() }
                else askText("Signature", settings.chatSignature(id).orEmpty()) { settings.setChatSignature(id, it); recreate() }
            }
        }
        page.section("Nuisance Control")
        page.switch("Blocklist", chat.isBlocked, "Hide this chat and its notifications. Google Messages still shows it.") { app.repository.setBlocked(listOf(id), it) }
        page.show()
    }

    private fun askForDoNotDisturb() {
        showToast("Turn on MMR Messages")
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }.onFailure { showToast("Couldn't open that page") }
    }

    /** Back from Android's page, where the permission may have been given. */
    override fun onRestart() { super.onRestart(); recreate() }

    @Deprecated("The replacement needs androidx.activity, which this app does without")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val picture = data?.data ?: return
        val id = shownChatId ?: return
        if (requestCode == PICK_WALLPAPER && resultCode == RESULT_OK) keepWallpaper(picture, id) { app.settings.setChatWallpaper(id, it) }
    }

    companion object {
        private const val PICK_WALLPAPER = 1
        private const val EXTRA_CONVERSATION = "conversation"
        fun intent(context: Context, conversationId: String): Intent =
            Intent(context, ChatSettingsActivity::class.java).putExtra(EXTRA_CONVERSATION, conversationId)
    }
}
