package app.rcstext.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.model.MessagePart
import app.rcstext.utils.readableTextColor

/** Draws a check mark next to every picture, file and text while something is selected. MessageAdapter keeps the room for it free. */
class SelectionMarks(
    context: Context, palette: Palette, private val selected: Set<MessagePart>, private val partViews: (View) -> List<Pair<MessagePart, View>>,
) : RecyclerView.ItemDecoration() {
    private val radius = context.dp(10).toFloat()
    private val center = context.dp(18).toFloat()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.highlight; style = Paint.Style.STROKE; strokeWidth = context.dp(2).toFloat() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.highlight }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = readableTextColor(palette.highlight)
        textAlign = Paint.Align.CENTER
        textSize = context.dp(15).toFloat()
    }
    private val bounds = Rect()

    override fun onDrawOver(canvas: Canvas, list: RecyclerView, state: RecyclerView.State) {
        if (selected.isEmpty()) return
        for (index in 0 until list.childCount) {
            val row = list.getChildAt(index)
            partViews(row).forEach { (part, view) ->
                bounds.set(0, 0, view.width, view.height)
                list.offsetDescendantRectToMyCoords(view, bounds)
                val x = row.left + center
                val y = bounds.exactCenterY()
                if (part in selected) {
                    canvas.drawCircle(x, y, radius, fill)
                    canvas.drawText("\u2713", x, y - (mark.ascent() + mark.descent()) / 2, mark)
                } else canvas.drawCircle(x, y, radius - ring.strokeWidth / 2, ring)
            }
        }
    }
}
