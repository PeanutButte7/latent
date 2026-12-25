package dev.rangefinder.ui.home.hero

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import dev.rangefinder.media.CameraItem
import dev.rangefinder.media.CameraLibrary
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.croppedSize
import dev.rangefinder.media.displaySize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * The newest photo as the camera's own screen would show it, each time that is another one. Only if it
 * is on the phone and known which way up it belongs: the photos in the grid come first, and the newest
 * is among them, so this only has to wait.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun newestPicture(library: CameraLibrary): Flow<Bitmap> =
    library.state.map { it.items.firstOrNull() }.distinctUntilChanged().flatMapLatest { item ->
        if (item == null) return@flatMapLatest emptyFlow()
        // A new thumbnail edge means that a thumbnail has just been stored.
        combine(item.file, item.shape, item.thumbnailEdge, ::Triple).mapLatest { (file, shape, _) ->
            if (file == null || shape == null) null else picture(library, item)
        }
    }.mapNotNull { it }

private suspend fun picture(library: CameraLibrary, item: CameraItem): Bitmap? {
    val jpeg = library.loadIfCached(item, Rendition.Preview) ?: library.loadIfCached(item, Rendition.Thumbnail) ?: return null
    val size = item.file.value?.let { displaySize(it.info, item.shape.value) }
    return withContext(Dispatchers.Default) {
        try {
            onScreen(decode(jpeg), size)
        } catch (_: IOException) {
            null
        }
    }
}

/** Upright, and no larger than there is use for. */
private fun decode(jpeg: ByteArray): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / (2 * SCREEN_WIDTH)))
    }

/** The whole photo in the middle of a black 3:2 screen, without the bars its thumbnail may have. */
private fun onScreen(photo: Bitmap, size: Pair<Int, Int>?): Bitmap {
    val (width, height) = croppedSize(photo.width, photo.height, size?.first ?: 0, size?.second ?: 0)
    val left = (photo.width - width) / 2
    val top = (photo.height - height) / 2
    val scale = minOf(SCREEN_WIDTH.toFloat() / width, SCREEN_HEIGHT.toFloat() / height)
    val shownWidth = width * scale
    val shownHeight = height * scale
    val x = (SCREEN_WIDTH - shownWidth) / 2
    val y = (SCREEN_HEIGHT - shownHeight) / 2
    return Bitmap.createBitmap(SCREEN_WIDTH, SCREEN_HEIGHT, Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(
            photo, Rect(left, top, left + width, top + height), RectF(x, y, x + shownWidth, y + shownHeight),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
    }
}

/** What the window in the shutter speed dial shows. */
internal fun isoPicture(iso: String?): Bitmap = Bitmap.createBitmap(ISO_WIDTH, ISO_HEIGHT, Bitmap.Config.ARGB_8888).also {
    val canvas = Canvas(it)
    canvas.drawColor(Color.BLACK)
    if (iso == null) return@also
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (iso == "A") Color.RED else Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = ISO_HEIGHT * 0.8f
    }
    val wide = paint.measureText(iso)
    if (wide > ISO_WIDTH * 0.9f) paint.textSize *= ISO_WIDTH * 0.9f / wide
    canvas.drawText(iso, ISO_WIDTH / 2f, ISO_HEIGHT / 2f - (paint.ascent() + paint.descent()) / 2, paint)
}

private const val SCREEN_WIDTH = 480
private const val SCREEN_HEIGHT = 320
private const val ISO_WIDTH = 128
private const val ISO_HEIGHT = 60
