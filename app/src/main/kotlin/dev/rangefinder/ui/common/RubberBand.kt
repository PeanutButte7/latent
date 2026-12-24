package dev.rangefinder.ui.common

import kotlin.math.pow

/** How much of a drag still moves things once they are past their limit. */
private const val GIVE = 0.25f

/**
 * Moves [position] by [delta], at a quarter of the speed outside [min]..[max]. Depends on nothing
 * but the current position, so a drag can take over from anywhere without a jump.
 */
fun rubberBandDrag(position: Float, delta: Float, min: Float, max: Float): Float {
    val finger = when {
        position > max -> max + (position - max) / GIVE
        position < min -> min + (position - min) / GIVE
        else -> position
    } + delta
    return when {
        finger > max -> max + (finger - max) * GIVE
        finger < min -> min + (finger - min) * GIVE
        else -> finger
    }
}

/** The same for a [scale] multiplied by [zoom]. */
fun rubberBandZoom(scale: Float, zoom: Float, min: Float, max: Float): Float {
    val fingers = when {
        scale > max -> max * (scale / max).pow(1 / GIVE)
        scale < min -> min * (scale / min).pow(1 / GIVE)
        else -> scale
    } * zoom
    return when {
        fingers > max -> max * (fingers / max).pow(GIVE)
        fingers < min -> min * (fingers / min).pow(GIVE)
        else -> fingers
    }
}
