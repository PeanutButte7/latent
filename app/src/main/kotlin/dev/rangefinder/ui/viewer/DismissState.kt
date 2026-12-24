package dev.rangefinder.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import dev.rangefinder.ui.common.rubberBandDrag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Far enough, or fast enough over a short distance. [flick] is the speed that counts as fast. */
internal fun shouldDismiss(offset: Float, velocity: Float, travel: Float, flick: Float): Boolean =
    velocity > -flick && (offset > travel * 0.4f || (velocity > flick && offset > 0))

/** Swipe down to close. The scrim, the photo's size and the bars all follow from [offset]. */
@Stable
internal class DismissState(private val scope: CoroutineScope) {
    var offset by mutableFloatStateOf(0f)
        private set

    /** Distance after which the photo has left the screen. */
    var travel = 1f

    val progress get() = (offset / travel).coerceIn(0f, 1f)

    private var motion: Job? = null
    private var leaving = false

    /** False once the photo is on its way out for good. */
    fun stop(): Boolean {
        if (!leaving) motion?.cancel()
        return !leaving
    }

    fun drag(delta: Float) {
        offset = rubberBandDrag(offset, delta, 0f, Float.MAX_VALUE)
    }

    fun release(velocity: Float, flick: Float, reduceMotion: Boolean, onDismiss: () -> Unit) {
        if (shouldDismiss(offset, velocity, travel, flick)) {
            leaving = true
            if (reduceMotion) return onDismiss()
            motion = scope.launch {
                settle(travel, velocity, damping = 1f)
                onDismiss()
            }
        } else if (reduceMotion) {
            offset = 0f
        } else {
            motion = scope.launch { settle(0f, velocity, damping = 0.85f) }
        }
    }

    private suspend fun settle(target: Float, velocity: Float, damping: Float) = animate(
        offset, target, velocity,
        spring(damping, stiffness = 700f, visibilityThreshold = 1f),
    ) { value, _ -> offset = value }
}
