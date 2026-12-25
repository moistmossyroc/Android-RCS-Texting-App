package app.rcstext.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.WindowManager
import android.widget.TextView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.FolderBackupResult
import app.rcstext.data.RestoreResult
import app.rcstext.data.hasRestoredLook
import app.rcstext.data.useRestoredLook
import app.rcstext.notify.BackupJob
import app.rcstext.utils.fullTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** One file with everything in it, wherever the user wants it, and back again. */
class BackupActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = SettingsPage(this, "Backup")
        page.section("Every Day")
        val folder = app.settings.backupFolder
        page.row("Folder", if (folder == null) "Off" else "", summary = if (folder == null) "Pick a folder on this phone. Each day, while charging, all messages, photos and files are kept up to date in it. It isn't locked with a password." else folderLine(folder)) {
            if (folder == null) pickFolder(FOLDER) else showActions("Daily backup", listOf(
                BarAction(R.drawable.ic_file, "Another folder") { pickFolder(FOLDER) },
                BarAction(R.drawable.ic_close, "Turn off") { useFolder(null); recreate() },
            ))
        }
        if (folder != null) page.row("Back Up Now", summary = "Only copies what is new.") { if (claim()) backUp(folder) else showToast("Still working") }
        page.row("Restore from a Folder", summary = "Adds what is missing here, from the newest copy.") { if (isBusy) showToast("Still working") else pickFolder(RESTORE_FOLDER) }
        page.section("One File")
        page.row("Save a Backup", summary = "All chats, notes, photos, files and settings in one zip. You choose where it goes. It isn't locked with a password, so keep it somewhere private.") {
            if (isBusy) return@row showToast("Still working")
            val name = "MMR-Messages-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".zip"
            ask(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), SAVE)
        }
        page.row("Restore a Backup", summary = "Adds what is missing here. Nothing on this phone is replaced or removed.") {
            if (isBusy) return@row showToast("Still working")
            ask(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), RESTORE)
        }
        page.section("Status")
        status = page.row("Last Backup", summary = lastLine())
        page.section("Not in It")
        page.row("Google sign-in, SIM choices and trash", summary = "On a new phone you pair again and pick your SIMs again. What was in the trash doesn't come back.")
        page.show()
        if (isBusy) status.text = "Working on it"
    }

    private fun lastLine() = maxOf(app.settings.lastBackupAt, app.settings.lastFolderBackupAt).let { if (it == 0L) "None yet" else fullTime(it) } +
        if (app.settings.backupFolder != null && app.settings.didFolderBackupFail) "\nThe last daily backup didn't work. Is the folder still there, with enough room?" else ""

    /** "primary:Documents/Backup" is how Android names a folder on the phone itself. */
    private fun folderLine(folder: Uri) = DocumentsContract.getTreeDocumentId(folder).let { if (it.startsWith("primary:")) it.removePrefix("primary:") else it.substringAfter(':').ifEmpty { it } }

    /** Starts in Documents: Android refuses the phone's top folder. */
    private fun pickFolder(code: Int) = ask(
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")), code,
    )

    private fun useFolder(folder: Uri?) {
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.settings.backupFolder?.takeIf { it != folder }?.let { old -> runCatching { contentResolver.releasePersistableUriPermission(old, access) } }
        if (folder != null) contentResolver.takePersistableUriPermission(folder, access)
        app.settings.backupFolder = folder
        BackupJob.schedule(this)
    }

    /** After [claim]. */
    private fun backUp(folder: Uri) = work("Backing up. Keep this page open.") { say ->
        val result = app.repository.writeToFolder(folder, { false }) { done, total -> if (done % 20 == 0 || done == total) say("%,d of %,d files are in the folder. Keep this page open.".format(done, total)) }
        app.settings.noteFolderBackup(result)
        if (result == FolderBackupResult.DONE) "Saved ${fullTime(System.currentTimeMillis())}" else "That didn't work. Is there enough room?"
    }

    @Suppress("DEPRECATION")
    private fun ask(intent: Intent, code: Int) = runCatching { startActivityForResult(intent, code) }.onFailure { showToast("No app can do this") }.let {}

    @Deprecated("The replacement needs androidx.activity, which this app does without")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data?.takeIf { resultCode == RESULT_OK } ?: return
        if (!claim()) return showToast("Still working")
        when (requestCode) {
            SAVE -> save(uri)
            RESTORE -> restore { app.repository.readBackup(uri, it) }
            RESTORE_FOLDER -> restore { app.repository.readFromFolder(uri, it) }
            FOLDER -> { useFolder(uri); recreate(); release(); showToast("The first backup runs the next time you charge") }
        }
    }

    private fun save(target: Uri) = work("Keep this page open") { say ->
        val isSaved = app.repository.writeBackup(target) { done, total -> if (done % 20 == 0 || done == total) say("Saving %,d of %,d files. Keep this page open.".format(done, total)) }
        if (isSaved) app.settings.lastBackupAt = System.currentTimeMillis()
        if (isSaved) "Saved ${fullTime(System.currentTimeMillis())}" else "That didn't work. Is there enough room? The file there isn't complete."
    }

    private fun restore(read: (onProgress: (Int) -> Unit) -> RestoreResult?) = work("Reading it. Keep this page open.") { say ->
        val result = read { if (it % 20 == 0) say("Restoring, %,d files so far. Keep this page open.".format(it)) }
        if (result != null && hasRestoredLook(this)) runOnUiThread { if (!isDestroyed) askForLook() }
        when {
            result == null -> "That isn't a backup from this version of the app, or its messages are damaged"
            !result.isComplete -> "%,d messages restored. The backup is incomplete, so some photos or files may be missing.".format(result.messages)
            result.messages == 0 -> "Everything in it is already here"
            else -> "%,d messages restored".format(result.messages)
        }
    }

    private fun askForLook() = confirm("Use its settings too?", "Themes, chat colors, backgrounds and all other settings from the backup take the place of the ones you have now.", "Use them") {
        useRestoredLook(this)
        app.notifier.applyAlertSettings(null)
        recreate()
    }

    private fun work(first: String, job: (say: (String) -> Unit) -> String) {
        status.text = first
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread {
            val result = job { text -> runOnUiThread { status.text = text } }
            release()
            runOnUiThread { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); status.text = result; if (!isDestroyed) showToast(result) }
        }
    }

    companion object {
        private const val SAVE = 1
        private const val RESTORE = 2
        private const val FOLDER = 3
        private const val RESTORE_FOLDER = 4
        private val busy = AtomicBoolean()
        private val isBusy: Boolean get() = busy.get()

        /** One backup at a time, whether from here or from the daily job. False when one is running. */
        fun claim(): Boolean = busy.compareAndSet(false, true)
        fun release() = busy.set(false)
    }
}
