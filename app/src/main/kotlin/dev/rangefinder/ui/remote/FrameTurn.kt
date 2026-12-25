package dev.rangefinder.ui.remote

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp
import dev.rangefinder.camera.CameraOrientation

/**
 * The live-view frame on its way from one orientation to the next. The layout takes on the new shape
 * at once; this turns and scales it back to how it was last drawn, less and less.
 */
internal class FrameTurn(private var orientation: CameraOrientation) {
    /** How far the frame starts from its new place: clockwise degrees, and the length of its long side. */
    private var fromDegrees = 0f
    private var fromLongSide = 0f

    // As last drawn.
    private var degrees = 0f
    private var longSide = 0f

    /** Call once for a new orientation. True if there is something to animate. */
    fun turnTo(next: CameraOrientation): Boolean {
        if (next == orientation) return false
        // The short way round.
        val change = Math.floorMod(orientation.degrees - next.degrees + 180, 360) - 180
        fromDegrees = degrees + change
        fromLongSide = longSide
        orientation = next
        return longSide > 0f
    }

    /** The rotation and scale for a frame of this size, with [progress] 1 at its place. */
    fun at(progress: Float, frameLongSide: Float): Pair<Float, Float> {
        val scale = if (fromLongSide > 0f && frameLongSide > 0f) lerp(fromLongSide / frameLongSide, 1f, progress) else 1f
        degrees = fromDegrees * (1f - progress)
        longSide = frameLongSide * scale
        return degrees to scale
    }
}

/**
 * Turns the frame, with everything drawn on it, whenever [orientation] changes while it is on screen.
 * [longSide] is that of the picture in a layout of the given size.
 */
@Composable
internal fun Modifier.turningTo(
    orientation: CameraOrientation,
    reduceMotion: Boolean,
    longSide: (Size) -> Float,
): Modifier {
    val turn = remember { FrameTurn(orientation) }
    // Started here rather than in an effect, which would show the new place for one frame first.
    val progress = remember(orientation) { Animatable(if (turn.turnTo(orientation) && !reduceMotion) 0f else 1f) }
    // An effects spec, since the spatial ones overshoot.
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(progress) { progress.animateTo(1f, spec) }
    return graphicsLayer {
        val (degrees, scale) = turn.at(progress.value, longSide(size))
        rotationZ = degrees
        scaleX = scale
        scaleY = scale
    }
}
