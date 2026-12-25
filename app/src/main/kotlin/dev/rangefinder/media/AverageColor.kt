package dev.rangefinder.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The average colour of a thumbnail as 0xRRGGBB, or null if it cannot be decoded. A single colour
 * looks the same whichever way up the photo belongs, so it can be shown before that is known.
 */
internal suspend fun averageColor(jpeg: ByteArray): Int? = withContext(Dispatchers.Default) {
    // The decoder reduces a JPEG by 8 almost for free, skipping most of the work.
    val options = BitmapFactory.Options().apply { inSampleSize = 8 }
    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return@withContext null
    val pixels = middlePixels(bitmap)
    bitmap.recycle()
    averageColor(pixels)
}

/** Without the edges: a camera may pad thumbnails with black bars. */
private fun middlePixels(bitmap: Bitmap): IntArray {
    val left = bitmap.width / 6
    val top = bitmap.height / 6
    val width = bitmap.width - 2 * left
    val height = bitmap.height - 2 * top
    return IntArray(width * height).also { bitmap.getPixels(it, 0, width, left, top, width, height) }
}

internal fun averageColor(pixels: IntArray): Int? {
    if (pixels.isEmpty()) return null
    fun channel(shift: Int) = (pixels.sumOf { (it shr shift and 0xFF).toLong() } / pixels.size).toInt()
    return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}
