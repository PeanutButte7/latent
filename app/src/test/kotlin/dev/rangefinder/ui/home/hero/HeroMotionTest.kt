package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.spring
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroMotionTest {
    private val clock = BroadcastFrameClock()
    private var now = 0L

    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withContext(clock) {
            block()
            coroutineContext.cancelChildren()
        }
    }

    private suspend fun frames(count: Int, each: () -> Unit = {}) = repeat(count) {
        yield()
        now += 16_666_667
        clock.sendFrame(now)
        yield()
        each()
    }

    private fun CoroutineScope.motion(stage: HeroStage, reduceMotion: Boolean = false) =
        HeroMotion(stage).also { it.attach(this, HeroSpecs(spring(1f, 200f), spring(1f, 800f), spring(1f, 3800f)), reduceMotion) }

    @Test
    fun `turns to the viewer without going past`() = run {
        val motion = motion(HeroStage.Away)
        motion.enter(HeroStage.Connected)
        var last = HeroStage.Away.yaw
        frames(90) {
            assertTrue(motion.pose.yaw >= last && motion.pose.yaw <= HeroStage.Connected.yaw + 0.01f)
            last = motion.pose.yaw
        }
        assertEquals(HeroStage.Connected.yaw, last, 0.1f)
        assertEquals(1f, motion.light, 0.01f)
    }

    @Test
    fun `follows the finger at once and stays where it was left`() = run {
        val motion = motion(HeroStage.Connected)
        motion.spinBy(100f, 0f)
        assertEquals(HeroStage.Connected.yaw + 100, motion.pose.yaw, 0f)
        motion.letGo(0f, 0f)
        frames(60)
        assertEquals(HeroStage.Connected.yaw + 100, motion.pose.yaw, 0f)
        assertTrue(motion.isDisplaced)
        motion.returnToRest()
        frames(120)
        assertFalse(motion.isDisplaced)
    }

    @Test
    fun `a throw runs on, and a finger stops it dead`() = run {
        val motion = motion(HeroStage.Connected)
        motion.spinBy(10f, 0f)
        motion.letGo(600f, 0f)
        frames(10)
        assertTrue(motion.isSpinning)
        val caught = motion.pose.yaw
        assertTrue(caught > HeroStage.Connected.yaw + 40)
        motion.catchSpin()
        frames(10)
        assertEquals(caught, motion.pose.yaw, 0f)
        assertFalse(motion.isSpinning)
    }

    @Test
    fun `a throw up or down ends within the limits`() = run {
        val motion = motion(HeroStage.Connected)
        motion.spinBy(0f, 10f)
        motion.letGo(0f, 1200f)
        frames(200) { assertTrue(motion.pose.pitch in PITCH_RANGE) }
        motion.spinBy(0f, 400f)
        assertTrue("gives a little", motion.pose.pitch > PITCH_RANGE.endInclusive)
        motion.letGo(0f, 0f)
        frames(200)
        assertEquals(PITCH_RANGE.endInclusive, motion.pose.pitch, 0.1f)
    }

    @Test
    fun `the link turns it back the short way, whatever anybody did`() = run {
        val motion = motion(HeroStage.Connected)
        motion.spinBy(710f, 20f)
        motion.letGo(0f, 0f)
        motion.enter(HeroStage.Nearby)
        frames(200)
        assertEquals(HeroStage.Nearby.yaw + 720, motion.pose.yaw, 0.1f)
        assertEquals(REST_PITCH, motion.pose.pitch, 0.1f)
    }

    @Test
    fun `connecting does not take it out of somebody's hand`() = run {
        val motion = motion(HeroStage.Connecting)
        motion.connecting(0.5f)
        frames(120)
        assertEquals(-35f, motion.pose.yaw, 0.1f)
        motion.spinBy(90f, 0f)
        motion.letGo(0f, 0f)
        motion.connecting(0.9f)
        frames(120)
        assertEquals(55f, motion.pose.yaw, 0.1f)
    }

    @Test
    fun `failing shakes its head and ends where it began`() = run {
        val motion = motion(HeroStage.Nearby)
        var left = 0f
        var right = 0f
        motion.refuse()
        frames(120) {
            left = minOf(left, motion.pose.yaw - HeroStage.Nearby.yaw)
            right = maxOf(right, motion.pose.yaw - HeroStage.Nearby.yaw)
        }
        assertTrue("$left $right", left < -2 && right in 4f..9f)
        assertEquals(HeroStage.Nearby.yaw, motion.pose.yaw, 0.1f)
    }

    @Test
    fun `without motion everything is simply there`() = run {
        val motion = motion(HeroStage.Away, reduceMotion = true)
        motion.enter(HeroStage.Connected)
        assertEquals(HeroStage.Connected.yaw, motion.pose.yaw, 0f)
        motion.refuse()
        motion.spinBy(50f, 0f)
        motion.letGo(900f, 0f)
        frames(5)
        assertEquals(HeroStage.Connected.yaw + 50, motion.pose.yaw, 0f)
    }

    @Test
    fun `at rest nothing changes, so nothing is drawn`() = run {
        val motion = motion(HeroStage.Away)
        motion.enter(HeroStage.Connected)
        frames(300)
        val before = motion.frame
        frames(30) { assertEquals(before, motion.frame) }
    }

    @Test
    fun `the photos push the model away before they scroll, and let it back last`() {
        val collapse = HeroCollapse().apply { updateRange(600) }
        val connection = collapse.connection { false }
        fun pre(y: Float) = connection.onPreScroll(Offset(0f, y), NestedScrollSource.UserInput).y
        fun post(y: Float) = connection.onPostScroll(Offset.Zero, Offset(0f, y), NestedScrollSource.UserInput).y
        assertEquals(-250f, pre(-250f), 0f)
        assertEquals("only what is left", -350f, pre(-400f), 0f)
        assertTrue(collapse.isGone)
        assertEquals("the photos come first", 0f, pre(100f), 0f)
        assertEquals(100f, post(100f), 0f)
        assertEquals(500f, collapse.offset, 0f)
        collapse.updateRange(300)
        assertEquals("as far away after a change of size", 250f, collapse.offset, 0.01f)
    }

    @Test
    fun `let go in between it goes to an end`() {
        assertEquals(0f, restingPlace(200f, 600f, 0f), 0f)
        assertEquals(600f, restingPlace(400f, 600f, 0f), 0f)
        assertEquals("thrown", 600f, restingPlace(50f, 600f, -900f), 0f)
        assertEquals("thrown back", 0f, restingPlace(590f, 600f, 900f), 0f)
    }

    @Test
    fun `there is a model on a phone, and none if it is held sideways`() {
        assertTrue(heroRoom(915.dp, 88.dp) in 240.dp..290.dp)
        assertEquals(0.dp, heroRoom(411.dp, 88.dp))
    }
}
