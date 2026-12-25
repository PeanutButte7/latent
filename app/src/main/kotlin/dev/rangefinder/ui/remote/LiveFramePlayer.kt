package dev.rangefinder.ui.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.rangefinder.camera.FrameTally
import dev.rangefinder.camera.LiveFrame
import dev.rangefinder.camera.exifOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Decodes live-view frames off the main thread into three bitmaps that take turns: one on
 * screen, one the renderer may still be reading, and one being decoded into.
 */
internal class LiveFramePlayer(private val timing: (String) -> Unit = {}) {
    /** The newest frame. Read it while drawing, so that a frame costs a redraw and nothing more. */
    var image: ImageBitmap? by mutableStateOf(null, neverEqualPolicy())
        private set

    /** How many frames there have been. */
    var frameCount by mutableIntStateOf(0)
        private set

    private var tally = FrameTally()
    private var drawn = 0
    private var drawnAt: TimeMark? = null
    private var received = 0
    private val decoding = Spread()
    private val latency = Spread()
    private var arrivedNanos = 0L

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
        frames.onEach { received++ }.conflate().collect { frame ->
            val slot = slots[next]
            val decoded = withContext(Dispatchers.Default) {
                val started = System.nanoTime()
                decode(frame.jpeg, slot).also { decoding.add(System.nanoTime() - started) }
            }
            if (decoded == null) return@collect
            arrivedNanos = frame.timestampNanos
            next = (next + 1) % slots.size
            aspectRatio = decoded.width / decoded.height.toFloat()
            image = decoded
            frameCount++
            // Wait until this one is being drawn before reusing the oldest.
            withFrameNanos {}
        }
    }

    /**
     * Call after a photo. If frames then stop coming for as long as [after], calls [onPause] and returns
     * with the next frame.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun duringPause(after: Duration, onPause: suspend () -> Unit) {
        // A frame or two may still be on their way when the shutter fires.
        val last = withTimeoutOrNull(3.seconds) {
            snapshotFlow { frameCount }.mapLatest { count -> count.also { delay(after) } }.first()
        } ?: return
        withTimeoutOrNull(10.seconds) {
            coroutineScope {
                val paused = launch { onPause() }
                snapshotFlow { frameCount }.first { it != last }
                paused.cancel()
            }
        }
    }

    fun clear() {
        image = null
        tally = FrameTally()
        drawnAt = null
    }

    /** Call when drawing. Counts each frame once, however often it is drawn. */
    fun onDrawn() {
        if (frameCount == drawn) return
        drawn = frameCount
        latency.add(System.nanoTime() - arrivedNanos)
        tally.add(drawnAt?.elapsedNow() ?: Duration.ZERO)?.let {
            timing("live view drawn: $it, $received received, decoding ${decoding.take()}, drawn ${latency.take()} after arriving")
            received = 0
        }
        drawnAt = TimeSource.Monotonic.markNow()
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

/** Average and maximum of some durations. Added to and read one after the other, if not on one thread. */
private class Spread {
    private var sum = 0L
    private var count = 0
    private var longest = 0L

    fun add(nanos: Long) {
        sum += nanos
        count++
        longest = maxOf(longest, nanos)
    }

    /** Sums up and starts over. */
    fun take(): String {
        val text = String.format(Locale.ROOT, "%.1f ms (max %.1f)", sum / 1e6 / maxOf(count, 1), longest / 1e6)
        sum = 0
        count = 0
        longest = 0
        return text
    }
}

/**
 * Decodes the shot's preview the right way up, at no more than twice [sizePx] on its short side to
 * keep the memory small.
 */
internal suspend fun decodeThumbnail(shot: LastShot, sizePx: Int): ImageBitmap? = withContext(Dispatchers.Default) {
    val jpeg = shot.preview ?: return@withContext null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    val shortSide = minOf(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    options.inSampleSize = generateSequence(1) { it * 2 }.first { shortSide / (it * 2) < sizePx }
    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return@withContext null
    val degrees = previewDegrees(exifOrientation(jpeg), bitmap.width, bitmap.height, shot.orientation)
    if (degrees == 0) return@withContext bitmap.asImageBitmap()
    val turn = Matrix().apply { postRotate(degrees.toFloat()) }
    Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, true).asImageBitmap()
}
