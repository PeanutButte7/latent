package dev.rangefinder.ui.home.hero

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt

/** Where a camera of the row stands: [x] to the right, [back] away from the viewer, and turned by [turn] degrees more than the one in the middle. */
internal data class RowPlace(val x: Float, val back: Float, val turn: Float)

/**
 * The shape of the row, in units of the model's world: a camera is about 1.3 wide and the viewer 5.4 away.
 *
 * The one in the middle stands where a single one does. The row curves away from it on both sides, so its neighbours are smaller only
 * because they are further off. On screen it moves evenly: a finger's way across it is the same everywhere between neighbours.
 */
internal object RowLayout {
    /** From one camera to the next on screen, as wide as this is in the middle. */
    const val STEP = 1.06f

    /** How much further off the neighbours are. That makes them 0.73 times as large. */
    private const val BACK = 2f

    /** The smaller, the sooner the row leaves the middle straight away from the viewer. */
    private const val CURVE = 0.35f

    /**
     * In degrees, towards the middle. 12 would be what a camera that far to the side needs to be seen from the same angle; the rest is
     * what makes it turn as it comes past.
     */
    private const val TURN = 16f

    /** Past the neighbours the row gets denser, and from [LAST] on it runs off into the dark. */
    private const val DENSER = 0.35f
    private const val LAST = 1.8f
    private const val RUNS_OFF = 12f

    /** From here a camera comes that was not loaded in time. */
    private const val ARRIVES_FROM = 9f

    /** Where the others go when the row is left: out to the sides, and back. */
    private const val LEAVES_OUT = 0.8f
    private const val LEAVES_BACK = 2f

    /** Of the largest camera with its shadow, across. */
    private const val HALF_CAMERA = 0.95f

    /** Whatever the width of the screen, cameras this far from the middle have gone dark. */
    const val FURTHEST = 2.6f

    private val level = cos(Math.toRadians(SetupStage.Intro.pitch.toDouble())).toFloat()

    /**
     * The one camera that stays when the others leave has a [spread] of 1 throughout.
     *
     * @param away how many cameras from the middle, to the right.
     * @param presence 0 for one that is not there yet, 1 for one that is.
     * @param spread 1 for the row as it stands, 0 once it has gone but for the one in front.
     */
    fun place(away: Float, presence: Float = 1f, spread: Float = 1f): RowPlace {
        val at = away + sign(away) * (1 - spread) * LEAVES_OUT
        val back = depth(at) + (1 - presence) * ARRIVES_FROM + (1 - spread) * LEAVES_BACK
        return RowPlace(STEP * along(at) / nearness(back), back, -TURN * along(at))
    }

    /** How many cameras from the middle none is to be seen any more, on a screen that shows [half] units to either side. */
    fun reach(half: Float): Float {
        var away = 1f
        while (away < FURTHEST && STEP * along(away) - HALF_CAMERA * nearness(depth(away)) < half) away += 0.05f
        return away.coerceAtMost(FURTHEST)
    }

    /** How large something looks that is [back] behind the middle. */
    private fun nearness(back: Float) = HeroFraming.DISTANCE / (HeroFraming.DISTANCE + back * level)

    private fun depth(away: Float): Float {
        fun curve(x: Float) = sqrt(1 + (x / CURVE) * (x / CURVE)) - 1
        val beyond = (abs(away) - LAST).coerceAtLeast(0f)
        return BACK * curve(away) / curve(1f) + RUNS_OFF * beyond * beyond
    }

    private fun along(away: Float): Float {
        val beyond = (abs(away) - 1).coerceAtLeast(0f)
        return if (beyond == 0f) away else sign(away) * (1 + (1 - exp(-DENSER * beyond)) / DENSER)
    }
}
