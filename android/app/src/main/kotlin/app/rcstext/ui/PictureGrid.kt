package app.rcstext.ui

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.model.Attachment

const val PICTURE_COLUMNS = 3

fun Activity.pictureLayout() = GridLayoutManager(this, PICTURE_COLUMNS)

/** Photos and videos in a grid. A tap opens one, and [onHold] gets its position. */
class PictureGrid(
    private val activity: Activity, private val palette: Palette, private val pictures: List<Attachment>, private val onHold: (Int) -> Unit,
) : RecyclerView.Adapter<PictureGrid.Cell>() {
    class Cell(root: FrameLayout, val picture: ImageView) : RecyclerView.ViewHolder(root)

    private val thumbnails = Thumbnails(activity)
    private val size = activity.resources.displayMetrics.widthPixels / PICTURE_COLUMNS

    override fun getItemCount() = pictures.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell {
        val picture = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(palette.surface); foregroundGravity = Gravity.CENTER }
        val root = FrameLayout(activity).apply {
            layoutParams = ViewGroup.LayoutParams(size, size)
            setPadding(activity.dp(1), activity.dp(1), activity.dp(1), activity.dp(1))
            addView(picture, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        return Cell(root, picture)
    }

    override fun onBindViewHolder(cell: Cell, position: Int) {
        val attachment = pictures[position]
        cell.picture.setImageDrawable(null)
        cell.picture.foreground = if (attachment.isVideo) activity.getDrawable(R.drawable.ic_play) else null
        cell.picture.contentDescription = attachment.kindLabel
        if (attachment.isOnPhone) thumbnails.show(attachment, cell.picture, size) else cell.picture.tag = null
        cell.itemView.setOnClickListener { activity.openAttachment(attachment, it) }
        cell.itemView.setOnLongClickListener { onHold(cell.bindingAdapterPosition); true }
    }
}
