package app.rcstext.utils

/** The part of a picture to keep, in the picture's own pixels. */
data class CropBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    fun moved(dx: Float, dy: Float, pictureWidth: Float, pictureHeight: Float): CropBox {
        val x = dx.coerceIn(-left, pictureWidth - right)
        val y = dy.coerceIn(-top, pictureHeight - bottom)
        return CropBox(left + x, top + y, right + x, bottom + y)
    }

    /**
     * Drags the sides in [sides] while the opposite ones stay put. With a [ratio] (width / height) the box keeps that
     * shape, which works from the corners only.
     */
    fun resized(sides: Sides, dx: Float, dy: Float, pictureWidth: Float, pictureHeight: Float, smallest: Float, ratio: Float? = null): CropBox {
        if (ratio == null) return CropBox(
            if (sides.left) (left + dx).coerceIn(0f, right - smallest) else left,
            if (sides.top) (top + dy).coerceIn(0f, bottom - smallest) else top,
            if (sides.right) (right + dx).coerceIn(left + smallest, pictureWidth) else right,
            if (sides.bottom) (bottom + dy).coerceIn(top + smallest, pictureHeight) else bottom,
        )
        if (!sides.isCorner) return this
        val roomWidth = if (sides.left) right else pictureWidth - left
        val roomHeight = if (sides.top) bottom else pictureHeight - top
        val widest = minOf(roomWidth, roomHeight * ratio)
        val newWidth = (width + if (sides.left) -dx else dx).coerceIn(minOf(smallest, widest), widest)
        val newHeight = newWidth / ratio
        return CropBox(
            if (sides.left) right - newWidth else left, if (sides.top) bottom - newHeight else top,
            if (sides.left) right else left + newWidth, if (sides.top) bottom else top + newHeight,
        )
    }

    data class Sides(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
        val isCorner get() = (left || right) && (top || bottom)
        val isNone get() = !left && !top && !right && !bottom
    }

    companion object {
        /** The largest box of that shape, in the middle. The whole picture without a [ratio]. */
        fun largest(pictureWidth: Float, pictureHeight: Float, ratio: Float?): CropBox {
            if (ratio == null) return CropBox(0f, 0f, pictureWidth, pictureHeight)
            val width = minOf(pictureWidth, pictureHeight * ratio)
            val height = width / ratio
            val left = (pictureWidth - width) / 2
            val top = (pictureHeight - height) / 2
            return CropBox(left, top, left + width, top + height)
        }
    }
}
