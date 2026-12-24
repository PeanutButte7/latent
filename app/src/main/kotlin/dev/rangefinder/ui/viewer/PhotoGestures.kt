package dev.rangefinder.ui.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Pause after which a finger counts as resting. The same as in Compose's own scrolling. */
private const val REST_MILLIS = 40L

private enum class Gesture { Undecided, Pinch, Pan, Dismiss }

/**
 * All touch handling of one page. Must sit outside the layer it moves, or positions would shift
 * with it. Sideways drags on a photo that is not zoomed are left alone, for the pager.
 */
internal suspend fun PointerInputScope.photoGestures(
    zoom: ZoomState,
    dismiss: DismissState,
    reduceMotion: () -> Boolean,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
) = awaitEachGesture {
    var down = awaitFirstDown(requireUnconsumed = false)
    var second = false
    while (true) {
        if (!trackUntilTap(down, zoom, dismiss, reduceMotion, onDismiss)) return@awaitEachGesture
        if (second) return@awaitEachGesture zoom.toggle(down.position, reduceMotion())
        down = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
            awaitFirstDown(requireUnconsumed = false)
        } ?: return@awaitEachGesture onTap()
        second = true
    }
}

/** Follows the fingers until they lift. Returns whether it was only a tap. */
private suspend fun AwaitPointerEventScope.trackUntilTap(
    down: PointerInputChange,
    zoom: ZoomState,
    dismiss: DismissState,
    reduceMotion: () -> Boolean,
    onDismiss: () -> Unit,
): Boolean {
    if (!dismiss.stop()) return false
    zoom.stop()
    val velocity = VelocityTracker()
    var travelled = Offset.Zero
    // Caught on its way back: this finger already holds the photo.
    var gesture = if (dismiss.offset != 0f) Gesture.Dismiss else Gesture.Undecided
    var sinceDecided = Offset.Zero
    val finger = down.id
    val flick = 800.dp.toPx()
    var lastTime = down.uptimeMillis
    var lastMove = down.uptimeMillis
    var finished = false

    fun release() {
        finished = true
        // A finger that rested before lifting throws nothing, whatever it did earlier.
        val speed = if (lastTime - lastMove > REST_MILLIS) Velocity.Zero else velocity.calculateVelocity()
        when (gesture) {
            Gesture.Pinch, Gesture.Pan -> zoom.release(speed, reduceMotion())
            Gesture.Dismiss -> dismiss.release(speed.y, flick, reduceMotion(), onDismiss)
            Gesture.Undecided -> zoom.release(Velocity.Zero, reduceMotion())
        }
    }

    try {
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            lastTime = event.changes[0].uptimeMillis

            if (gesture == Gesture.Undecided) {
                if (event.changes.any { it.isConsumed }) { // The pager has taken over.
                    release()
                    return false
                }
                if (pressed == 0) {
                    release()
                    event.changes.forEach { it.consume() }
                    return lastTime - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                }
                travelled += event.changes.find { it.id == finger }?.positionChange() ?: Offset.Zero
                gesture = when {
                    pressed >= 2 -> Gesture.Pinch
                    travelled.getDistance() <= viewConfiguration.touchSlop -> Gesture.Undecided
                    zoom.isZoomed -> Gesture.Pan
                    travelled.y > abs(travelled.x) -> Gesture.Dismiss
                    else -> {
                        release()
                        return false
                    }
                }
                if (gesture == Gesture.Undecided) continue
            }

            if (pressed == 0) {
                event.changes.forEach { it.consume() }
                release()
                return false
            }

            val pan = when (gesture) {
                Gesture.Pinch -> event.calculatePan()
                // One finger leads; others are ignored. If it lifts first, the gesture ends there.
                else -> {
                    val lead = event.changes.find { it.id == finger }
                    if (lead == null || !lead.pressed) {
                        event.changes.forEach { it.consume() }
                        release()
                        consumeUntilUp()
                        return false
                    }
                    lead.positionChange()
                }
            }
            sinceDecided += pan
            velocity.addPosition(lastTime, sinceDecided)
            if (pan != Offset.Zero) lastMove = lastTime
            when (gesture) {
                Gesture.Pinch -> {
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (centroid != Offset.Unspecified) zoom.pinch(centroid, pan, event.calculateZoom())
                }
                Gesture.Pan -> zoom.pan(pan)
                Gesture.Dismiss -> dismiss.drag(pan.y)
                Gesture.Undecided -> Unit
            }
            event.changes.forEach { it.consume() }
        }
    } finally {
        // Cancelled by the system or by leaving the screen: never stay half-way.
        if (!finished) release()
    }
}

private suspend fun AwaitPointerEventScope.consumeUntilUp() {
    while (true) {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) return
    }
}
