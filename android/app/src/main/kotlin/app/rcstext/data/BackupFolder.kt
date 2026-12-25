package app.rcstext.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.rcstext.utils.EventLog
import java.io.File
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class FolderBackupResult { DONE, STOPPED, FAILED }

private const val MESSAGES_PREFIX = "messages-"
private const val UNFINISHED = "unfinished.tmp"
private const val MEDIA_FOLDER = "media"
private const val KEPT_COPIES = 7
private const val ANY_FILE = "application/octet-stream" // with the real type, Android may add an ending of its own

/** Names of the daily copies that are no longer needed. The date is part of the name, so sorting by name sorts by age. */
fun outdatedCopies(names: Collection<String>): List<String> =
    names.filter { it.startsWith(MESSAGES_PREFIX) && it.endsWith(".zip") }.sortedDescending().drop(KEPT_COPIES)

/** A folder the user picked. Android only lets us in through its own document interface, not as normal files. */
private class DocumentFolder(private val context: Context, private val tree: Uri, private val id: String) {
    class Entry(val uri: Uri, val id: String, val size: Long)

    val entries = HashMap<String, Entry>().also { found ->
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        checkNotNull(context.contentResolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE), null, null, null)) { "no folder" }.use {
            while (it.moveToNext()) found[it.getString(0)] = Entry(uriOf(it.getString(1)), it.getString(1), if (it.isNull(2)) -1 else it.getLong(2))
        }
    }

    private fun uriOf(document: String) = DocumentsContract.buildDocumentUriUsingTree(tree, document)

    fun folder(name: String): DocumentFolder {
        val known = entries[name]?.id ?: DocumentsContract.getDocumentId(checkNotNull(DocumentsContract.createDocument(context.contentResolver, uriOf(id), Document.MIME_TYPE_DIR, name)) { "can't make a folder" })
        return DocumentFolder(context, tree, known)
    }

    fun write(name: String, source: File) {
        val target = entries[name]?.uri ?: checkNotNull(DocumentsContract.createDocument(context.contentResolver, uriOf(id), ANY_FILE, name)) { "can't make a file" }
        checkNotNull(context.contentResolver.openOutputStream(target, "wt")) { "can't write" }.use { output -> source.inputStream().use { it.copyTo(output, 1 shl 16) } }
        entries[name] = Entry(target, DocumentsContract.getDocumentId(target), source.length())
    }

    fun delete(name: String) { entries.remove(name)?.let { DocumentsContract.deleteDocument(context.contentResolver, it.uri) } }

    /** Takes the place of what has that name now. */
    fun rename(from: String, to: String) {
        delete(to)
        val entry = checkNotNull(entries.remove(from))
        val renamed = DocumentsContract.renameDocument(context.contentResolver, entry.uri, to) ?: entry.uri
        entries[to] = Entry(renamed, DocumentsContract.getDocumentId(renamed), entry.size)
    }
}

private fun open(context: Context, tree: Uri) = DocumentFolder(context, tree, DocumentsContract.getTreeDocumentId(tree))

/** The messages and settings in one zip. [copy] writes the database. */
internal fun <T> zipMessages(context: Context, target: File, copy: (File) -> T): T {
    val database = scratch(context)
    val result = copy(database)
    ZipOutputStream(target.outputStream().buffered(1 shl 16)).use { zip ->
        zip.putNextEntry(ZipEntry(DATABASE))
        database.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
        writeExtras(context, zip)
    }
    database.delete()
    return result
}

/**
 * Brings the backup folder up to date: a copy of all messages for each of the last days, and every photo and file once.
 * Files stay there when they are deleted in the app. Can be stopped at any time, the next run goes on from there.
 */
fun writeToFolder(context: Context, store: MessageStore, tree: Uri, shouldStop: () -> Boolean, onProgress: (done: Int, total: Int) -> Unit): FolderBackupResult = runCatching {
    val folder = open(context, tree)
    val zipped = File(context.cacheDir, "backup-messages.zip")
    zipMessages(context, zipped) { store.copyTo(it) }
    // Under another name first, so that a run that breaks off never damages the last good copy.
    folder.write(UNFINISHED, zipped)
    zipped.delete()
    folder.rename(UNFINISHED, "$MESSAGES_PREFIX${LocalDate.now()}.zip")
    outdatedCopies(folder.entries.keys.toList()).forEach(folder::delete)

    val media = folder.folder(MEDIA_FOLDER)
    val files = mediaFolder(context).listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }
    files.forEachIndexed { index, file ->
        if (shouldStop()) return@runCatching FolderBackupResult.STOPPED
        // An interrupted copy has another size, so it is written again.
        if (media.entries[file.name]?.size != file.length() && file.exists()) media.write(file.name, file)
        onProgress(index + 1, files.size)
    }
    FolderBackupResult.DONE
}.onFailure { EventLog.addError("backing up to the folder", it) }.getOrDefault(FolderBackupResult.FAILED)

/** Adds what is missing here from the newest copy in the folder that can be read. Null when there is none. */
fun readFromFolder(context: Context, store: MessageStore, tree: Uri, onProgress: (files: Int) -> Unit): RestoreResult? {
    val files = RestoredFiles(mediaFolder(context), onProgress)
    return runCatching {
        val folder = open(context, tree)
        val copies = folder.entries.keys.filter { it.startsWith(MESSAGES_PREFIX) && it.endsWith(".zip") }.sortedDescending()
        val database = checkNotNull(copies.firstNotNullOfOrNull { unpackMessages(context) { context.contentResolver.openInputStream(folder.entries.getValue(it).uri) } }) { "no messages in it" }
        val problem = runCatching {
            if (MEDIA_FOLDER in folder.entries) folder.folder(MEDIA_FOLDER).entries.forEach { (name, entry) ->
                if (File(mediaFolder(context), File(name).name).length() != entry.size) checkNotNull(context.contentResolver.openInputStream(entry.uri)).use { files.add(name, it) }
            }
        }.onFailure { EventLog.addError("reading files from the folder", it) }.exceptionOrNull()
        RestoreResult(files.finish(store, database), isComplete = problem == null)
    }.onFailure { EventLog.addError("restoring from the folder", it); files.giveUp(); forgetRestoredLook(context) }.getOrNull()
}

/** Null when this copy is damaged. */
internal fun unpackMessages(context: Context, open: () -> InputStream?): File? = runCatching {
    val database = scratch(context)
    forgetRestoredLook(context)
    ZipInputStream(checkNotNull(open()).buffered(1 shl 16)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == DATABASE) database.outputStream().use(zip::copyTo) else readExtra(context, entry.name, zip)
        }
    }
    database.takeIf { it.exists() }
}.onFailure { EventLog.addError("a damaged copy in the backup", it) }.getOrNull()
