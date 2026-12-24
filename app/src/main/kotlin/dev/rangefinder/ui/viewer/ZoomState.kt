package dev.rangefinder.ui.viewer

import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.util.lerp
import dev.rangefinder.ui.common.rubberBandDrag
import dev.rangefinder.ui.common.rubberBandZoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Where the photo is: scaled around the centre of the screen, then moved by [offset]. */
internal data class Placement(val scale: Float, val offset: Offset) {
    /** Scales to [newScale] so that the point of the photo under [focus] stays there. */
    fun zoomedTo(newScale: Float, focus: Offset, container: Size): Placement {
        val fromCentre = focus - Offset(container.width / 2, container.height / 2)
        return Placement(newScale, fromCentre - (fromCentre - offset) * (newScale / scale))
    }

    /** Moves the photo back so that it covers the screen where it can, and is centred where not. */
    fun withinBounds(container: Size, content: Size): Placement {
        val limit = panLimit(scale, container, content)
        return copy(offset = Offset(offset.x.coerceIn(-limit.x, limit.x), offset.y.coerceIn(-limit.y, limit.y)))
    }
}

/** How far the photo may be moved from the centre in either direction. */
internal fun panLimit(scale: Float, container: Size, content: Size) = Offset(
    ((content.width * scale - container.width) / 2).coerceAtLeast(0f),
    ((content.height * scale - container.height) / 2).coerceAtLeast(0f),
)

/** The part of the photo on screen, as fractions of it, with [margin] screens around. */
internal fun visiblePart(placement: Placement, container: Size, content: Size, margin: Float): Rect {
    fun part(screen: Float, photo: Float, offset: Float): Pair<Float, Float> {
        val size = photo * placement.scale
        val start = screen / 2 + offset - size / 2
        val extra = screen * margin
        return ((-extra - start) / size).coerceIn(0f, 1f) to ((screen + extra - start) / size).coerceIn(0f, 1f)
    }
    val (left, right) = part(container.width, content.width, placement.offset.x)
    val (top, bottom) = part(container.height, content.height, placement.offset.y)
    return Rect(left, top, right, bottom)
}

/** Zoom and pan of one page. Read the values in the layout or draw phase only. */
@Stable
internal class ZoomState(
    private val scope: CoroutineScope,
    private val decay: DecayAnimationSpec<Float>,
) {
    var scale by mutableFloatStateOf(1f)
        private set
    private var x by mutableFloatStateOf(0f)
    private var y by mutableFloatStateOf(0f)
    val placement get() = Placement(scale, Offset(x, y))

    /** Size of the page, and of the photo fitted into it. */
    var container by mutableStateOf(Size.Zero)
    var content by mutableStateOf(Size.Zero)
    var maxScale = 4f

    val isZoomed by derivedStateOf { scale > 1.01f }

    private var motion: Job? = null
    private var focus = Offset.Zero

    /** A finger landed: whatever is moving stops where it is. */
    fun stop() {
        motion?.cancel()
    }

    fun reset() {
        stop()
        place(Placement(1f, Offset.Zero))
    }

    fun pinch(centroid: Offset, pan: Offset, zoom: Float) {
        focus = centroid
        val next = rubberBandZoom(scale, zoom, 1f, maxScale)
        val zoomed = placement.zoomedTo(next, centroid - pan, container)
        place(zoomed.copy(offset = zoomed.offset + pan))
    }

    fun pan(delta: Offset) {
        val limit = panLimit(scale, container, content)
        x = rubberBandDrag(x, delta.x, -limit.x, limit.x)
        y = rubberBandDrag(y, delta.y, -limit.y, limit.y)
    }

    fun release(velocity: Velocity, reduceMotion: Boolean) {
        stop()
        val allowed = scale.coerceIn(1f, maxScale)
        val inBounds = placement.zoomedTo(allowed, focus, container).withinBounds(container, content)
        when {
            reduceMotion -> place(inBounds)
            allowed != scale -> moveTo(inBounds, damping = 0.85f)
            else -> {
                val limit = panLimit(scale, container, content)
                motion = scope.launch {
                    launch { settle(x, velocity.x, limit.x) { x = it } }
                    launch { settle(y, velocity.y, limit.y) { y = it } }
                }
            }
        }
    }

    /** Double tap: in to [at], or back out. Not a drag, so no bounce. */
    fun toggle(at: Offset, reduceMotion: Boolean) {
        stop()
        val target =
            if (isZoomed) Placement(1f, Offset.Zero)
            else placement.zoomedTo(DOUBLE_TAP_SCALE.coerceAtMost(maxScale), at, container)
                .withinBounds(container, content)
        if (reduceMotion) place(target) else moveTo(target, damping = 1f)
    }

    private fun place(placement: Placement) {
        scale = placement.scale
        x = placement.offset.x
        y = placement.offset.y
    }

    /** Scale and offset follow one progress value, so the photo moves in a straight line. */
    private fun moveTo(target: Placement, damping: Float) {
        val start = placement
        motion = scope.launch {
            animate(
                0f, 1f,
                animationSpec = spring(damping, stiffness = 700f, visibilityThreshold = 0.001f),
            ) { progress, _ ->
                scale = lerp(start.scale, target.scale, progress)
                x = lerp(start.offset.x, target.offset.x, progress)
                y = lerp(start.offset.y, target.offset.y, progress)
            }
        }
    }

    /** Glides on, unless that would leave the photo's edge: then it springs to the edge. */
    private suspend fun settle(position: Float, velocity: Float, limit: Float, onMove: (Float) -> Unit) {
        val target = decay.calculateTargetValue(position, velocity)
        if (target in -limit..limit && abs(position) <= limit) {
            AnimationState(position, velocity).animateDecay(decay) { onMove(value) }
        } else {
            animate(
                position, target.coerceIn(-limit, limit), velocity,
                spring(dampingRatio = 0.9f, stiffness = 500f, visibilityThreshold = 0.5f),
            ) { value, _ -> onMove(value) }
        }
    }

    private companion object {
        const val DOUBLE_TAP_SCALE = 2.5f
    }
}
