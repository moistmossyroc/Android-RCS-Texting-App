package app.rcstext.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import app.rcstext.utils.EventLog
import java.io.ByteArrayOutputStream
import java.io.File

/** Makes a picture small enough to send. The copy is a JPEG without the original's location and camera details. */
object PictureShrinker {
    private const val LARGEST_SIDE = 3200
    private const val SMALLEST_SIDE = 480
    private val QUALITIES = listOf(90, 80, 68)

    /** GIFs and stickers would stop moving. */
    fun canShrink(mimeType: String): Boolean = mimeType.startsWith("image/") && mimeType != "image/gif" && mimeType != "image/webp"

    /** False when it can't be done. Then the original has to do. */
    fun shrink(source: File, limitBytes: Long, target: File): Boolean = runCatching {
        var side = LARGEST_SIDE
        while (true) {
            val picture = decode(source, side)
            for (quality in QUALITIES) {
                val bytes = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                if (bytes.size > limitBytes) continue
                target.writeBytes(bytes)
                return@runCatching true
            }
            if (side <= SMALLEST_SIDE) return@runCatching false
            side = (minOf(side, maxOf(picture.width, picture.height)) * 0.7f).toInt()
        }
        @Suppress("UNREACHABLE_CODE") false
    }.onFailure { EventLog.addError("making a picture smaller", it) }.getOrDefault(false)

    private fun decode(source: File, side: Int): Bitmap {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = side / maxOf(info.size.width, info.size.height).toFloat()
            if (scale < 1) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
        }
        if (!picture.hasAlpha()) return picture
        // JPEG has no transparency and would show black.
        return Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(picture, 0f, 0f, null) }
        }
    }
}
