package app.rcstext.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.util.LruCache
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Contact
import app.rcstext.model.Conversation
import app.rcstext.utils.initials
import app.rcstext.utils.mixColors
import app.rcstext.utils.readableTextColor
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs

/** Round contact pictures. The coloured initials show until the picture is there, and when there is none. */
class Avatars(private val context: Context) {
    private val threads = Executors.newFixedThreadPool(2)
    private val cache = LruCache<String, Bitmap>(300)

    /**
     * [barColor] is given for a circle in a top bar, where it needs no glow but must stand out from the bar.
     * With a [groupSize] it shows that number, because initials of a list of names mean nothing.
     */
    fun show(view: TextView, name: String, wantedColor: Int, contact: Contact?, barColor: Int? = null, barCircle: BarCircle = context.app.settings.barCircle, groupSize: Int = 0) {
        val isOutline = barColor != null && barCircle == BarCircle.OUTLINE
        val color = when {
            barColor == null || isOutline -> wantedColor
            isAlike(wantedColor, barColor) -> mixColors(wantedColor, readableTextColor(barColor), 0.24f)
            else -> wantedColor
        }
        val textColor = readableTextColor(if (barColor != null && isOutline) barColor else color)
        val circle = if (barColor != null && isOutline) barOutline(wantedColor, barColor) else CircleDrawable(color, if (barColor == null) context.app.settings.circleEdge else CircleEdge.SHARP)
        (view.parent as? ViewGroup)?.apply { clipChildren = false; clipToPadding = false } // the glow reaches past the view
        if (name == Conversation.NOTES_NAME) return showNotes(view, textColor, circle)
        view.text = if (groupSize > 0) "$groupSize" else initials(name)
        view.setTextColor(textColor)
        view.background = circle
        val uri = contact?.photoUri.orEmpty()
        view.tag = uri
        if (uri.isEmpty()) return
        cache.get(uri)?.let { return showPicture(view, it, circle) }
        threads.execute {
            val picture = runCatching { decode(uri) }.getOrNull() ?: return@execute
            cache.put(uri, picture)
            view.post { if (view.tag == uri) showPicture(view, picture, circle) }
        }
    }

    /** The contact's color where it can be told from the bar, else the bar's own text color. */
    private fun barOutline(wantedColor: Int, barColor: Int): Drawable {
        val ring = if (isAlike(wantedColor, barColor)) mixColors(barColor, readableTextColor(barColor), 0.7f) else mixColors(wantedColor, readableTextColor(barColor), 0.2f)
        return ovalShape(0).apply { setStroke(context.dp(1), ring) }
    }

    private fun isAlike(one: Int, other: Int): Boolean = listOf(16, 8, 0).sumOf { abs((one shr it and 0xFF) - (other shr it and 0xFF)) } < 90

    private fun showNotes(view: TextView, textColor: Int, circle: Drawable) {
        view.text = ""
        view.tag = null
        val icon = checkNotNull(context.getDrawable(R.drawable.ic_notes)).mutate().apply { setTint(textColor) }
        view.background = LayerDrawable(arrayOf(circle, icon)).apply {
            setLayerGravity(1, Gravity.CENTER)
            setLayerSize(1, context.dp(22), context.dp(22))
        }
    }

    /** Off the main thread. For the widget and shortcuts, which can only show finished pictures. */
    fun pictureOf(chat: Conversation, sizeDp: Int = 40): Bitmap {
        val size = context.dp(sizeDp)
        val color = context.app.settings.avatarColor(chat.id, chat.name)
        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val photo = chat.takeIf { !it.isGroup }?.let { context.app.contacts.find(it.addressKey) }?.photoUri.orEmpty().takeIf { it.isNotEmpty() }
            ?.let { uri -> cache.get(uri) ?: runCatching { decode(uri) }.getOrNull()?.also { cache.put(uri, it) } }
        if (photo != null) {
            RoundedBitmapDrawableFactory.create(context.resources, photo).apply { isCircular = true; setBounds(0, 0, size, size); draw(canvas) }
            return result
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = readableTextColor(color)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size * 0.4f
        canvas.drawText(if (chat.isGroup) "${chat.groupSize}" else initials(chat.name), size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        return result
    }

    /** A contact's photo as a small file. Null when it can't be read. */
    fun jpegOf(uri: String): ByteArray? = runCatching {
        val picture = cache.get(uri) ?: decode(uri).also { cache.put(uri, it) }
        ByteArrayOutputStream().also { Bitmap.createScaledBitmap(picture, 96, 96, true).compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
    }.getOrNull()

    /** A contact's photo as colors, small. Null when it can't be read. */
    fun pixelsOf(uri: String): IntArray? = runCatching {
        val small = Bitmap.createScaledBitmap(cache.get(uri) ?: decode(uri).also { cache.put(uri, it) }, 32, 32, true)
        IntArray(32 * 32).also { small.getPixels(it, 0, 32, 0, 0, 32, 32) }
    }.getOrNull()

    /** For notifications. Null when there is no picture. */
    fun iconFor(contact: Contact): Icon? {
        if (contact.photoUri.isEmpty()) return null
        val picture = cache.get(contact.photoUri) ?: runCatching { decode(contact.photoUri) }.getOrNull() ?: return null
        return Icon.createWithAdaptiveBitmap(picture)
    }

    private fun showPicture(view: TextView, picture: Bitmap, circle: Drawable) {
        view.text = ""
        view.background = LayerDrawable(arrayOf(circle, RoundedBitmapDrawableFactory.create(view.resources, picture).apply { isCircular = true }))
    }

    private fun decode(uri: String): Bitmap {
        val size = context.dp(56)
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
        val whole = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // cropping needs readable pixels
            decoder.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / size))
        }
        val side = minOf(whole.width, whole.height)
        return Bitmap.createBitmap(whole, (whole.width - side) / 2, (whole.height - side) / 2, side, side)
    }
}
