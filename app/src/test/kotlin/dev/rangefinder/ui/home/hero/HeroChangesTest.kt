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
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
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
    fun `a pick in the middle of a change comes right after it, and whoever waits for the end gets it`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion)
        val changes = HeroChanges(motion, cast)
        val first = launch { changes.to(X100VI) }
        while (cast.shown == X100V) delay(5)
        first.cancel()
        changes.finish()
        assertTrue(first.isCompleted)
        launch { changes.to(XT5) }.join()
        delay(3_000)
        assertEquals(listOf(X100V, X100VI, XT5), cast.seen)
        assertEquals(1f, motion.presence, 0f)
    }

    @Test
    fun `a file that does not load changes nothing`() = run { _ ->
        val motion = motion()
        val cast = FakeCast(X100V, motion, broken = setOf(X100VI))
        launch { HeroChanges(motion, cast).to(X100VI) }.join()
        assertEquals(listOf<RosterCamera?>(X100V), cast.seen)
        assertEquals(1f, motion.presence, 0f)
    }
}
