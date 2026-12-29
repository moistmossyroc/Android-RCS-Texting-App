package app.rcstext.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.utils.mixColors

const val TILE_RADIUS_DP = 14
private const val TILE_SIDE_DP = 10
private const val TILE_GAP_DP = 3

private fun Context.tileShape(fill: Int, edge: Int): GradientDrawable =
    roundedShape(fill, dp(TILE_RADIUS_DP).toFloat()).apply { setStroke(dp(1), edge) }

/** A tile that holds several rows, or null when the user has tiles off. */
fun Context.groupTile(palette: Palette): Drawable? = palette.tiles?.let { tileShape(it.tile, it.edge) }

/** Behind a row in a list. [isRaised] sets a tile off from its neighbors, for a chat with something new. */
fun Context.listRowBackground(palette: Palette, isSelected: Boolean = false, isRaised: Boolean = false): Drawable {
    val tiles = palette.tiles ?: return if (isSelected) ColorDrawable(palette.selectedColor()) else rippleRow(palette)
    val shape = when {
        isSelected -> tileShape(mixColors(tiles.tile, palette.accent, 0.25f), palette.accent)
        isRaised -> tileShape(mixColors(tiles.raised, palette.accent, 0.08f), mixColors(tiles.edge, palette.accent, 0.45f))
        else -> tileShape(tiles.tile, tiles.edge)
    }
    return RippleDrawable(ColorStateList.valueOf(palette.accent and 0x33FFFFFF), shape, roundedShape(-1, dp(TILE_RADIUS_DP).toFloat()))
}

/** Gives a list's row its size, and its place among the others when it is a tile. What is in it stays where it was. */
fun View.placeInList(palette: Palette, heightPx: Int, paddingYDp: Int = 0) {
    val side = if (palette.tiles == null) 0 else context.dp(TILE_SIDE_DP)
    val gap = if (palette.tiles == null) 0 else context.dp(TILE_GAP_DP)
    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx).apply { setMargins(side, gap, side, gap) }
    val inside = context.dp(16) - side / 2
    setPadding(inside, context.dp(paddingYDp), inside, context.dp(paddingYDp))
}
