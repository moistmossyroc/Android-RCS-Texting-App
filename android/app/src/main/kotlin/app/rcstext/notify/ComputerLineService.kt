package app.rcstext.notify

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.rcstext.app
import app.rcstext.data.ComputerLink
import app.rcstext.data.ComputerNews
import app.rcstext.data.HomeComputer
import app.rcstext.data.LineAnswer
import app.rcstext.data.MessageRepository
import app.rcstext.data.RefusedException
import app.rcstext.data.reachComputer
import app.rcstext.utils.EventLog
import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Keeps one connection to the home computer open, so what is written there goes out from this phone, and what comes in here
 * shows there. Off until the user turns it on. Almost all of the time it only waits.
 */
class ComputerLineService : Service() {
    /** One connection, from when it was made until it breaks. */
    private inner class Line(val link: ComputerLink) {
        private val news = ComputerNews(this@ComputerLineService, app.repository.storeForComputer)
        private val changes = Semaphore(1)
        @Volatile var isBroken = false

        fun noteChange() = changes.release()

        /** Everything that changes in a short while goes together. */
        fun sendChanges() {
            try {
                while (!isBroken && isRunning) {
                    if (!changes.tryAcquire(5, TimeUnit.MINUTES)) continue
                    Thread.sleep(GATHER_MS)
                    changes.drainPermits()
                    awake { synchronized(news) { sendNews() } }
                }
            } catch (_: InterruptedException) {} catch (error: Exception) { noteBroken(error) }
        }

        private fun sendNews() {
            try { news.send(link) } catch (refused: RefusedException) {
                // It may show another backup by now, which the line tells us. Whatever else it is, replies still have to get here.
                if (refused.status == NOT_PAIRED) throw refused
                if (refused.status != CONFLICT) EventLog.addError("telling the computer what is new", refused)
            }
        }

        fun waitForReplies() {
            var taken = emptyList<String>()
            var refused = emptyList<String>()
            var copy = 0L
            while (isRunning && !isBroken) {
                val answer = LineAnswer.read(link.get("/line?copy=$copy&taken=${taken.joinToString(",")}&refused=${refused.joinToString(",")}", HELD_MS) { it.readBytes().decodeToString() })
                connectedNow(true)
                copy = answer.copy
                awake {
                    val (sent, notSent) = answer.replies.partition { app.repository.sendForComputer(it) }
                    taken = sent.map { it.id }
                    refused = notSent.map { it.id }
                    if (answer.replies.isNotEmpty()) EventLog.add("from the computer: ${taken.size} to send, ${refused.size} refused")
                    synchronized(news) {
                        if (!news.isAbout(copy)) news.startOver(copy)
                        sendNews() // before the computer hears it was taken, so it never disappears there in between
                    }
                }
            }
        }

        private fun noteBroken(error: Exception) { if (!isBroken) { isBroken = true; EventLog.addError("telling the computer what is new", error) } }
    }

    private lateinit var wakeLock: PowerManager.WakeLock
    @Volatile private var isRunning = false
    @Volatile private var line: Line? = null
    private val tryNow = Semaphore(0)
    private val onDataChanged = MessageRepository.Listener { line?.noteChange() }
    private val onNetwork = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { tryNow.release() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showNotification()
        if (app.settings.homeComputer == null || !app.settings.repliesFromComputer) { stopSelf(); return START_NOT_STICKY }
        tryNow.release()
        if (isRunning) return START_STICKY
        isRunning = true
        // Counted, because both threads can need it at the same time.
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rcstext:computer")
        app.repository.addListener(onDataChanged)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(onNetwork)
        thread(name = "computer line") { stayConnected() }
        return START_STICKY
    }

    private fun stayConnected() {
        var failures = 0
        while (isRunning) {
            val computer = app.settings.homeComputer ?: break
            val startedAt = System.nanoTime()
            try { useLine(computer) } catch (refused: RefusedException) {
                if (refused.status == NOT_PAIRED) { EventLog.add("the computer doesn't know this phone any more"); break }
            } catch (_: IOException) {} catch (error: Exception) { EventLog.addError("the line to the computer", error) }
            connectedNow(false)
            if (!isRunning) break
            failures = if (System.nanoTime() - startedAt > LASTED_NS) 0 else failures + 1
            tryNow.drainPermits()
            tryNow.tryAcquire(waitAfter(failures), TimeUnit.MILLISECONDS)
        }
        stopSelf()
    }

    private fun useLine(computer: HomeComputer) {
        val link = awake { reachComputer(this, computer) } ?: throw IOException("nowhere")
        val current = Line(link).also { line = it }
        val teller = thread(name = "computer news") { current.sendChanges() }
        try { current.waitForReplies() } finally { line = null; current.isBroken = true; teller.interrupt() }
    }

    private inline fun <T> awake(work: () -> T): T {
        wakeLock.acquire(AWAKE_MS)
        try { return work() } finally { runCatching { wakeLock.release() } } // it may have run out
    }

    private fun connectedNow(isIt: Boolean) {
        if (isConnected == isIt) return
        isConnected = isIt
        if (isRunning) showNotification()
    }

    private fun showNotification() {
        val notification = app.notifier.computerLine(isConnected)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(NOTIFICATION, notification)
    }

    override fun onDestroy() {
        if (isRunning) {
            app.repository.removeListener(onDataChanged)
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(onNetwork)
        }
        isRunning = false
        isConnected = false
        line?.isBroken = true
        tryNow.release()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION = 9
        private const val NOT_PAIRED = 401
        private const val CONFLICT = 409
        private const val GATHER_MS = 700L
        private const val AWAKE_MS = 60_000L
        private const val HELD_MS = 5 * 60_000 // the computer answers within 4 minutes
        private const val LASTED_NS = 60_000_000_000L

        @Volatile var isConnected = false
            private set

        /** Soon at first, then every five minutes. A network that comes back is tried at once. */
        fun waitAfter(failures: Int): Long = (2_000L shl failures.coerceIn(0, 8)).coerceAtMost(5 * 60_000L)

        /** Starts or stops it, whichever the settings say. */
        fun update(context: Context) {
            val service = Intent(context, ComputerLineService::class.java)
            val settings = context.app.settings
            if (settings.homeComputer == null || !settings.repliesFromComputer) { context.stopService(service); return }
            // Android refuses this in the background when battery use is restricted. Then it starts with the app.
            runCatching { context.startForegroundService(service) }.onFailure { EventLog.addError("starting the line to the computer", it) }
        }
    }
}
