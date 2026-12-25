package app.rcstext.bridge

import android.content.Context
import app.rcstext.utils.EventLog
import java.io.File
import java.net.InetAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/**
 * Runs the Go bridge as a child process. Every method and callback runs on [worker], so there are no locks.
 */
class BridgeProcess(
    private val context: Context,
    private val worker: ScheduledExecutorService,
    private val onEvent: (BridgeEvent) -> Unit,
    private val onStopped: (reason: String) -> Unit,
) {
    private val blockingWork: ExecutorService = Executors.newCachedThreadPool()
    private var process: Process? = null

    val isPaired: Boolean get() = File(context.filesDir, "session.json").exists()

    fun send(line: String) {
        val running = process ?: start() ?: return
        write(running, line)
    }

    fun stop() {
        val running = process ?: return
        process = null
        running.destroy()
    }

    private fun write(target: Process, line: String) {
        runCatching {
            target.outputStream.write((line + "\n").toByteArray())
            target.outputStream.flush()
        }.onFailure { EventLog.add("bridge write failed: ${it.javaClass.simpleName}") }
    }

    private fun start(): Process? = runCatching {
        val executable = context.applicationInfo.nativeLibraryDir + "/libbridge.so"
        ProcessBuilder(executable, context.filesDir.absolutePath).apply {
            environment()["SSL_CERT_DIR"] = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts"
            environment()["TMPDIR"] = context.cacheDir.absolutePath
        }.start()
    }.onSuccess { started ->
        process = started
        EventLog.add("bridge started")
        blockingWork.execute { readEvents(started) }
        blockingWork.execute { drainErrors(started) }
    }.onFailure { onStopped("Bridge would not start: ${it.message}") }.getOrNull()

    private fun readEvents(source: Process) {
        runCatching {
            source.inputStream.bufferedReader().forEachLine { line ->
                val event = runCatching { BridgeProtocol.parse(line) }.getOrElse {
                    EventLog.add("unreadable bridge event: ${it.javaClass.simpleName}")
                    BridgeEvent.Ignored
                }
                if (event is BridgeEvent.DnsLookup) blockingWork.execute { answerLookup(source, event) }
                else worker.execute { if (source === process) EventLog.catching("handling ${event.javaClass.simpleName}") { onEvent(event) } }
            }
        }
        val exitCode = source.waitFor()
        worker.execute {
            if (source === process) {
                process = null
                onStopped("Bridge stopped (code $exitCode)")
            }
        }
    }

    /** Only counts lines: a crash dump could contain message data. */
    private fun drainErrors(source: Process) {
        val lineCount = runCatching { source.errorStream.bufferedReader().lineSequence().count() }.getOrDefault(0)
        if (lineCount > 0) EventLog.add("bridge wrote $lineCount error lines")
    }

    /** Go can't read Android's DNS settings, so the bridge asks us. */
    private fun answerLookup(source: Process, request: BridgeEvent.DnsLookup) {
        val addresses = runCatching { InetAddress.getAllByName(request.host).mapNotNull { it.hostAddress } }
            .getOrElse { EventLog.add("DNS failed for ${request.host}"); emptyList() }
        worker.execute { if (source === process) write(source, BridgeProtocol.dnsAnswer(request.requestId, addresses)) }
    }
}
