package dev.rangefinder.ui.remote

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Magnification of the preview, on the phone only. The picture is drawn scaled by [scale] around
 * the centre of the frame and then moved by [offsetX], [offsetY] pixels.
 *
 * Read the values while drawing, never while composing.
 */
internal class PreviewZoom(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set

    var reduceMotion = false
    val isMagnified: Boolean get() = scale > 1.01f
    val isMoving: Boolean get() = job?.isActive == true

    private var job: Job? = null
    private var window = Size.Zero
    private var picture = Size.Zero

    // Finger positions without the rubber band.
    private var rawScale = 1f
    private var rawX = 0f
    private var rawY = 0f

    /** [window] is what the picture is seen through; [picture] its size at 1x, more than that where it is cropped. */
    fun grab(window: Size, picture: Size) {
        job?.cancel()
        this.window = window
        this.picture = picture
        rawScale = unRubberBand(scale, 1f, ZoomMath.MAX_SCALE)
        rawX = unRubberBand(offsetX, -maxX(), maxX())
        rawY = unRubberBand(offsetY, -maxY(), maxY())
    }

    fun panBy(x: Float, y: Float) {
        rawX += x
        rawY += y
        showOffset()
    }

    /** [focus] is the middle of the fingers, measured from the centre of the frame. */
    fun pinchBy(change: Float, focus: Offset) {
        val before = scale
        rawScale *= change
        scale = rubberBand(rawScale, 1f, ZoomMath.MAX_SCALE)
        rawX = ZoomMath.offsetAround(rawX, focus.x, scale / before)
        rawY = ZoomMath.offsetAround(rawY, focus.y, scale / before)
        showOffset()
    }

    /** Fingers up. [velocity] is in pixels per second, zero after a pinch. */
    fun release(velocity: Velocity) {
        job?.cancel()
        // A hair of magnification is a pinch that meant to go all the way back.
        val target = if (scale < 1.08f) 1f else scale.coerceAtMost(ZoomMath.MAX_SCALE)
        when {
            target != scale -> scaleTo(target, AFTER_DRAG)
            reduceMotion -> show(scale, offsetX.coerceIn(-maxX(), maxX()), offsetY.coerceIn(-maxY(), maxY()))
            else -> job = scope.launch {
                launch { settle(velocity.x, { offsetX }, { offsetX = it }, maxX()) }
                launch { settle(velocity.y, { offsetY }, { offsetY = it }, maxY()) }
            }
        }
    }

    /** Back to the whole frame. */
    fun reset() {
        job?.cancel()
        if (scale != 1f || offsetX != 0f || offsetY != 0f) scaleTo(1f, Spring.DampingRatioNoBouncy)
    }

    /** At once, for when the live view goes away. */
    fun clear() {
        job?.cancel()
        show(1f, 0f, 0f)
    }

    /** The offset follows from the scale, so the two arrive together. */
    private fun scaleTo(target: Float, damping: Float) {
        val fromScale = scale
        val fromX = offsetX
        val fromY = offsetY
        fun at(value: Float) {
            // At 1x the offset must be zero; in between it shrinks along with the extra scale.
            val part = if (abs(fromScale - 1f) < 1e-3f) 0f else ((value - 1f) / (fromScale - 1f)).coerceIn(0f, 1f)
            val maxX = maxX(value)
            val maxY = maxY(value)
            if (target == 1f) show(value, fromX * part, fromY * part)
            else show(value, (fromX * part).coerceIn(-maxX, maxX), (fromY * part).coerceIn(-maxY, maxY))
        }
        if (reduceMotion) return at(target)
        job = scope.launch {
            AnimationState(fromScale).animateTo(target, spring(damping, STIFFNESS, 0.001f)) { at(value) }
            at(target)
        }
    }

    /** One axis: glide, and if that runs past the edge of the picture, spring back to it. */
    private suspend fun settle(velocity: Float, get: () -> Float, set: (Float) -> Unit, max: Float) {
        var left = velocity
        if (get() in -max..max) {
            AnimationState(get(), velocity).animateDecay(exponentialDecay(frictionMultiplier = 1.2f)) {
                set(value.coerceIn(-max, max))
                left = this.velocity
                if (value !in -max..max) cancelAnimation()
            }
            if (get() > -max && get() < max) return
        }
        val edge = get().coerceIn(-max, max)
        AnimationState(get(), left).animateTo(edge, spring(AFTER_DRAG, STIFFNESS, 0.5f)) {
            set(rubberBand(value, -max, max))
        }
        set(edge)
    }

    private fun show(scale: Float, x: Float, y: Float) {
        this.scale = scale
        offsetX = x
        offsetY = y
    }

    private fun showOffset() {
        offsetX = rubberBand(rawX, -maxX(), maxX())
        offsetY = rubberBand(rawY, -maxY(), maxY())
    }

    private fun maxX(at: Float = scale) = ZoomMath.maxOffset(at, window.width, picture.width)
    private fun maxY(at: Float = scale) = ZoomMath.maxOffset(at, window.height, picture.height)

    private companion object {
        const val AFTER_DRAG = 0.85f
        const val STIFFNESS = 500f
    }
}

