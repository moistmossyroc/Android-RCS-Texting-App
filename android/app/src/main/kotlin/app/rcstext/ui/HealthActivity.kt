package app.rcstext.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.text.format.Formatter
import android.widget.TextView
import app.rcstext.app
import app.rcstext.data.ComputerHealth
import app.rcstext.data.MessageRepository
import app.rcstext.data.askComputer
import app.rcstext.notify.ComputerLineService
import app.rcstext.notify.GoogleMessagesListener
import app.rcstext.utils.describeBattery
import app.rcstext.utils.describeLateness
import app.rcstext.utils.durationOf
import app.rcstext.utils.fullTime
import app.rcstext.utils.readBatteryUse
import kotlin.concurrent.thread

/** One look tells whether messages come in, go out and are kept. */
class HealthActivity : Activity(), MessageRepository.Listener {
    private lateinit var connection: TextView
    private lateinit var received: TextView
    private lateinit var lateness: TextView
    private lateinit var computer: TextView
    private lateinit var check: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = SettingsPage(this, "Health")
        page.section("Messages")
        connection = page.row("RCS", summary = "Checking") { openSetup() }
        received = page.row("Last Message Received", summary = "Checking")
        lateness = page.row("On Time", summary = "Checking")
        page.row("Look for Missing Messages", summary = checkLine())
        page.section("What It Needs")
        val canListen = getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(this, GoogleMessagesListener::class.java))
        page.row("Notification Access", if (canListen) "On" else "Off", "Wakes this app up when an RCS message comes in.") { openSetup() }
        val isUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        page.row("Unrestricted Battery", if (isUnrestricted) "On" else "Off", "Without it, Android may hold messages back while the phone sleeps.") { openSetup() }
        page.row("SMS without Google", if (app.repository.canUsePhone) "On" else "Off", "Sends SMS and MMS through the phone itself when RCS is down.") { openSetup() }
        page.section("Home Computer")
        val home = app.settings.homeComputer
        computer = page.row("Connection", summary = if (home == null) "No computer connected." else "Checking") { startActivity(Intent(this, BackupActivity::class.java)) }
        if (home != null) page.row("Last Backup", summary = app.settings.lastComputerBackupAt.let { if (it == 0L) "None yet" else fullTime(it) } + app.settings.lastComputerResult?.problem.orEmpty().let { if (it.isEmpty()) "" else "\n$it" })
        check = page.row("Is the Backup Fine?", summary = if (home == null) "Nothing to check." else "Checking")
        page.section("Battery")
        val battery = readBatteryUse(this)
        page.row("Since the Last Full Charge", summary = battery?.let { "${durationOf(it.onBatteryMs)} on battery.\n" + describeBattery(it) { bytes -> Formatter.formatShortFileSize(this, bytes) } } ?: "Android doesn't tell on this phone.")
        page.show()
        if (home != null) thread {
            val answer = askComputer(applicationContext, home)
            runOnUiThread { if (!isDestroyed) showComputer(answer) }
        }
    }

    private fun checkLine(): String {
        val (time, found) = app.repository.lastCheck
        return if (time == 0L) "Not checked yet. It runs once a day." else "Checked ${fullTime(time)}: " + when {
            found < 0 -> "some may be missing. Look at it under Settings > Look for Missing Messages."
            found == 0 -> "none missing."
            else -> "%,d brought back.".format(found)
        }
    }

    private fun showComputer(health: ComputerHealth?) {
        val isOpen = ComputerLineService.isConnected
        computer.text = when {
            health == null -> "Can't be reached right now."
            isOpen -> "Connected ${health.way}. New messages show there, and replies go out from here."
            app.settings.repliesFromComputer -> "Can be reached ${health.way}, but the line for replies isn't open yet."
            else -> "Can be reached ${health.way}. Reply from the Computer is off."
        }
        check.text = when {
            health == null -> "Only the computer knows."
            health.problem.isNotEmpty() -> health.problem
            health.checkedAt == 0L -> "Not checked yet. The computer looks once a month."
            else -> "Yes. Checked ${fullTime(health.checkedAt)}: the messages open and no file is missing."
        }
    }

    private fun openSetup() = startActivity(Intent(this, SetupActivity::class.java))

    override fun onStart() {
        super.onStart()
        app.repository.addListener(this)
        onDataChanged()
    }

    override fun onStop() { app.repository.removeListener(this); super.onStop() }

    override fun onDataChanged() {
        connection.text = app.repository.syncLine.text
        app.repository.load({ it.lastReceivedAt() to it.lateness(System.currentTimeMillis() - WEEK_MS) }) { (last, late) ->
            received.text = if (last == 0L) "None yet" else fullTime(last)
            lateness.text = describeLateness(late)
        }
    }

    private companion object { const val WEEK_MS = 7 * 86_400_000L }
}
