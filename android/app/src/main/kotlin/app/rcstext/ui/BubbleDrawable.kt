package app.rcstext.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.widget.TextView
import app.rcstext.utils.Joined

const val TAIL_DP = 5
private const val JOINED_RADIUS_DP = 4

/** A message bubble, with a small arrow near the bottom for the styles that have one. */
class BubbleDrawable(context: Context, color: Int, private val shape: BubbleShape, private val isIncoming: Boolean, private val joined: Joined = Joined()) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val tail = if (shape.hasTail) context.dp(TAIL_DP).toFloat() else 0f
    private val unit = context.resources.displayMetrics.density
    private val radius = shape.radiusDp * unit
    private val arrow = Path()
    private val body = Path()
    /** Small where the next bubble of the same person touches it: top and bottom on that person's side. */
    private val corners: FloatArray = run {
        val small = minOf(radius, JOINED_RADIUS_DP * unit)
        val top = if (joined.above) small else radius
        val bottom = if (joined.below) small else radius
        val (topLeft, topRight) = if (isIncoming) top to radius else radius to top
        val (bottomLeft, bottomRight) = if (isIncoming) bottom to radius else radius to bottom
        floatArrayOf(topLeft, topLeft, topRight, topRight, bottomRight, bottomRight, bottomLeft, bottomLeft)
    }

    override fun draw(canvas: Canvas) {
        val left = bounds.left + if (isIncoming) tail else 0f
        val right = bounds.right - if (isIncoming) 0f else tail
        val bottom = bounds.bottom.toFloat()
        body.rewind()
        body.addRoundRect(left, bounds.top.toFloat(), right, bottom, corners, Path.Direction.CW)
        canvas.drawPath(body, paint)
        if (!shape.hasTail || joined.below) return // only the last of a group points at who said it
        val edge = if (isIncoming) left + 1 else right - 1 // overlaps by a pixel, so no seam shows
        val lift = radius / 2
        arrow.rewind()
        arrow.moveTo(edge, bottom - lift - 14 * unit)
        arrow.lineTo(if (isIncoming) edge - tail else edge + tail, bottom - lift - 6 * unit)
        arrow.lineTo(edge, bottom - lift - 4 * unit)
        arrow.close()
        canvas.drawPath(arrow, paint)
    }

    override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, radius)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** The bubbles in the settings are drawn by the same code as the real ones, so a preview can't be wrong. */
fun Context.previewBubble(text: String, sizeSp: Int, colors: BubbleColors, shape: BubbleShape, isIncoming: Boolean): TextView =
    label(text, sizeSp, if (isIncoming) colors.receivedText else colors.sentText).apply {
        gravity = Gravity.CENTER
        minWidth = dp(38)
        background = BubbleDrawable(context, if (isIncoming) colors.received else colors.sent, shape, isIncoming)
        val tail = if (shape.hasTail) dp(TAIL_DP) else 0
        setPadding(dp(10) + if (isIncoming) tail else 0, dp(5), dp(10) + if (isIncoming) 0 else tail, dp(5))
    }
