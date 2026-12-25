package app.rcstext.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.model.Attachment

/** One line in a list of people or search results. */
class ListEntry(val title: String, val detail: CharSequence, val isSelected: Boolean, val drawAvatar: (TextView) -> Unit, val onHold: () -> Unit = {}, val picture: Attachment? = null, val onTap: () -> Unit)

/** [thumbnails] is only needed for entries with a picture. */
class EntryAdapter(private val palette: Palette, private val thumbnails: Thumbnails? = null) : RecyclerView.Adapter<EntryAdapter.Row>() {
    class Row(val root: LinearLayout, val avatar: TextView, val title: TextView, val detail: TextView, val picture: ImageView) : RecyclerView.ViewHolder(root)

    private var entries: List<ListEntry> = emptyList()

    fun show(newEntries: List<ListEntry>) {
        entries = newEntries
        notifyDataSetChanged()
    }

    override fun getItemCount() = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row = with(parent.context) {
        val avatar = label("", 17, -1).apply { gravity = Gravity.CENTER }
        val title = label("", 16, palette.text, singleLine = true)
        val detail = label("", 13, palette.dimText).apply { maxLines = 2 }
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = roundedShape(palette.surface, dp(8).toFloat()); clipToOutline = true }
        val root = row().apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, WRAP)
            minimumHeight = dp(64)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = rippleRow(palette)
            addView(avatar, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(column().apply { setPadding(dp(14), 0, 0, 0); addView(title); addView(detail) }, stretch())
            addView(picture, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(10) })
        }
        Row(root, avatar, title, detail, picture)
    }

    override fun onBindViewHolder(row: Row, position: Int) {
        val entry = entries[position]
        row.title.text = entry.title
        row.detail.text = entry.detail
        row.detail.visibility = if (entry.detail.isEmpty()) View.GONE else View.VISIBLE
        row.picture.setImageDrawable(null)
        row.picture.visibility = if (entry.picture == null) View.GONE else View.VISIBLE
        entry.picture?.let { thumbnails?.show(it, row.picture, row.picture.context.dp(52)) }
        entry.drawAvatar(row.avatar)
        if (entry.isSelected) row.avatar.apply {
            tag = null // a picture still loading must not replace the tick
            text = "\u2713"
            setTextColor(palette.onAccent)
            background = ovalShape(palette.accent)
        }
        row.root.setOnClickListener { entry.onTap() }
        row.root.setOnLongClickListener { entry.onHold(); true }
    }
}
