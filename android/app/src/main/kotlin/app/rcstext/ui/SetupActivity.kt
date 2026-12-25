package app.rcstext.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import app.rcstext.app
import app.rcstext.data.MessageRepository
import app.rcstext.model.HistorySummary
import app.rcstext.notify.GoogleMessagesListener
import app.rcstext.utils.EventLog

class SetupActivity : Activity(), MessageRepository.Listener {
    private lateinit var palette: Palette
    private lateinit var body: LinearLayout
    private var summary: HistorySummary? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = app.settings.palette(resources.configuration)
        body = column().apply { setPadding(dp(16), dp(12), dp(16), dp(16)) }
        setScreen(palette, pageToolbar(palette, "Connection"), ScrollView(this).apply { addView(body) })
    }

    override fun onStart() {
        super.onStart()
        app.repository.addListener(this)
        app.repository.onScreenShown(null)
        onDataChanged()
    }

    override fun onResume() { super.onResume(); render() }

    override fun onStop() {
        app.repository.removeListener(this)
        app.repository.onScreenHidden(null)
        super.onStop()
    }

    override fun onDataChanged() = app.repository.load({ it.summary() }) { summary = it; render() }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == 2 && results.isNotEmpty() && !app.repository.canUsePhone) explainSmsRefused()
        render()
    }

    private fun render() {
        val connection = app.repository.connection
        val isPaired = app.repository.isPaired
        body.removeAllViews()
        app.repository.bridgeProblem?.let { problem -> body.addView(BridgeBanner(this).apply { show(problem) }.view, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) }) }
        body.addView(label(listOf(connection.state.label, connection.error).filter { it.isNotEmpty() }.joinToString(": "), 14, palette.dimText))

        val canNotify = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        addStep("1. Show notifications", canNotify, "Allow") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val canListen = getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(this, GoogleMessagesListener::class.java))
        addStep("2. Notification access (the wake-up)", canListen, "Open") {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val isUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        addStep("3. Unrestricted battery", isUnrestricted, "Allow", ::askForUnrestrictedBattery)
        addStep("4. Pair with Google Messages", isPaired, "Sign in") {
            if (canListen) startActivity(Intent(this, GoogleSignInActivity::class.java)) else toast("Do step 2 first")
        }
        if (!app.repository.canUsePhone) addStep("5. SMS and MMS without Google", false, "Allow") { requestPermissions(SEND_PERMISSIONS, 2) }
        if (!isPaired) {
            body.addView(label("Signs in on Google's own page. This app then keeps the sign-in in its private storage, " +
                "and only sends it to Google. Unpair removes it.", 13, palette.dimText))
            addButton("Use a QR code instead") { if (canListen) app.repository.pair() else toast("Do step 2 first") }
        }
        if (connection.pairingEmoji.isNotEmpty()) showPairingEmoji(connection.pairingEmoji)
        val pairingCode = connection.pairingCode
        if (pairingCode != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            showPairingCode(pairingCode.pageUrl, Base64.decode(pairingCode.pngBase64, Base64.DEFAULT))
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        showHistory()
        if (isPaired) addButton("Unpair", ::confirmUnpair)
        addButton("Copy log", ::copyLog)
    }

    private fun showHistory() {
        val totals = summary ?: return
        val progress = app.repository.progress
        body.addView(label("Your messages", 18, palette.text).apply { setPadding(0, dp(20), 0, dp(4)) })
        body.addView(label(progress?.label ?: "Nothing left to do", 16, palette.accent))
        if (progress != null) {
            body.addView(progressBar(palette).apply { this.progress = progress.percent }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val counts = "%,d messages in %,d chats".format(totals.messages, totals.chats)
        val unmatched = when {
            totals.unmatchedChats == 0 -> ""
            progress != null -> "\n%,d chats still to match".format(totals.unmatchedChats)
            else -> "\n%,d older chats are read-only: Google Messages didn't list them".format(totals.unmatchedChats)
        }
        body.addView(label(counts + if (app.repository.isPaired) unmatched else "", 14, palette.dimText))
    }

    private fun showPairingEmoji(emoji: String) {
        body.addView(label(emoji, 96, palette.text).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(MATCH, WRAP))
        body.addView(label("Remember this emoji. Open Google Messages now and tap the same one when it asks.", 18, palette.text))
        addButton("Open Google Messages") {
            packageManager.getLaunchIntentForPackage("com.google.android.apps.messaging")?.let(::open)
        }
    }

    private fun showPairingCode(pageUrl: String, png: ByteArray) {
        val instructions = if (pageUrl.isEmpty()) "Connect to Wi-Fi and tap Pair again to show the code on another screen."
        else "On your PC, open this address:\n\n$pageUrl\n\nThen in Google Messages tap your profile picture, " +
            "Device pairing, QR code scanner, and scan the PC screen."
        body.addView(label(instructions, 16, palette.text).apply { setTextIsSelectable(true) })
        body.addView(
            ImageView(this).apply { setImageBitmap(BitmapFactory.decodeByteArray(png, 0, png.size)) },
            LinearLayout.LayoutParams(dp(260), dp(260)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12) },
        )
    }

    private fun addStep(title: String, isDone: Boolean, action: String, onClick: () -> Unit) {
        body.addView(row().apply {
            minimumHeight = dp(56)
            addView(label(title, 16, palette.text), stretch())
            if (isDone) addView(label("Done", 15, palette.accent)) else addView(button(action, onClick))
        })
    }

    private fun addButton(title: String, onClick: () -> Unit) = body.addView(button(title, onClick), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })

    private fun button(title: String, onClick: () -> Unit) = label(title, 15, palette.onAccent).apply {
        gravity = Gravity.CENTER
        background = barGradient(palette.accent).apply { cornerRadius = dp(20).toFloat() }
        setPadding(dp(18), dp(9), dp(18), dp(9))
        setOnClickListener { onClick() }
    }

    @SuppressLint("BatteryLife") // sideloaded, and the wake-up depends on it
    private fun askForUnrestrictedBattery() =
        open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    private fun confirmUnpair() {
        confirm("Remove the pairing?", "Sending and RCS stop until you pair again. Your saved messages stay on this phone.", "Unpair") { app.repository.unpair() }
    }

    private fun copyLog() {
        val header = "${Build.MODEL}, Android ${Build.VERSION.RELEASE}, state ${app.repository.connection.state}\n"
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("log", header + EventLog.text()))
        toast("Copied")
    }

    private fun open(intent: Intent) { runCatching { startActivity(intent) }.onFailure { toast("Couldn't open that page") } }
    private fun toast(text: String) = showToast(text)
}
