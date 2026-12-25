package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.MediaStore
import app.rcstext.app
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/** How much of the screen color lies over the picture, so bubbles and times stay readable. */
enum class WallpaperShade(val label: String, val share: Float) { LIGHT("Light", 0.3f), MEDIUM("Medium", 0.55f), STRONG("Strong", 0.75f) }

const val NO_WALLPAPER = -1L

/** An empty [chatId] is the picture behind every chat. */
private fun wallpaperFile(context: Context, chatId: String) =
    File(context.filesDir, if (chatId.isEmpty()) "wallpaper.jpg" else "wallpaper-${UUID.nameUUIDFromBytes(chatId.toByteArray())}.jpg")

fun deleteWallpaper(context: Context, chatId: String) { wallpaperFile(context, chatId).delete() }

@Suppress("DEPRECATION")
fun Activity.pickWallpaper(requestCode: Int) {
    runCatching { startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), requestCode) }.onFailure { showToast("No app can do this") }
}

/** Then draws the page again. [note] stores that there is one now. */
fun Activity.keepWallpaper(picture: Uri, chatId: String, note: (Long) -> Unit) {
    thread {
        val isSaved = saveWallpaper(applicationContext, picture, chatId)
        runOnUiThread {
            if (isSaved) note(System.currentTimeMillis())
            if (!isDestroyed) { if (isSaved) recreate() else showToast("That picture couldn't be read") }
        }
    }
}

/** What belongs behind this chat, or null for the plain screen color. Not for the main thread. */
fun loadChatWallpaper(context: Context, chatId: String, shadeColor: Int): Drawable? {
    val settings = context.app.settings
    val own = settings.chatWallpaper(chatId)
    return when {
        own > 0 -> loadWallpaper(context, shadeColor, settings.chatWallpaperShade(chatId), chatId)
        own == 0L && settings.wallpaperSince != 0L -> loadWallpaper(context, shadeColor, settings.wallpaperShade, "")
        else -> null
    }
}

/** Keeps a copy no larger than the screen needs. Slow, so not for the main thread. */
private fun saveWallpaper(context: Context, uri: Uri, chatId: String): Boolean = runCatching {
    val wanted = context.resources.displayMetrics.heightPixels
    val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = wanted.toFloat() / minOf(info.size.width, info.size.height)
        if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
    }
    wallpaperFile(context, chatId).outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
}.getOrDefault(false)

private fun loadWallpaper(context: Context, shadeColor: Int, shade: WallpaperShade, chatId: String): Drawable? =
    BitmapFactory.decodeFile(wallpaperFile(context, chatId).path)?.let { WallpaperDrawable(it, shadeColor, shade, context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels) }

/** Fills the whole screen's size, not the view's, so it stays put when the keyboard opens. */
private class WallpaperDrawable(private val picture: Bitmap, color: Int, shade: WallpaperShade, width: Int, height: Int) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadeColor = color and 0x00FFFFFF or (Math.round(shade.share * 255) shl 24)
    private val placement = Matrix().apply {
        val scale = maxOf(width.toFloat() / picture.width, height.toFloat() / picture.height)
        setScale(scale, scale)
        postTranslate((width - picture.width * scale) / 2, (height - picture.height * scale) / 2)
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawBitmap(picture, placement, paint)
        canvas.drawColor(shadeColor)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}
