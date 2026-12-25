package app.rcstext.data

import android.content.Context
import android.net.Uri
import app.rcstext.utils.EventLog
import java.io.File
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val DATABASE = "messages.db"
private const val MEDIA = "media/"

internal fun scratch(context: Context) = File(context.cacheDir, "backup.db").also { it.delete() }

/** Everything in one zip: all chats and notes, and every saved file. The Google sign-in stays out. Slow, so not for the main thread. */
fun writeBackup(context: Context, store: MessageStore, target: Uri, onProgress: (done: Int, total: Int) -> Unit): Boolean = runCatching {
    val copy = scratch(context)
    store.copyTo(copy)
    val files = mediaFolder(context).listFiles().orEmpty().filter { it.isFile }
    ZipOutputStream(checkNotNull(context.contentResolver.openOutputStream(target, "wt")).buffered(1 shl 16)).use { zip ->
        zip.setLevel(Deflater.BEST_SPEED)
        zip.putNextEntry(ZipEntry(DATABASE))
        copy.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
        zip.setLevel(Deflater.NO_COMPRESSION) // photos and videos are compressed already
        files.forEachIndexed { index, file ->
            // A file can be deleted while the backup runs.
            runCatching { file.inputStream() }.getOrNull()?.use { input -> zip.putNextEntry(ZipEntry(MEDIA + file.name)); input.copyTo(zip); zip.closeEntry() }
            onProgress(index + 1, files.size)
        }
    }
    copy.delete()
}.onFailure { EventLog.addError("writing the backup", it) }.isSuccess

/** Puts files of a backup next to ours, under another name when that one is taken by a different file. */
internal class RestoredFiles(private val folder: File, private val onProgress: (files: Int) -> Unit) {
    private val newNames = HashMap<String, String>()
    private val written = ArrayList<File>()

    init { folder.mkdirs() }

    fun add(givenName: String, input: InputStream) {
        val name = File(givenName).name // never outside our folder, whatever the backup says
        val part = File(folder, "$name.part")
        part.outputStream().use { input.copyTo(it) }
        val existing = File(folder, name)
        if (existing.exists() && existing.length() == part.length()) { part.delete(); return }
        val kept = if (existing.exists()) File(folder, "old-$name").also { newNames[name] = it.name } else existing
        part.renameTo(kept)
        written += kept
        onProgress(written.size)
    }

    /** Adds the messages. Files that turn out to belong to none of them go again. */
    fun finish(store: MessageStore, database: File): Int {
        check(database.exists()) { "no messages in it" }
        val restored = store.addFrom(database, newNames)
        database.delete()
        written.filterNot { store.isFileUsed(it.name) }.forEach { it.delete() }
        return restored
    }
}

/** Adds what is missing here and changes nothing that is. Returns how many messages came back, or null when the file is no good. */
fun readBackup(context: Context, store: MessageStore, source: Uri, onProgress: (files: Int) -> Unit): Int? = runCatching {
    val copy = scratch(context)
    val files = RestoredFiles(mediaFolder(context), onProgress)
    ZipInputStream(checkNotNull(context.contentResolver.openInputStream(source)).buffered(1 shl 16)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == DATABASE) copy.outputStream().use(zip::copyTo)
            if (entry.name.startsWith(MEDIA) && !entry.isDirectory) files.add(entry.name, zip)
        }
    }
    files.finish(store, copy)
}.onFailure { EventLog.addError("reading the backup", it) }.getOrNull()
