package app.rcstext.data

import android.content.Context
import app.rcstext.utils.EventLog
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate

/** Stored by name. */
enum class ComputerResult(val problem: String) {
    DONE(""), STOPPED(""),
    NOT_FOUND("Can't reach the computer. Is it on, with MMR Messages running, and on the same network?"),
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

private class OpenComputer(val link: ComputerLink, val sizes: Map<String, Long>)

/** Where it was last, then wherever it answers now. Null when it is nowhere. Refusals come out as [RefusedException]. */
private fun reach(computer: HomeComputer): OpenComputer? {
    val tried = HashSet<Pair<String, Int>>()
    fun attempt(address: String, port: Int): OpenComputer? {
        if (!tried.add(address to port)) return null
        val link = ComputerLink(address, port, computer.fingerprint, computer.token)
        return try { OpenComputer(link, link.get("/files", ::readSizes)) } catch (refused: RefusedException) { throw refused } catch (_: IOException) { null }
    }
    return computer.addresses.take(1).firstNotNullOfOrNull { attempt(it, computer.port) }
        ?: findComputers().firstNotNullOfOrNull { attempt(it.address, it.port) }
        ?: computer.addresses.drop(1).firstNotNullOfOrNull { attempt(it, computer.port) }
}

/**
 * Sends the messages, then every file the computer doesn't have. Files stay there when they are deleted here.
 * Can be stopped at any time, the next run goes on from there.
 */
fun writeToComputer(context: Context, store: MessageStore, computer: HomeComputer, shouldStop: () -> Boolean, onProgress: (done: Int, total: Int) -> Unit): ComputerResult = runCatching {
    val open = reach(computer) ?: return@runCatching ComputerResult.NOT_FOUND
    val zipped = File(context.cacheDir, "computer-messages.zip")
    val files = try {
        zipMessages(context, zipped, store::copyToSync).also { open.link.put("/messages?date=${LocalDate.now()}", zipped) }
    } finally { zipped.delete() }.map { File(mediaFolder(context), it) }.filter { it.isFile }
    val missing = files.filter { open.sizes[it.name] != it.length() }
    val alreadyThere = files.size - missing.size
    onProgress(alreadyThere, files.size)
    missing.forEachIndexed { index, file ->
        if (shouldStop()) return@runCatching ComputerResult.STOPPED
        val done = alreadyThere + index + 1
        // Deleted meanwhile is fine. Everything else isn't.
        if (file.exists()) open.link.put("/media?name=${inPath(file.name)}&done=$done&total=${files.size}", file)
        onProgress(done, files.size)
    }
    open.link.post("/finish")
    ComputerResult.DONE
}.getOrElse { EventLog.addError("backing up to the computer", it); resultOf(it) }

/** Adds what is missing here. Null when there is nothing to restore or the computer can't be reached. */
fun readFromComputer(context: Context, store: MessageStore, computer: HomeComputer, onProgress: (files: Int) -> Unit): RestoreResult? {
    val files = RestoredFiles(mediaFolder(context), onProgress)
    val zipped = File(context.cacheDir, "computer-messages.zip")
    return runCatching {
        val open = checkNotNull(reach(computer)) { "the computer isn't there" }
        open.link.get("/messages") { input -> zipped.outputStream().use { input.copyTo(it) } }
        val database = checkNotNull(unpackMessages(context) { zipped.inputStream() }) { "no messages in it" }
        val problem = runCatching {
            open.sizes.forEach { (name, size) ->
                if (File(mediaFolder(context), File(name).name).length() != size) open.link.get("/media?name=${inPath(name)}") { files.add(name, it) }
            }
        }.onFailure { EventLog.addError("getting files from the computer", it) }.exceptionOrNull()
        RestoreResult(files.finish(store, database), isComplete = problem == null)
    }.onFailure { EventLog.addError("restoring from the computer", it); files.giveUp(); forgetRestoredLook(context) }.also { zipped.delete() }.getOrNull()
}
