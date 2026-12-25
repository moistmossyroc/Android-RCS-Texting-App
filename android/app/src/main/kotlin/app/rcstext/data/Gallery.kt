package app.rcstext.data

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import app.rcstext.model.Attachment
import app.rcstext.utils.EventLog
import java.io.File

/** Puts a copy of our file in the phone's gallery. Slow, so never on the main thread. */
fun copyToGallery(context: Context, file: Attachment): Boolean = runCatching {
    val resolver = context.contentResolver
    val target = if (file.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val folder = (if (file.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/MMR Messages"
    val uri = checkNotNull(resolver.insert(target, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.path)
        put(MediaStore.MediaColumns.MIME_TYPE, file.mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
    }))
    checkNotNull(resolver.openOutputStream(uri)).use { out -> File(mediaFolder(context), file.path).inputStream().use { it.copyTo(out) } }
}.onFailure { EventLog.addError("saving to the gallery", it) }.isSuccess
