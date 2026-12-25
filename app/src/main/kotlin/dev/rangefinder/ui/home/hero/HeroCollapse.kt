package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * How far the model has made room for the photos. It gives way to a scroll before the photos move, 1:1,
 * and comes back once they are at their top. Only read [offset] while placing or drawing.
 */
@Stable
internal class HeroCollapse(private var restored: Float? = null) {
    /** How far it can go. 0 if there is no room for a model at all. */
    var range by mutableIntStateOf(0)
        private set

    /** 0 with the model shown whole, [range] with it gone. */
    var offset by mutableFloatStateOf(0f)
        private set
    private var settling: Job? = null

    /** Only [close] and [open] move it: no finger does. */
    var locked = false

    val fraction get() = if (range == 0) 1f else offset / range

    /** So far gone that drawing it would be for nothing. */
    val isGone get() = fraction > 0.97f

    /** Called while measuring; keeps the model as far away as it was if the size of the screen changes. */
    fun updateRange(new: Int) {
        if (new == range) return
        val fraction = restored ?: if (range == 0) 0f else offset / range
        restored = null
        range = new
        offset = fraction * new
    }

    fun stop() {
        settling?.cancel()
        settling = null
    }

    /** Moves with a finger; up is negative. Returns how much of [delta] it took. */
    fun dragBy(delta: Float): Float {
        if (locked) return 0f
        stop()
        val before = offset
        offset = (before - delta).coerceIn(0f, range.toFloat())
        return before - offset
    }

    /** The finger is gone: goes on to the closer end, or the one it was thrown to. [velocity] up is negative. */
    fun settle(scope: CoroutineScope, velocity: Float, reduceMotion: Boolean) {
        if (locked) return
        stop()
        if (offset <= 0f || offset >= range) return
        val target = restingPlace(offset, range.toFloat(), velocity)
        if (reduceMotion) {
            offset = target
        } else {
            settling = scope.launch {
                animate(offset, target, -velocity, SETTLE) { now, _ -> offset = now.coerceIn(0f, range.toFloat()) }
            }
        }
    }

    /** Makes room for the photos without a finger. */
    fun close(scope: CoroutineScope, reduceMotion: Boolean) {
        stop()
        if (reduceMotion) offset = range.toFloat() else settling = scope.launch { animate(offset, range.toFloat(), 0f, SETTLE) { now, _ -> offset = now } }
    }

    /** Brings the model back without a finger. */
    fun open(scope: CoroutineScope, reduceMotion: Boolean) {
        stop()
        if (reduceMotion) offset = 0f else settling = scope.launch { animate(offset, 0f, 0f, SETTLE) { now, _ -> offset = now } }
    }

    /** How much of the page under the model is off screen, in pixels. */
    fun hiddenBelow(): Int = range - offset.toInt()

    fun connection(reduceMotion: () -> Boolean) = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0) Offset(0f, dragBy(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0) Offset(0f, dragBy(available.y)) else Offset.Zero

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            coroutineScope { settle(this, available.y, reduceMotion()) }
            return Velocity.Zero
        }
    }

    companion object {
        val Saver = Saver<HeroCollapse, Float>(save = { it.restored ?: it.fraction }, restore = { HeroCollapse(it) })

        /** Without bounce: it is a part of the page, which would show a gap. */
        private val SETTLE = spring<Float>(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)
    }
}

/** Where to go from [offset] within 0..[range] when let go at [velocity], in pixels per second, up being negative. */
internal fun restingPlace(offset: Float, range: Float, velocity: Float): Float = when {
    abs(velocity) > FLICK -> if (velocity < 0) range else 0f
    offset > range / 2 -> range
    else -> 0f
}

private const val FLICK = 400f

@Composable
internal fun rememberHeroCollapse(): HeroCollapse = rememberSaveable(saver = HeroCollapse.Saver) { HeroCollapse() }

@Composable
internal fun rememberCollapseConnection(collapse: HeroCollapse, reduceMotion: () -> Boolean): NestedScrollConnection =
    remember(collapse) { collapse.connection(reduceMotion) }
