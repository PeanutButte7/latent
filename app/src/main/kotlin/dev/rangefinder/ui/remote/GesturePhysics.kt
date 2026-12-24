package dev.rangefinder.ui.remote

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** How far past an edge an element moves for each unit of drag. */
internal const val RUBBER_BAND = 0.25f

/** [raw] where it is inside [min]..[max]; beyond that, only a fraction of the excess. */
internal fun rubberBand(raw: Float, min: Float, max: Float): Float = when {
    raw < min -> min + (raw - min) * RUBBER_BAND
    raw > max -> max + (raw - max) * RUBBER_BAND
    else -> raw
}

/** Inverse of [rubberBand], so a finger can pick up an overstretched element without a jump. */
internal fun unRubberBand(shown: Float, min: Float, max: Float): Float = when {
    shown < min -> min + (shown - min) / RUBBER_BAND
    shown > max -> max + (shown - max) / RUBBER_BAND
    else -> shown
}

/**
 * Snapping maths of the settings dial. Positions are in options, not pixels: 2.5 is halfway
 * between the third and fourth option. Velocities are in options per second.
 */
internal object DialMath {
    /** Decay rate of a fling. Matches Compose's `exponentialDecay` with [FRICTION] as multiplier. */
    const val FRICTION = 1.2f
    const val STOP_VELOCITY = 0.3f
    private const val DECAY_RATE = 4.2f * FRICTION

    fun nearest(position: Float, lastIndex: Int): Int = position.roundToInt().coerceIn(0, lastIndex)

    /** Where a fling would stop if there were no options to snap to and no ends. */
    fun project(position: Float, velocity: Float): Float =
        if (abs(velocity) <= STOP_VELOCITY) position
        else position + (velocity - velocity.sign * STOP_VELOCITY) / DECAY_RATE

    /** The option a release at [position] with [velocity] settles on. */
    fun settleTarget(position: Float, velocity: Float, lastIndex: Int): Int =
        nearest(project(position, velocity), lastIndex)

    /** The fling velocity that stops exactly at [target]; differs little from the finger's own. */
    fun velocityToReach(position: Float, target: Float): Float {
        val distance = target - position
        return distance * DECAY_RATE + distance.sign * STOP_VELOCITY
    }

    fun settle(position: Float, velocity: Float, lastIndex: Int): Settle {
        val projected = project(position, velocity)
        val target = nearest(projected, lastIndex)
        val inside = position in 0f..lastIndex.toFloat()
        return when {
            inside && projected !in 0f..lastIndex.toFloat() && abs(target - position) >= 1f ->
                Settle.FlingToEnd
            inside && abs(target - position) >= 1f -> Settle.Fling
            else -> Settle.Spring
        }
    }

    enum class Settle {
        /** Short move: a spring seeded with the finger's velocity. */
        Spring,

        /** Long move: a decay tuned to stop on the target. */
        Fling,

        /** The fling outruns the ruler: decay up to the end, then spring back onto it. */
        FlingToEnd,
    }
}

/** Limits of the magnified preview. */
internal object ZoomMath {
    const val MAX_SCALE = 6f

    /** How far the preview can move from the centre, along one side of length [side]. */
    fun maxOffset(scale: Float, side: Float): Float = ((scale - 1f) * side / 2f).coerceAtLeast(0f)

    /** New offset that keeps the picture under a pinch still. [focus] is measured from the centre. */
    fun offsetAround(offset: Float, focus: Float, scaleChange: Float): Float =
        focus - (focus - offset) * scaleChange

    /** Position in the unmagnified frame, 0..1, of a tap at [at] along a side of length [side]. */
    fun toFrame(at: Float, side: Float, scale: Float, offset: Float): Float =
        (((at - side / 2f - offset) / scale + side / 2f) / side).coerceIn(0f, 1f)
}
