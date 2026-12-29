package app.rcstext.data

import android.content.Context
import app.rcstext.utils.EventLog
import app.rcstext.utils.isOnLocalNetwork
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate

/** Stored by name. */
enum class ComputerResult(val problem: String) {
    DONE(""), STOPPED(""),
    NOT_FOUND("Can't reach the computer. Is it on, with MMR Messages running, and can this phone reach it?"),
    NOT_PAIRED("The computer doesn't know this phone any more. Connect it again."),
    FOLDER_AWAY("The computer can't reach its backup folder. Is that drive connected?"),
    FULL("The drive with the backup is full."),
    FAILED("The backup broke off. The next one goes on from there."),
}

internal fun resultOf(error: Throwable): ComputerResult = when ((error as? RefusedException)?.status) {
    401 -> ComputerResult.NOT_PAIRED
    503 -> ComputerResult.FOLDER_AWAY
    507 -> ComputerResult.FULL
    else -> ComputerResult.FAILED
}

private fun readSizes(input: InputStream): Map<String, Long> =
    JSONObject(input.readBytes().decodeToString()).let { sizes -> sizes.keys().asSequence().associateWith(sizes::getLong) }

/** How long to wait after each try that fails, before the next one. */
private val TRY_AGAIN_AFTER_MS = longArrayOf(2_000, 8_000, 20_000, 40_000)

/** With `adb reverse tcp:47820 tcp:47820` on the computer. Without it, this fails at once. */
private const val OVER_THE_CABLE = "127.0.0.1"
private const val HELLO_MS = 15_000

/**
 * Over the cable, at home where it was last, wherever it answers there now, or through the tunnel from outside. Null when it is
 * nowhere. Refusals come out as [RefusedException].
 */
internal fun reachComputer(context: Context, computer: HomeComputer): ComputerLink? {
    val tried = HashSet<Pair<String, Int>>()
    fun attempt(address: String, port: Int): ComputerLink? {
        if (!tried.add(address to port)) return null
        val link = ComputerLink(address, port, computer.fingerprint, computer.token)
        return try { link.also { it.get("/hello", HELLO_MS) { answer -> answer.readBytes() } } } catch (refused: RefusedException) { throw refused } catch (_: IOException) { null }
    }
    fun fromOutside() = ComputerDoor.to(computer)?.let { attempt(ComputerDoor.LOOPBACK, it.port) }
    attempt(OVER_THE_CABLE, computer.port)?.let { return it }
    if (!isOnLocalNetwork(context)) fromOutside()?.let { return it }
    return computer.addresses.take(1).firstNotNullOfOrNull { attempt(it, computer.port) }
        ?: findComputers().firstNotNullOfOrNull { attempt(it.address, it.port) }
        ?: fromOutside()
        ?: computer.addresses.drop(1).firstNotNullOfOrNull { attempt(it, computer.port) }
}

/** What the computer says about itself. [way] is how it was reached. [checkedAt] 0: it hasn't looked at the backup yet. */
class ComputerHealth(val way: String, val checkedAt: Long, val problem: String)

/** Null when it can't be reached. Slow, not for the main thread. */
fun askComputer(context: Context, computer: HomeComputer): ComputerHealth? = runCatching {
    val link = reachComputer(context, computer) ?: return null
    val answer = JSONObject(link.get("/hello", HELLO_MS) { it.readBytes().decodeToString() }.ifEmpty { "{}" })
    val way = when { link.port == computer.port && link.address == OVER_THE_CABLE -> "over the cable"; link.address == ComputerDoor.LOOPBACK -> "from anywhere"; else -> "at home" }
    ComputerHealth(way, answer.optLong("checkedAt"), answer.optString("checkProblem"))
}.onFailure { EventLog.addError("asking the computer", it) }.getOrNull()

/** For the user who just typed the address. Slow, not for the main thread. */
fun isReachableFromOutside(computer: HomeComputer): Boolean {
    val door = ComputerDoor.to(computer) ?: return false
    ComputerLink(ComputerDoor.LOOPBACK, door.port, computer.fingerprint, computer.token).get("/hello", HELLO_MS) { it.readBytes() }
    return true
}

/**
 * Sends the messages, then every file the computer doesn't have. Files stay there when they are deleted here.
 * Can be stopped at any time, the next run goes on from there.
 */
fun writeToComputer(context: Context, store: MessageStore, computer: HomeComputer, shouldStop: () -> Boolean, onProgress: (done: Int, total: Int) -> Unit): ComputerResult = runCatching {
    var link = reachComputer(context, computer) ?: return@runCatching ComputerResult.NOT_FOUND
    val sizes = link.get("/files", read = ::readSizes)
    val zipped = File(context.cacheDir, "computer-messages.zip")
    val files = try {
        zipMessages(context, zipped, store::copyToSync).also { link.put("/messages?date=${LocalDate.now()}", zipped) }
    } finally { zipped.delete() }.map { File(mediaFolder(context), it) }.filter { it.isFile }
    val missing = files.filter { sizes[it.name] != it.length() }
    val alreadyThere = files.size - missing.size
    onProgress(alreadyThere, files.size)
    /** Wi-Fi drops now and then, so one broken connection doesn't end it. False when it should stop. */
    fun send(file: File, path: String): Boolean {
        for (tries in 0..TRY_AGAIN_AFTER_MS.size) {
            if (!file.exists()) return true // deleted meanwhile
            try { link.put(path, file); return true } catch (refused: RefusedException) { throw refused } catch (broken: IOException) {
                if (tries == TRY_AGAIN_AFTER_MS.size) throw broken
            }
            Thread.sleep(TRY_AGAIN_AFTER_MS[tries])
            if (shouldStop()) return false
            reachComputer(context, computer)?.let { link = it }
        }
        return true
    }
    missing.forEachIndexed { index, file ->
        if (shouldStop()) return@runCatching ComputerResult.STOPPED
        val done = alreadyThere + index + 1
        if (!send(file, "/media?name=${inPath(file.name)}&done=$done&total=${files.size}")) return@runCatching ComputerResult.STOPPED
        onProgress(done, files.size)
    }
    link.post("/finish")
    ComputerResult.DONE
}.getOrElse { EventLog.addError("backing up to the computer", it); resultOf(it) }

/** Adds what is missing here. Null when there is nothing to restore or the computer can't be reached. */
fun readFromComputer(context: Context, store: MessageStore, computer: HomeComputer, onProgress: (files: Int) -> Unit): RestoreResult? {
    val files = RestoredFiles(mediaFolder(context), onProgress)
    val zipped = File(context.cacheDir, "computer-messages.zip")
    return runCatching {
        val link = checkNotNull(reachComputer(context, computer)) { "the computer isn't there" }
        val sizes = link.get("/files", read = ::readSizes)
        link.get("/messages") { input -> zipped.outputStream().use { input.copyTo(it) } }
        val database = checkNotNull(unpackMessages(context) { zipped.inputStream() }) { "no messages in it" }
        val problem = runCatching {
            sizes.forEach { (name, size) ->
                if (File(mediaFolder(context), File(name).name).length() != size) link.get("/media?name=${inPath(name)}") { files.add(name, it) }
            }
        }.onFailure { EventLog.addError("getting files from the computer", it) }.exceptionOrNull()
        RestoreResult(files.finish(store, database), isComplete = problem == null)
    }.onFailure { EventLog.addError("restoring from the computer", it); files.giveUp(); forgetRestoredLook(context) }.also { zipped.delete() }.getOrNull()
}
