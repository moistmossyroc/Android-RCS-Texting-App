package app.rcstext.data

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import app.rcstext.model.ConnectionState
import app.rcstext.notify.GoogleMessagesListener
import app.rcstext.utils.BRIDGE_PATIENCE_MS
import app.rcstext.utils.BridgeFacts
import app.rcstext.utils.BridgeProblem
import app.rcstext.utils.EventLog
import app.rcstext.utils.findBridgeProblem
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Notices when the way to Google Messages is broken, restarts it once by itself, and only then speaks up.
 * Everything runs on [worker]. Times leave out deep sleep, or every nap would look like a failure.
 */
class BridgeHealth(
    private val context: Context, private val worker: ScheduledExecutorService, private val isLive: () -> Boolean, private val isPaired: () -> Boolean,
    private val restart: () -> Unit, private val onChanged: (BridgeProblem?) -> Unit,
) {
    private val stored = context.getSharedPreferences("bridge_health", Context.MODE_PRIVATE)
    private val startedAt = SystemClock.uptimeMillis()
    private var failingSince = 0L
    private var silentSince = 0L
    private var wasRestarted = false
    private var hasReported = false // the first check also clears an alert left from before a restart

    @Volatile var problem: BridgeProblem? = null
        private set

    /** Known from before this class existed, so a pairing that was already broken shows too. */
    fun wasWorking() {
        if (!stored.contains(WAS_PAIRED)) stored.edit().putBoolean(WAS_PAIRED, true).apply()
        check()
    }

    fun onConnecting() {
        if (isLive() || !isPaired()) return
        if (failingSince == 0L) { failingSince = SystemClock.uptimeMillis(); wasRestarted = false }
        checkLater()
    }

    fun onSynced() {
        failingSince = 0
        silentSince = 0
        wasRestarted = false
        if (!stored.getBoolean(WAS_PAIRED, false) || stored.getBoolean(SIGNED_OUT, false)) stored.edit().putBoolean(WAS_PAIRED, true).putBoolean(SIGNED_OUT, false).apply()
        check()
    }

    fun onState(state: ConnectionState) {
        if (state == ConnectionState.UNPAIRED && stored.getBoolean(WAS_PAIRED, false)) stored.edit().putBoolean(SIGNED_OUT, true).apply()
        if (state == ConnectionState.PAIRED) stored.edit().putBoolean(WAS_PAIRED, true).putBoolean(SIGNED_OUT, false).apply()
        when {
            state != ConnectionState.PHONE_SILENT -> silentSince = 0
            silentSince == 0L -> { silentSince = SystemClock.uptimeMillis(); checkLater() }
        }
        when {
            isLive() || state == ConnectionState.PAIRED -> { failingSince = 0; wasRestarted = false } // also after a short drop, when no new sync follows
            state == ConnectionState.ERROR || state == ConnectionState.RETRYING -> onConnecting()
        }
        check()
    }

    fun onBridgeStopped() { silentSince = 0; onConnecting() }
    /** Closed on purpose, so the clocks stop. A problem that was already found stays until a sync proves it gone. */
    fun onClosed() {
        silentSince = 0
        if (problem == null) failingSince = 0
    }

    /** The user took the pairing away, so nothing is wrong. */
    fun forget() {
        stored.edit().clear().apply()
        failingSince = 0
        check()
    }

    fun check() {
        val now = SystemClock.uptimeMillis()
        // No internet is not a broken bridge, and a phone that is silent has its own flag.
        if (failingSince != 0L && (silentSince != 0L || !isOnline())) failingSince = now
        if (failingSince != 0L && !wasRestarted && now - failingSince > BRIDGE_PATIENCE_MS) {
            wasRestarted = true
            failingSince = now
            EventLog.add("bridge doesn't connect, restarting it")
            restart()
            checkLater()
        }
        val canSeeAlerts = canSeeAlerts()
        if (canSeeAlerts && !GoogleMessagesListener.isRunning && now - startedAt > LISTENER_START_MS) {
            EventLog.add("notification listener isn't running, asking for it")
            NotificationListenerService.requestRebind(listener)
        }
        val found = findBridgeProblem(BridgeFacts(
            wasPaired = stored.getBoolean(WAS_PAIRED, false), isPaired = isPaired(), isSignedOut = stored.getBoolean(SIGNED_OUT, false), canSeeAlerts = canSeeAlerts,
            silentFor = if (silentSince == 0L) 0 else now - silentSince, failingFor = if (failingSince == 0L) 0 else now - failingSince, wasRestarted = wasRestarted,
        ))
        if (found == problem && hasReported) return
        val isFirstAllClear = !hasReported && found == null
        hasReported = true
        problem = found
        if (!isFirstAllClear) EventLog.add(if (found == null) "bridge healthy again" else "BRIDGE PROBLEM: ${found.name}")
        onChanged(found)
    }

    private fun checkLater() { worker.schedule(::check, BRIDGE_PATIENCE_MS + 1_000, TimeUnit.MILLISECONDS) }

    private val listener = ComponentName(context, GoogleMessagesListener::class.java)
    private fun canSeeAlerts() = context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(listener)

    private fun isOnline(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private companion object {
        const val WAS_PAIRED = "was_paired"
        const val SIGNED_OUT = "signed_out"
        const val LISTENER_START_MS = 30_000L
    }
}
