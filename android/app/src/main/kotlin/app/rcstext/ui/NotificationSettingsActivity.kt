package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.app
import app.rcstext.notify.NewMessageTile
import app.rcstext.notify.QuietTile
import app.rcstext.notify.offerTile
import app.rcstext.utils.Vibration
import app.rcstext.utils.clockLabel
import app.rcstext.utils.vibrationName

class NotificationSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        val page = SettingsPage(this, "Customize Notifications")
        page.section("Notification Style")
        page.row("Vibration", vibrationName(settings.vibration), "For every chat without its own.") {
            chooseVibration(settings.vibration, canFollow = false) { chosen ->
                settings.vibration = chosen ?: Vibration.PHONE_DEFAULT
                app.notifier.applyAlertSettings(null)
                recreate()
            }
        }
        page.row("Android Settings", summary = "Sound and pop-up for every chat without its own.") { startActivity(app.notifier.settingsIntent(null)) }
        page.choice("Icon", AlertIcon.entries, settings.alertIcon, { it.label }, "In the status bar.", preview = { icon ->
            row().apply {
                addView(ImageView(context).apply { setImageResource(icon.drawable); imageTintList = ColorStateList.valueOf(currentPalette().text) }, LinearLayout.LayoutParams(dp(24), dp(24)))
                addView(label(icon.label, 17, currentPalette().text).apply { setPadding(dp(16), 0, 0, 0) })
            }
        }) { settings.alertIcon = it }
        page.switch("Wake the Screen", settings.wakesScreen, "Lights up for a few seconds. Never for silent or muted chats.") { settings.wakesScreen = it }
        page.choice("Repeat", listOf(0, 1, 2, 3, 5, 10), settings.alertRepeats, { when (it) { 0 -> "Off"; 1 -> "Once"; else -> "$it times" } }, "Rings again until you open, answer or swipe away the alert.") { settings.alertRepeats = it }
        if (settings.alertRepeats > 0) page.choice("Repeat After", listOf(1, 2, 5, 10, 15, 30), settings.alertRepeatMinutes, { if (it == 1) "1 minute" else "$it minutes" }) { settings.alertRepeatMinutes = it }
        page.switch("Quiet Hours", settings.hasQuietHours, "Alerts still come, but without sound, vibration or popup. Emergency contacts ring. You choose those in each chat's settings.") { settings.hasQuietHours = it }
        if (settings.hasQuietHours) {
            page.row("Quiet From", clockLabel(settings.quietStart)) { chooseClock("Quiet From", settings.quietStart) { settings.quietStart = it; recreate() } }
            page.row("Quiet Until", clockLabel(settings.quietEnd)) { chooseClock("Quiet Until", settings.quietEnd) { settings.quietEnd = it; recreate() } }
        }
        page.section("Quick Settings")
        page.row("Add a New Message Button", summary = "To the panel you pull down from the top.") { offerTile(NewMessageTile::class.java, "New message", R.drawable.ic_new, ::showToast) }
        page.row("Add a Quiet Button", summary = "One tap silences all alerts until ${clockLabel(settings.quietEnd)}, except from emergency contacts. Another tap ends it.") { offerTile(QuietTile::class.java, "Quiet messages", R.drawable.ic_moon, ::showToast) }
        page.section("Google Messages")
        page.switch("Hide Google Messages' Notifications", settings.hideGoogleNotifications, "When off, you may see each message twice.") {
            settings.hideGoogleNotifications = it
        }
        page.switch("Hide \"Device pairing\"", settings.hidePairingNotice, "Google posts it each time this app connects. The sync icon above your chats replaces it.") {
            settings.hidePairingNotice = it
        }
        page.row("Silence Google Messages", summary = "Its alerts vibrate and ring too. Set its Incoming messages to Silent there, but don't turn them off: they wake this app up.") {
            runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, "com.google.android.apps.messaging")) }
                .onFailure { showToast("Couldn't open that page") }
        }
        page.section("Floating Bubbles")
        page.switch("Chat Bubbles", settings.chatBubbles, "New messages can float over other apps. Hold a chat's name for Float This Chat. Never for locked chats.") {
            settings.chatBubbles = it
            if (it && !app.notifier.bubbles.isAllowed) openBubbleSettings()
        }
        if (settings.chatBubbles) page.row("Allow Bubbles", if (app.notifier.bubbles.isAllowed) "On" else "Off", "Android decides which chats may. On Samsung, also set Settings > Notifications > Advanced settings > Floating notifications to Bubbles.", onClick = ::openBubbleSettings)
        page.section("Quick Reply")
        page.choice("Popup", QuickReply.entries, settings.quickReply, { it.label }, "Answer in a small window without leaving what you are doing.") {
            settings.quickReply = it
            if (it == QuickReply.BY_ITSELF && !Settings.canDrawOverlays(this)) {
                showToast("Turn on Appear on top for MMR Messages")
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            }
        }
        settings.alertButtons.forEachIndexed { index, button ->
            page.choice("Button ${index + 1}", AlertButton.entries, button, { it.label }, if (index == 0) "A code, number or address in the message takes the place of the last one." else "") { chosen ->
                settings.alertButtons = settings.alertButtons.toMutableList().also { it[index] = chosen }
            }
        }
        page.section("Privacy")
        page.switch("Show Contact", settings.showContactInAlerts) { settings.showContactInAlerts = it }
        page.switch("Show Message Text", settings.showTextInAlerts) { settings.showTextInAlerts = it }
        page.show()
    }
}

fun Activity.openBubbleSettings() {
    runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }.onFailure { showToast("Couldn't open that page") }
}
