package app.rcstext.ui

import android.app.Activity
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import app.rcstext.R
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import java.io.File

/** A file picked to send. [file] is null while it is still being copied, [source] is where it was picked, if that is known. */
class PickedFile(val source: Uri?, var file: Attachment? = null)

/** The picked files above the text field, each with its own buttons to crop and remove it. */
class AttachedStrip(
    private val activity: Activity, private val palette: Palette, private val thumbnails: Thumbnails,
    private val onCrop: (PickedFile) -> Unit, private val onChanged: () -> Unit,
) {
    val picked = ArrayList<PickedFile>()
    private val cards = activity.row().apply { setPadding(activity.dp(12), activity.dp(6), activity.dp(12), 0) }
    val view: View = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(cards) }

    val isEmpty: Boolean get() = picked.isEmpty()
    val isStillCopying: Boolean get() = picked.any { it.file == null }

    fun add(file: PickedFile) { picked += file; show() }

    fun remove(file: PickedFile) {
        picked -= file
        file.file?.let { File(mediaFolder(activity), it.path).delete() }
        show()
    }

    /** Hands over the files for sending. Their copies stay, since the message uses them. */
    fun take(): List<Attachment> = picked.mapNotNull { it.file }.also { picked.clear(); show() }

    fun show() {
        cards.removeAllViews()
        picked.toList().forEach { cards.addView(card(it), LinearLayout.LayoutParams(activity.dp(120), activity.dp(120)).apply { marginEnd = activity.dp(8) }) }
        view.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        onChanged()
    }

    private fun card(item: PickedFile): View = with(activity) {
        val file = item.file
        val canCrop = file != null && file.isImage && file.mimeType != "image/gif"
        FrameLayout(this).apply {
            background = roundedShape(palette.surface, dp(10).toFloat())
            clipToOutline = true
            if (file != null && (file.isImage || file.isVideo)) addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                if (file.isVideo) { foreground = getDrawable(R.drawable.ic_play); foregroundGravity = Gravity.CENTER }
                contentDescription = file.kindLabel
                thumbnails.show(file, this, dp(120))
                if (canCrop) setOnClickListener { onCrop(item) }
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            else addView(label(file?.name ?: "Adding\u2026", 13, palette.text).apply {
                gravity = Gravity.CENTER
                maxLines = 3
                setPadding(dp(8), dp(30), dp(8), dp(4))
                if (file?.isAudio == true) setOnClickListener { activity.playAudio(file) }
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(row().apply {
                background = roundedShape(0xCC222222.toInt(), dp(8).toFloat())
                if (canCrop) addView(iconButton(R.drawable.ic_crop, "Crop", -1) { onCrop(item) }, LinearLayout.LayoutParams(dp(36), dp(36)))
                addView(iconButton(R.drawable.ic_delete, "Remove", 0xFFFF6E6E.toInt()) { remove(item) }, LinearLayout.LayoutParams(dp(36), dp(36)))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })
        }
    }
}
