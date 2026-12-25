package dev.rangefinder.ui.common

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import dev.rangefinder.media.croppedSize
import kotlin.math.roundToInt

/**
 * Shows the photo whole, or with [square] fills the cell with its centre. Where the cell has the
 * photo's shape but for the rounding, fills it, so that no hairline of background is left at an edge.
 *
 * The black bars a thumbnail may have end up outside the cell, if the size of the [photo] as displayed
 * is given. Unlike cutting them off, that costs no copy of the pixels, and the image in memory serves
 * cells of any size, so that changing the number of columns does not decode it again.
 */
internal data class PhotoScale(val photo: Pair<Int, Int>?, val square: Boolean = false) : ContentScale {
    override fun computeScaleFactor(srcSize: Size, dstSize: Size): ScaleFactor {
        val (width, height) = croppedSize(
            srcSize.width.roundToInt(), srcSize.height.roundToInt(), photo?.first ?: 0, photo?.second ?: 0,
        )
        val x = dstSize.width / width
        val y = dstSize.height / height
        val whole = minOf(x, y)
        val filling = maxOf(x, y)
        val scale = if (square || filling < whole * 1.02f) filling else whole
        return ScaleFactor(scale, scale)
    }
}
