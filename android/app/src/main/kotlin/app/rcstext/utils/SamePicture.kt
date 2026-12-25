package app.rcstext.utils

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.File
import kotlin.math.abs

private const val SIDE = 16
/** Of 255. Copies in another size or quality stay well below it. */
private const val MOST_DIFFERENCE = 10

/** Whether both files are the same photo, no matter in which size or quality. False when one can't be read. */
fun showSamePicture(one: File, other: File): Boolean {
    val (first, second) = listOf(one, other).map { runCatching { tinyGrey(it) }.getOrNull() ?: return false }
    return areAlike(first, second)
}

fun areAlike(first: IntArray, second: IntArray): Boolean =
    first.size == second.size && first.indices.sumOf { abs(first[it] - second[it]) } <= MOST_DIFFERENCE * first.size

private fun tinyGrey(file: File): IntArray {
    val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / (SIDE * 8)))
    }
    val tiny = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(picture, SIDE * 4, SIDE * 4, true), SIDE, SIDE, true)
    return IntArray(SIDE * SIDE) { at -> tiny.getPixel(at % SIDE, at / SIDE).let { ((it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF)) / 3 } }
}
