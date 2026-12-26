package dev.rangefinder.ui.home.hero

import dev.rangefinder.ui.common.RosterCamera
import kotlinx.coroutines.NonCancellable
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
 * What takes time is done beforehand, while the camera still stands there: see [HeroRenderer.prepare].
 */
internal class HeroChanges(private val motion: HeroMotion, private val cast: HeroCast) {
    /** A change that is under way ends properly before the next begins. */
    private val one = Mutex()

    /** Shows [camera] from now on. If there is no way to, all stays as it is. */
    suspend fun to(camera: RosterCamera) = one.withLock {
        if (cast.shown != camera && cast.prepare(camera)) change()
    }

    /** Returns once no change is under way. */
    suspend fun finish() = one.withLock {}

    /** Given up half-way, the camera that is there by then turns back to where it stands. */
    private suspend fun change() {
        try {
            motion.leave()
            withContext(NonCancellable) { if (cast.bringOn()) motion.changeOver() }
        } finally {
            motion.arrive()
        }
    }
}