/**
 * All touch on the live view: tap to focus, pinch to magnify, drag to pan and double-tap to
 * reset while magnified. A tap focuses at once unless the preview is magnified, when it has to
 * wait to see whether a second one follows.
 *
 * [pictureIn] is the size of the unmagnified picture in a window of the given size. [onTap] gets a
 * position within the picture, 0..1.
 */
internal suspend fun PointerInputScope.liveViewGestures(
    zoom: PreviewZoom,
    pictureIn: (window: Size) -> Size,
    onTap: (at: Offset) -> Unit,
) {
    fun grab() = size.toSize().let { zoom.grab(it, pictureIn(it)) }
    val tracker = VelocityTracker()
    val slop = viewConfiguration.touchSlop
    val fastest = viewConfiguration.maximumFlingVelocity
    awaitEachGesture {
        val down = awaitFirstDown()
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
        val caught = zoom.isMoving
        if (caught) grab()
        var panning = false
        var pinching = false
        var strayed = false
        var tapped = false
        var velocity = Velocity.Zero
        try {
            while (true) {
                val event = awaitPointerEvent()
                val finger = event.changes.find { it.id == down.id }
                val fingers = event.changes.count { it.pressed }
                if (!pinching && !panning && fingers >= 2) {
                    pinching = true
                    grab()
                }
                if (pinching) {
                    if (fingers == 0) break
                    // Averages over fingers that are down now and were down before, so that one
                    // landing or lifting does not make the picture jump.
                    pinch(event.changes, zoom)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                    continue
                }
                if (finger == null) break
                tracker.addPointerInputChange(finger)
                if (!finger.pressed) {
                    if (panning) velocity = tracker.calculateVelocity(Velocity(fastest, fastest))
                    else tapped = !caught && !strayed && !finger.isConsumed
                    finger.consume()
                    break
                }
                if (panning) {
                    finger.positionChange().let { zoom.panBy(it.x, it.y) }
                    finger.consume()
                } else if (zoom.isMagnified || caught) {
                    val moved = finger.position - down.position
                    val distance = moved.getDistance()
                    if (distance > slop) {
                        panning = true
                        grab()
                        val past = moved * ((distance - slop) / distance)
                        zoom.panBy(past.x, past.y)
                        finger.consume()
                    }
                } else if ((finger.position - down.position).getDistance() > slop) {
                    // Not a tap, and there is nothing to pan. A second finger may still pinch.
                    strayed = true
                }
            }
        } finally {
            if (panning || pinching || caught) zoom.release(velocity)
        }
        if (!tapped) return@awaitEachGesture

        val at = down.position
        if (zoom.isMagnified) {
            val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
            if (second != null) {
                second.consume()
                zoom.reset()
                return@awaitEachGesture
            }
        }
        val window = size.toSize()
        val placement = PicturePlacement(window, pictureIn(window), zoom.scale, Offset(zoom.offsetX, zoom.offsetY))
        onTap(placement.toPicture(at))
    }
}

private fun PointerInputScope.pinch(
    changes: List<PointerInputChange>,
    zoom: PreviewZoom,
) {
    var count = 0
    var now = Offset.Zero
    var before = Offset.Zero
    for (i in changes.indices) {
        val change = changes[i]
        if (change.pressed && change.previousPressed) {
            count++
            now += change.position
            before += change.previousPosition
        }
    }
    if (count == 0) return
    now /= count.toFloat()
    before /= count.toFloat()
    if (count >= 2) {
        var spreadNow = 0f
        var spreadBefore = 0f
        for (i in changes.indices) {
            val change = changes[i]
            if (change.pressed && change.previousPressed) {
                spreadNow += (change.position - now).getDistance()
                spreadBefore += (change.previousPosition - before).getDistance()
            }
        }
        if (spreadBefore > 0f && spreadNow > 0f) {
            zoom.pinchBy(spreadNow / spreadBefore, before - Offset(size.width / 2f, size.height / 2f))
        }
    }
    zoom.panBy(now.x - before.x, now.y - before.y)
}
