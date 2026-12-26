package dev.rangefinder.ui.home.hero

import dev.rangefinder.ui.common.RosterCamera
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Who can bring on the model of another camera: see [HeroRenderer]. */
internal interface HeroCast {
    /** Whose model is there. */
    val shown: RosterCamera?

    /** Loads [camera] behind the one that is there. False if that does not work. */
    suspend fun prepare(camera: RosterCamera): Boolean

    /** What was prepared takes the place of what is there, and has been drawn when this returns. */
    suspend fun bringOn(): Boolean

    fun dropPrepared()
}

/**
 * Puts one camera in the place of another, without anybody seeing it happen.
 *
 * It is one movement, like on a turntable: the camera turns on from three-quarters until it is edge-on, a little further
 * away and fading, and the next one comes round on the other side, in the same direction, until it stands where the
 * first stood. All of that hangs on one value (`HeroMotion.passing`). Edge-on, cameras are at their narrowest and most alike, so
 * even at the end of the fade no outline jumps, and only one is ever drawn: no second view, and no crossfade of two
 * different cameras, which would look like a mistake in the model. It leaves with the spring of a turn and comes with the
 * slower one of a change of stage, so the exit is the quicker half.
 *
 * What takes time is done beforehand, while the camera only drifts: see [HeroRenderer.prepare].
 */
internal class HeroChanges(private val motion: HeroMotion, private val cast: HeroCast) {
    /** A change that is under way ends properly before the next begins. */
    private val one = Mutex()

    /** Shows [camera] from now on. If there is no way to, all stays as it is. */
    suspend fun to(camera: RosterCamera) = one.withLock {
        if (cast.shown != camera && cast.prepare(camera)) change()
    }

    /**
     * All [cameras] in turn, for ever, from the one that is there. None that somebody has just touched is taken from
     * under their finger: it stays until it was left alone for a while.
     */
    suspend fun cycle(cameras: List<RosterCamera>) = one.withLock {
        var left = cameras
        try {
            while (true) {
                delay(BEFORE_LOADING)
                val next = following(cast.shown, left) ?: break
                if (!cast.prepare(next)) {
                    left = left - next
                    continue
                }
                do {
                    val before = motion.touches
                    delay(STAY)
                } while (motion.touches != before || motion.isSpinning)
                change()
            }
        } finally {
            cast.dropPrepared()
        }
    }

    /** Given up half-way, the camera that is there by then turns back to where it stands. */
    private suspend fun change() {
        try {
            motion.leave()
            withContext(NonCancellable) { if (cast.bringOn()) motion.changeOver() }
        } finally {
            motion.arrive()
        }
    }

    private companion object {
        /** In milliseconds: until it has arrived, and has hardly begun to drift. Then nobody sees a frame that comes late. */
        const val BEFORE_LOADING = 1000L

        /** For how long it then stands there: with the way there and back about six seconds for each. */
        const val STAY = 4000L
    }
}

/** Whose turn it is after [shown]. Null if there is nobody else. */
internal fun following(shown: RosterCamera?, cameras: List<RosterCamera>): RosterCamera? =
    cameras.getOrNull((cameras.indexOf(shown) + 1) % cameras.size.coerceAtLeast(1)).takeIf { it != shown }
