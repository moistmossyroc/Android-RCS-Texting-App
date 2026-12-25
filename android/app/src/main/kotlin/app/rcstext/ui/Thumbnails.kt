package app.rcstext.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.widget.ImageView
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import java.io.File
import java.util.concurrent.Executors

/** Small versions of photos and videos, made off the main thread and kept in memory while a chat is open. */
class Thumbnails(private val context: Context) {
    fun show(attachment: Attachment, view: ImageView, size: Int) {
        val key = attachment.path.ifEmpty { attachment.source } + "@$size" // a small one would be blurry in a chat
        view.tag = key
        cache.get(key)?.let { return view.setImageBitmap(it) }
        threads.execute {
            val picture = runCatching { if (attachment.isVideo) videoFrame(attachment, size) else image(attachment, size) }.getOrNull()
            if (picture is BitmapDrawable) cache.put(key, picture.bitmap)
            view.post {
                if (view.tag != key) return@post
                view.setImageDrawable(picture)
                (picture as? AnimatedImageDrawable)?.start()
            }
        }
    }

    private fun uri(attachment: Attachment): Uri =
        if (attachment.path.isEmpty()) Uri.parse("content://mms/part/${attachment.sourceId}")
        else Uri.fromFile(File(mediaFolder(context), attachment.path))

    private fun image(attachment: Attachment, size: Int): Drawable {
        val source = if (attachment.path.isEmpty()) ImageDecoder.createSource(context.contentResolver, uri(attachment))
        else ImageDecoder.createSource(File(mediaFolder(context), attachment.path))
        return ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            decoder.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / size))
        }
    }

    private fun videoFrame(attachment: Attachment, size: Int): Drawable? = MediaMetadataRetriever().use { video ->
        video.setDataSource(context, uri(attachment))
        video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size * 2, size * 2)
            ?.let { BitmapDrawable(context.resources, it) }
    }

    private companion object {
        val threads = Executors.newFixedThreadPool(3)!!
        val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }
}
