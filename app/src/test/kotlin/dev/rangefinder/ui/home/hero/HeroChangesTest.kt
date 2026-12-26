package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.spring
import androidx.compose.runtime.MonotonicFrameClock
import dev.rangefinder.ui.common.RosterCamera
import dev.rangefinder.ui.common.RosterCamera.X100V
import dev.rangefinder.ui.common.RosterCamera.X100VI
import dev.rangefinder.ui.common.RosterCamera.XT5
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeroChangesTest {
    private class FakeCast(override var shown: RosterCamera?, private val motion: HeroMotion, private val broken: Set<RosterCamera> = emptySet()) : HeroCast {
        val seen = mutableListOf(shown)
        var prepared: RosterCamera? = null

        override suspend fun prepare(camera: RosterCamera): Boolean {
            delay(300)
            if (camera in broken) return false
            prepared = camera
            return true
        }

        override suspend fun bringOn(): Boolean {
            assertEquals("nobody sees it", 0f, motion.presence, 0f)
            shown = checkNotNull(prepared)
            prepared = null
            seen += shown
            delay(50)
            assertEquals("nor while it is drawn", 0f, motion.presence, 0f)
            return true
        }

        override fun dropPrepared() {
            prepared = null
        }
    }

    /** Frames that take the virtual time they stand for. */
    private fun run(block: suspend CoroutineScope.(TestScope) -> Unit) = runTest {
        val test = this
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(16)
                return onFrame(test.currentTime * 1_000_000)
            }
        }
        withContext(clock) { block(test) }
    }

    private fun CoroutineScope.motion(reduceMotion: Boolean = false) = HeroMotion(SetupStage.Intro).also {
        // Those of the theme.
        it.attach(this, HeroSpecs(spring(1f, 200f), spring(1f, 50f), spring(1f, 800f), spring(1f, 3800f)), reduceMotion)
    }

    @Test
    fun `all of them come by in order, for ever, and never more than one waits`() = run { test ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val cycle = launch { HeroChanges(motion, cast).cycle(listOf(X100V, X100VI, XT5)) }
        test.advanceTimeBy(45_000)
        assertEquals(listOf(X100V, X100VI, XT5, X100V, X100VI, XT5, X100V), cast.seen.take(7))
        assertTrue("${cast.seen.size} in 45 s", cast.seen.size in 7..10)
        cycle.cancelAndJoin()
        assertNull("nothing is left behind", cast.prepared)
    }

    @Test
    fun `it turns the same way all the time, and stands where it stood`() = run { test ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val change = launch { HeroChanges(motion, cast).to(XT5) }
        var last = motion.pose.yaw
        var jumps = 0
        while (change.isActive || motion.pose.yaw != SetupStage.Intro.yaw) {
            delay(16)
            val now = motion.pose.yaw
            if (now > last + 0.01f) {
                jumps++
                assertEquals("round to the other side unseen", 0f, motion.presence, 0.05f)
            }
            last = now
            assertTrue("for ever", test.currentTime < 5_000)
        }
        assertEquals(1, jumps)
        assertEquals(SetupStage.Intro.size, motion.pose.zoom, 0f)
        assertEquals(1f, motion.presence, 0f)
    }

    @Test
    fun `given up half-way the camera comes back`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val change = launch { HeroChanges(motion, cast).to(XT5) }
        delay(450)
        assertTrue("${motion.presence}", motion.presence < 1f)
        change.cancelAndJoin()
        delay(3_000)
        assertEquals(X100V, cast.shown)
        assertEquals(1f, motion.presence, 0f)
        assertEquals(SetupStage.Intro.yaw, motion.pose.yaw, 0.01f)
    }

    @Test
    fun `a pick in the middle of a change comes right after it`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val changes = HeroChanges(motion, cast)
        val cycle = launch { changes.cycle(listOf(X100V, X100VI)) }
        while (cast.shown == X100V) delay(5)
        cycle.cancel()
        launch { changes.to(XT5) }.join()
        delay(3_000)
        assertEquals(listOf(X100V, X100VI, XT5), cast.seen)
        assertEquals(1f, motion.presence, 0f)
    }

    @Test
    fun `it stays while somebody turns it, and the next stands as ever`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val cycle = launch { HeroChanges(motion, cast).cycle(listOf(X100V, XT5)) }
        repeat(20) {
            delay(1_000)
            motion.catchSpin()
            motion.spinBy(20f, 0f)
            motion.letGo(0f, 0f)
        }
        assertEquals(X100V, cast.shown)
        delay(11_000)
        assertEquals(XT5, cast.shown)
        cycle.cancelAndJoin()
        delay(2_000)
        assertEquals(SetupStage.Intro.yaw, motion.pose.yaw, 0.01f)
    }

    @Test
    fun `a file that does not load is left out, and alone there is no change`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion, broken = setOf(X100VI))
        launch { HeroChanges(motion, cast).cycle(listOf(X100V, X100VI)) }.join()
        launch { HeroChanges(motion, cast).cycle(listOf(X100V)) }.join()
        launch { HeroChanges(motion, cast).to(X100VI) }.join()
        assertEquals(listOf<RosterCamera?>(X100V), cast.seen)
        assertEquals(1f, motion.presence, 0f)
        assertEquals(X100V, following(null, listOf(X100V, XT5)))
        assertEquals(X100V, following(XT5, listOf(X100V, XT5)))
        assertNull(following(XT5, emptyList()))
    }

    @Test
    fun `without motion it only fades`() = run { _ ->
        val motion = motion(reduceMotion = true)
        val cast = FakeCast(X100V, motion)
        val change = launch { HeroChanges(motion, cast).to(XT5) }
        while (change.isActive) {
            assertEquals(SetupStage.Intro.yaw, motion.pose.yaw, 0f)
            delay(16)
        }
        delay(2_000)
        assertEquals(XT5, cast.shown)
        assertEquals(1f, motion.presence, 0f)
    }

    @Test
    fun `cameras keep their size to each other on the first page only`() = run { _ ->
        val motion = motion()
        motion.standAt(1.2f)
        assertEquals(SetupStage.Intro.size * 1.2f, motion.pose.zoom, 1e-4f)
        assertTrue(motion.isSettled)
        motion.standAt(1.6f)
        assertEquals("not larger than its space", 1f, motion.pose.zoom, 0f)
        motion.enter(SetupStage.Prepare)
        delay(3_000)
        assertEquals(SetupStage.Prepare.size, motion.pose.zoom, 0.01f)
        motion.enter(SetupStage.Intro)
        delay(3_000)
        assertEquals(1f, motion.pose.zoom, 0.01f)
    }
}
