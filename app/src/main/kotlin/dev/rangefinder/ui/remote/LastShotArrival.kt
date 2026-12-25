package dev.rangefinder.ui.remote

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt

/**
 * The last photo's thumbnail, and its way from the live view, where it was taken, to the button that
 * keeps it. The button goes on showing the photo before until the new one has arrived.
 */
internal class LastShotArrival {
    /** On the button. */
    var landed: ImageBitmap? by mutableStateOf(null)
        private set

    /** On its way, or null. */
    var flying: ImageBitmap? by mutableStateOf(null)
        private set

    /** Whether [landed] came flying and so needs no other entrance. */
    var flew = false
        private set

    /** Read while drawing. */
    val progress = Animatable(1f)

    /** Where the live view and the button are, in the root. Not state: they are only read while drawing. */
    var frame = Rect.Zero
    var button = Rect.Zero

    /** Cancelled by the next photo, which takes over from wherever this one is. */
    suspend fun arrive(image: ImageBitmap?, fly: Boolean) {
        flew = fly && image != null && !frame.isEmpty && !button.isEmpty
        if (flew) {
            progress.snapTo(0f)
            flying = image
            progress.animateTo(1f, tween(FLIGHT_MS, easing = LinearOutSlowInEasing))
        }
        landed = image
        flying = null
    }

    private companion object {
        const val FLIGHT_MS = 280
    }
}

/** Fetches the picture for [shot] whenever it changes and lets it fly in if it is new to this screen. */
@Composable
internal fun rememberLastShotArrival(shot: LastShot?, live: Boolean, reduceMotion: Boolean): LastShotArrival {
    val arrival = remember { LastShotArrival() }
    val sizePx = with(LocalDensity.current) { THUMBNAIL_SIZE.roundToPx() }
    // One taken earlier, such as before a visit to the viewer, is simply there. So is one whose file name came late.
    val known = remember { arrayOf(shot?.preview) }
    LaunchedEffect(shot, sizePx) {
        val image = shot?.let { decodeThumbnail(it, sizePx) }
        val new = shot?.preview != null && shot.preview !== known[0]
        known[0] = shot?.preview
        arrival.arrive(image, fly = new && live && !reduceMotion)
    }
    return arrival
}

/** Draws the thumbnail while it flies. Lay it over everything else, from the root's top left corner. */
@Composable
internal fun FlyingShot(arrival: LastShotArrival, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    val image = arrival.flying ?: return
    val path = remember { Path() }
    Canvas(modifier) {
        val t = arrival.progress.value
        // It leaves from the middle of the live view, small enough to leave most of that in sight.
        val scale = START_SIZE * minOf(arrival.frame.width / image.width, arrival.frame.height / image.height)
        val start = Size(image.width * scale, image.height * scale)
        val from = Rect(arrival.frame.center - Offset(start.width / 2f, start.height / 2f), start)
        val at = lerp(from, arrival.button, t)
        val corner = lerp(12.dp.toPx(), arrival.button.width / 2f, t)
        path.rewind()
        path.addRoundRect(RoundRect(at, CornerRadius(corner)))
        rotate(uprightAngle() * t, at.center) {
            clipPath(path) {
                // Fills the shape at every step, as the button crops it at the end.
                val fill = maxOf(at.width / image.width, at.height / image.height)
                val size = IntSize((image.width * fill).roundToInt(), (image.height * fill).roundToInt())
                val topLeft = IntOffset(
                    (at.center.x - size.width / 2f).roundToInt(),
                    (at.center.y - size.height / 2f).roundToInt(),
                )
                drawImage(image, dstOffset = topLeft, dstSize = size, alpha = (t * 4f).coerceAtMost(1f))
            }
        }
    }
}

private const val START_SIZE = 0.5f
