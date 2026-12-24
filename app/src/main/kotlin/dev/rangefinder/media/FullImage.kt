package dev.rangefinder.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** Decodes parts of a large image on the phone, so that a 26 MP photo never sits in memory whole. */
class FullImage private constructor(private val decoder: BitmapRegionDecoder, private val rotation: Int) {
    private val lock = Mutex()
    private val sideways = rotation % 180 == 90

    /** As displayed. */
    val width = if (sideways) decoder.height else decoder.width
    val height = if (sideways) decoder.width else decoder.height

    /** [region] is in displayed pixels. Null if it cannot be decoded or the image is closed. */
    suspend fun decode(region: PixelBox, sampleSize: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (decoder.isRecycled) return@withLock null
            val stored = region.toStored(decoder.width, decoder.height, rotation)
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            try {
                decoder.decodeRegion(Rect(stored.left, stored.top, stored.right, stored.bottom), options)
                    ?.let { bitmap ->
                        if (rotation == 0) return@let bitmap
                        val turn = Matrix().apply { postRotate(rotation.toFloat()) }
                        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true)
                    }
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { lock.withLock { decoder.recycle() } }

    companion object {
        /** Null for formats without region decoding, such as RAW. */
        suspend fun open(resolver: ContentResolver, uri: Uri): FullImage? = withContext(Dispatchers.IO) {
            try {
                val exif = resolver.openInputStream(uri)?.use(::ExifInterface) ?: return@withContext null
                if (exif.isFlipped) return@withContext null
                resolver.openFileDescriptor(uri, "r")?.use { FullImage(BitmapRegionDecoder.newInstance(it), exif.rotationDegrees) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

data class PixelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    /**
     * Maps a box on the displayed image to the stored one. [rotation] is how far the stored
     * image is turned clockwise for display.
     */
    fun toStored(storedWidth: Int, storedHeight: Int, rotation: Int): PixelBox = when (rotation) {
        90 -> PixelBox(top, storedHeight - right, bottom, storedHeight - left)
        180 -> PixelBox(storedWidth - right, storedHeight - bottom, storedWidth - left, storedHeight - top)
        270 -> PixelBox(storedWidth - bottom, left, storedWidth - top, right)
        else -> this
    }
}
