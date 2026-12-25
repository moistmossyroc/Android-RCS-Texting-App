package app.rcstext.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import app.rcstext.bridge.BridgeEvent
import app.rcstext.bridge.BridgeProtocol
import app.rcstext.model.Attachment
import app.rcstext.model.SyncProgress
import app.rcstext.utils.EventLog
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/** Shared with other apps only through res/xml/shared_files.xml, one opened file at a time. */
fun mediaFolder(context: Context) = File(context.filesDir, "media")

/**
 * Keeps our own copy of every photo, video and file, so nothing depends on Google or on Android's MMS storage.
 * Google's files come through the bridge, on [worker]. The phone's own MMS files are copied on a separate thread.
 */
class MediaSaver(
    private val context: Context,
    private val store: MessageStore,
    private val worker: ScheduledExecutorService,
    private val send: (String) -> Unit,
    private val canTalk: () -> Boolean,
    private val onChanged: () -> Unit,
    private val onSaved: (Attachment) -> Unit,
) {
    private val copyThread = Executors.newSingleThreadExecutor()
    private val folder = mediaFolder(context).apply { mkdirs() }
    private var downloading: Attachment? = null
    private val wantedNow = ArrayDeque<Attachment>()
    private var failuresInARow = 0
    @Volatile private var isCopying = false
    private var handled = 0

    @Volatile var progress: SyncProgress? = null
        private set
    val isBusy: Boolean get() = isCopying || downloading != null

    val isDownloading: Boolean get() = downloading != null

    /** Skips the queue and the wait after a failure. */
    fun saveNow(attachment: Attachment) {
        if (attachment.sourceId.isEmpty() || !attachment.isFromGoogle || wantedNow.any { it.source == attachment.source }) return
        wantedNow += attachment
        downloadNext()
    }

    fun start() {
        failuresInARow = 0
        copyFromPhone()
        downloadNext()
    }

    /** The bridge stopped, so its answer will never come. */
    fun stopDownloads() { downloading = null; wantedNow.clear(); updateProgress(force = true) }

    fun onDownloaded(result: BridgeEvent.MediaResult) {
        val attachment = downloading?.takeIf { requestId(it) == result.requestId } ?: return
        downloading = null
        if (result.succeeded) {
            failuresInARow = 0
            val file = fileFor(attachment)
            val isWanted = store.setSaved(attachment, file.name, result.size, attachment.mimeType.ifEmpty { result.mimeType })
            if (isWanted) store.attachment(attachment.messageId, attachment.position)?.let(onSaved)
            if (!isWanted && store.attachment(attachment.messageId, attachment.position) == null) file.delete()
        } else {
            failuresInARow++
            store.countFailure(attachment, System.currentTimeMillis())
        }
        updateProgress()
        downloadNext()
    }

    private fun downloadNext() {
        if (downloading != null || !canTalk()) return
        val wanted = wantedNow.removeFirstOrNull()
        if (wanted == null && failuresInARow >= MAX_FAILURES) return updateProgress(force = true)
        val next = wanted ?: store.nextToSave("gm*:?*", System.currentTimeMillis())
        downloading = next
        updateProgress(force = next == null)
        if (next != null) send(BridgeProtocol.saveMedia(requestId(next), next.sourceId, next.key, fileFor(next).path))
    }

    private fun copyFromPhone() {
        if (isCopying) return
        isCopying = true
        copyThread.execute {
            var copied = 0
            while (true) {
                val next = store.nextToSave(Attachment.PHONE + "*", System.currentTimeMillis()) ?: break
                runCatching { copyPart(next) }
                    .onSuccess { store.setSaved(next, fileFor(next).name, it, next.mimeType); copied++ }
                    .onFailure { store.countFailure(next, System.currentTimeMillis()) }
                worker.execute { updateProgress() }
            }
            isCopying = false
            if (copied > 0) EventLog.add("copied $copied files from the phone's MMS storage")
            worker.execute { updateProgress(force = true) }
        }
    }

    private fun copyPart(attachment: Attachment): Long {
        val target = fileFor(attachment)
        val partial = File(target.path + ".tmp")
        try {
            val input = context.contentResolver.openInputStream(Uri.parse("content://mms/part/${attachment.sourceId}"))
            checkNotNull(input).use { source -> partial.outputStream().use { source.copyTo(it) } }
            check(partial.length() > 0 && partial.renameTo(target))
            return target.length()
        } finally {
            partial.delete()
        }
    }

    private fun updateProgress(force: Boolean = false) {
        if (force && progress == null || !force && handled++ % REPORT_EVERY != 0) return
        val summary = store.mediaSummary()
        progress = if (isBusy) SyncProgress("Saving photos and videos", summary.saved + summary.failed, summary.total) else null
        onChanged()
    }

    private fun requestId(attachment: Attachment) = "${attachment.messageId}/${attachment.position}"

    private fun fileFor(attachment: Attachment): File {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(attachment.mimeType) ?: "bin"
        val name = "${attachment.messageId}_${attachment.position}".replace(Regex("[^A-Za-z0-9_-]"), "-")
        return File(folder, "$name.$extension")
    }

    private companion object {
        const val MAX_FAILURES = 5
        const val REPORT_EVERY = 20
    }
}
