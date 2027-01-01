package dev.latent.link.fake

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import dev.latent.camera.fake.ScenePictures
import java.io.File
import kotlin.math.sin

/**
 * Real photos for the demo camera, from a folder of upright JPEGs without an EXIF orientation. Each
 * scene gets one of them, a tall one where a portrait is asked for, cropped about its centre to the
 * shape asked for. An empty or missing folder leaves the drawn scenes.
 */
internal class DemoPhotos(private val folder: () -> File) : ScenePictures {
    private class Photo(val file: File, val width: Int, val height: Int)

    private val photos by lazy {
        folder().listFiles().orEmpty().sortedBy { it.name }.mapNotNull { file ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth > 0) Photo(file, bounds.outWidth, bounds.outHeight) else null
        }
    }
    private val wide by lazy { photos.filter { it.width >= it.height } }
    private val tall by lazy { photos.filter { it.width < it.height } }

    /** Live view asks for the same photo twenty times a second. */
    private var decoded: Triple<File, Int, Bitmap>? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    @Synchronized
    override fun pixels(seed: Int, phase: Float, width: Int, height: Int): IntArray? {
        val fitting = (if (height > width) tall else wide).ifEmpty { photos }
        if (fitting.isEmpty()) return null
        val photo = fitting[Math.floorMod(seed, fitting.size)]

        var sample = 1
        while (photo.width / (sample * 2) >= width && photo.height / (sample * 2) >= height) sample *= 2
        val source = decoded?.takeIf { it.first == photo.file && it.second == sample }?.third
            ?: BitmapFactory.decodeFile(photo.file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.also { decoded?.third?.recycle(); decoded = Triple(photo.file, sample, it) }
            ?: return null

        // The largest part of the photo with the shape asked for; a little less of it while it moves.
        val moving = phase != 0f
        val zoom = if (moving) 0.93f else 1f
        val scale = minOf(source.width.toFloat() / width, source.height.toFloat() / height) * zoom
        val cropWidth = (width * scale).toInt()
        val cropHeight = (height * scale).toInt()
        val swayX = if (moving) (sin(phase * 0.9f) + 0.5f * sin(phase * 2.3f)) * 0.012f * source.width else 0f
        val swayY = if (moving) (sin(phase * 0.7f + 1f) + 0.5f * sin(phase * 1.9f)) * 0.009f * source.height else 0f
        val left = ((source.width - cropWidth) / 2 + swayX.toInt()).coerceIn(0, source.width - cropWidth)
        val top = ((source.height - cropHeight) / 2 + swayY.toInt()).coerceIn(0, source.height - cropHeight)

        val target = createBitmap(width, height)
        Canvas(target).drawBitmap(
            source, Rect(left, top, left + cropWidth, top + cropHeight), Rect(0, 0, width, height), paint,
        )
        return IntArray(width * height).also {
            target.getPixels(it, 0, width, 0, 0, width, height)
            target.recycle()
        }
    }
}
