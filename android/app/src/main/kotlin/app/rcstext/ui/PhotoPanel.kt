package app.rcstext.ui

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.utils.EventLog
import app.rcstext.utils.videoLength
import java.util.concurrent.Executors

class RecentPhoto(val uri: Uri, val isVideo: Boolean, val length: Long)
class PanelButton(val icon: Int, val name: String, val onClick: () -> Unit)

/** Opens where the keyboard was: buttons on top, and below them the newest photos to tap, in the order they will be sent. */
class PhotoPanel(
    private val activity: Activity, private val palette: Palette, buttons: List<PanelButton>,
    private val chosen: () -> List<Uri?>, private val onTap: (RecentPhoto) -> Unit,
) {
    private val adapter = PhotoGrid()
    private val backCallback = OnBackInvokedCallback { close() }
    private val message = activity.label("", 16, palette.dimText).apply { gravity = Gravity.CENTER; setPadding(activity.dp(24), 0, activity.dp(24), 0) }
    var isOpen = false
        private set

    val view: LinearLayout = activity.column().apply {
        visibility = View.GONE
        addView(activity.row().apply {
            buttons.forEach { button ->
                addView(activity.column().apply {
                    gravity = Gravity.CENTER
                    background = rippleRow(palette)
                    addView(ImageView(context).apply { setImageResource(button.icon); imageTintList = android.content.res.ColorStateList.valueOf(palette.text) })
                    addView(activity.label(button.name, 12, palette.dimText).apply { setPadding(0, activity.dp(3), 0, 0) }, LinearLayout.LayoutParams(WRAP, WRAP))
                    setOnClickListener { button.onClick() }
                }, LinearLayout.LayoutParams(0, activity.dp(60), 1f))
            }
        })
        addView(FrameLayout(context).apply {
            addView(RecyclerView(context).apply {
                layoutManager = GridLayoutManager(context, COLUMNS)
                adapter = this@PhotoPanel.adapter
                itemAnimator = null
                setHasFixedSize(true)
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(message, FrameLayout.LayoutParams(MATCH, MATCH))
        }, LinearLayout.LayoutParams(MATCH, activity.dp(280)))
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        view.visibility = View.VISIBLE
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        load()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        view.visibility = View.GONE
        activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
    }

    fun refreshChosen() = adapter.notifyDataSetChanged()

    /** Also called after the permission question was answered. */
    fun load() {
        val canRead = READABLE.any { activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        message.visibility = if (canRead) View.GONE else View.VISIBLE
        if (!canRead) {
            message.text = "Tap to show your recent photos here"
            message.setOnClickListener { activity.requestPermissions(READABLE, PERMISSION_REQUEST) }
            return
        }
        threads.execute {
            val photos = runCatching(::readRecent).onFailure { EventLog.addError("reading recent photos", it) }.getOrDefault(emptyList())
            activity.runOnUiThread {
                adapter.show(photos)
                if (photos.isEmpty()) { message.visibility = View.VISIBLE; message.text = "No photos yet" }
            }
        }
    }

    private fun readRecent(): List<RecentPhoto> {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val options = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "$type IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})")
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, MAX_SHOWN)
        }
        val photos = ArrayList<RecentPhoto>()
        activity.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, type, MediaStore.MediaColumns.DURATION), options, null)?.use { row ->
            while (row.moveToNext()) {
                val isVideo = row.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val folder = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                photos += RecentPhoto(ContentUris.withAppendedId(folder, row.getLong(0)), isVideo, row.getLong(2))
            }
        }
        return photos
    }

    private class Cell(val root: FrameLayout, val picture: ImageView, val length: TextView, val number: TextView) : RecyclerView.ViewHolder(root)

    private inner class PhotoGrid : RecyclerView.Adapter<Cell>() {
        private var photos: List<RecentPhoto> = emptyList()
        private val size = activity.resources.displayMetrics.widthPixels / COLUMNS

        fun show(newPhotos: List<RecentPhoto>) { photos = newPhotos; notifyDataSetChanged() }
        override fun getItemCount() = photos.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell = with(activity) {
            val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(palette.surface) }
            val length = label("", 12, -1).apply { background = roundedShape(0x99000000.toInt(), dp(4).toFloat()); setPadding(dp(5), dp(1), dp(5), dp(1)) }
            val number = label("", 14, palette.onAccent).apply { gravity = Gravity.CENTER; background = ovalShape(palette.accent).apply { setStroke(dp(2), -1) } }
            val root = FrameLayout(this).apply {
                layoutParams = ViewGroup.LayoutParams(size, size)
                setPadding(dp(1), dp(1), dp(1), dp(1))
                addView(picture, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(length, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), 0, 0, dp(6)) })
                addView(number, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) })
            }
            Cell(root, picture, length, number)
        }

        override fun onBindViewHolder(cell: Cell, position: Int) {
            val photo = photos[position]
            val order = chosen().indexOf(photo.uri)
            cell.length.visibility = if (photo.isVideo) View.VISIBLE else View.GONE
            cell.length.text = videoLength(photo.length)
            cell.number.visibility = if (order >= 0) View.VISIBLE else View.GONE
            cell.number.text = "${order + 1}"
            cell.picture.scaleX = if (order >= 0) 0.86f else 1f
            cell.picture.scaleY = cell.picture.scaleX
            cell.root.setBackgroundColor(if (order >= 0) palette.selectedColor() else 0)
            cell.root.contentDescription = (if (photo.isVideo) "Video" else "Photo") + if (order >= 0) ", chosen" else ""
            cell.root.setOnClickListener { onTap(photo) }
            showThumbnail(cell.picture, photo.uri)
        }

        private fun showThumbnail(view: ImageView, uri: Uri) {
            if (view.tag == uri && view.drawable != null) return
            view.tag = uri
            view.setImageDrawable(null)
            cache.get(uri)?.let { return view.setImageBitmap(it) }
            threads.execute {
                if (view.tag != uri) return@execute // already scrolled past
                val picture = runCatching { activity.contentResolver.loadThumbnail(uri, Size(size, size), null) }.getOrNull() ?: return@execute
                cache.put(uri, picture)
                view.post { if (view.tag == uri) view.setImageBitmap(picture) }
            }
        }
    }

    companion object {
        const val PERMISSION_REQUEST = 7
        private const val COLUMNS = 3
        private const val MAX_SHOWN = 500
        private val READABLE = listOfNotNull(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
            if (Build.VERSION.SDK_INT >= 34) Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED else null,
        ).toTypedArray()
        private val threads = Executors.newFixedThreadPool(3)
        private val cache = object : LruCache<Uri, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
            override fun sizeOf(key: Uri, value: Bitmap) = value.allocationByteCount
        }
    }
}
