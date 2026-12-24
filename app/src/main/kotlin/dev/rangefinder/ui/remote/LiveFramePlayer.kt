package dev.rangefinder.ui.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.rangefinder.camera.LiveFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Decodes live-view frames off the main thread into three bitmaps that take turns: one on
 * screen, one the renderer may still be reading, and one being decoded into.
 */
internal class LiveFramePlayer {
    /** The newest frame. Read it while drawing, so that a frame costs a redraw and nothing more. */
    var image: ImageBitmap? by mutableStateOf(null, neverEqualPolicy())
        private set

    /** Width over height of the frames. Changes only when the camera's image size does. */
    var aspectRatio by mutableFloatStateOf(3f / 2f)
        private set

    private class Slot {
        var bitmap: Bitmap? = null
        var image: ImageBitmap? = null
    }

    private val slots = Array(3) { Slot() }
    private var next = 0

    /** A cancelled [play] may still be finishing a decode when the next one starts. */
    private val playing = Mutex()

    /** Plays [frames] until cancelled. Frames that arrive during a decode are dropped. */
    suspend fun play(frames: Flow<LiveFrame>) = playing.withLock {
        frames.conflate().collect { frame ->
            val slot = slots[next]
            val decoded = withContext(Dispatchers.Default) { decode(frame.jpeg, slot) }
            if (decoded == null) return@collect
            next = (next + 1) % slots.size
            aspectRatio = decoded.width / decoded.height.toFloat()
            image = decoded
            // Wait until this one is being drawn before reusing the oldest.
            withFrameNanos {}
        }
    }

    fun clear() {
        image = null
    }

    private fun decode(jpeg: ByteArray, slot: Slot): ImageBitmap? {
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inBitmap = slot.bitmap
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } catch (_: IllegalArgumentException) {
            // The frame size grew, so the old bitmap no longer fits.
            options.inBitmap = null
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        } ?: return null
        if (bitmap !== slot.bitmap) {
            slot.bitmap = bitmap
            slot.image = bitmap.asImageBitmap()
        }
        return slot.image
    }
}

/** Decodes [jpeg] at no more than twice [sizePx] on its short side, to keep the memory small. */
internal suspend fun decodeThumbnail(jpeg: ByteArray, sizePx: Int): ImageBitmap? = withContext(Dispatchers.Default) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    val shortSide = minOf(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = generateSequence(1) { it * 2 }.first { shortSide / (it * 2) < sizePx }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.asImageBitmap()
}
