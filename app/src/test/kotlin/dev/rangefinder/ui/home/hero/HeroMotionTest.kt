package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.spring
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.unit.dp
import dev.rangefinder.ui.home.heroHeight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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

    private fun CoroutineScope.motion(stage: HeroStand, reduceMotion: Boolean = false) =
        HeroMotion(stage).also { it.attach(this, HeroSpecs(spring(1f, 200f), spring(1f, 50f), spring(1f, 800f), spring(1f, 3800f)), reduceMotion) }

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
        assertEquals(HeroStage.Nearby.pitch, motion.pose.pitch, 0.1f)
        assertEquals(HeroStage.Nearby.size, motion.pose.zoom, 0.01f)
    }

    @Test
    fun `connecting does not take it out of somebody's hand`() = run {
        val motion = motion(HeroStage.Connecting)
        motion.connecting(0.5f)
        frames(120)
        val turned = motion.pose
        assertTrue("$turned", turned.yaw in HeroStage.Nearby.yaw + 5..HeroStage.Connected.yaw - 5)
        assertTrue("$turned", turned.pitch in HeroStage.Connected.pitch + 2..HeroStage.Nearby.pitch - 2)
        motion.spinBy(90f, 0f)
        motion.letGo(0f, 0f)
        motion.connecting(0.9f)
        frames(120)
        assertEquals(turned.yaw + 90, motion.pose.yaw, 0.1f)
        assertTrue("it still comes closer", motion.pose.zoom > turned.zoom + 0.02f)
        assertTrue("but not all the way", motion.pose.zoom < HeroStage.Connected.size - 0.02f)
    }

    @Test
    fun `the lens opens once it has come round, and closes when the connection goes`() = run {
        val motion = motion(HeroStage.Connecting)
        assertEquals(0f, motion.frame.opening, 0f)
        motion.enter(HeroStage.Connected)
        frames(5)
        assertEquals("not yet", 0f, motion.frame.opening, 0f)
        delay(300)
        frames(90)
        assertEquals(1f, motion.frame.opening, 0.01f)
        delay(300)
        frames(2)
        assertTrue("a glint on the glass", motion.frame.glint > 0.5f)
        motion.enter(HeroStage.Nearby)
        frames(90)
        assertEquals(0f, motion.frame.opening, 0.01f)
    }

    @Test
    fun `a connection that is gone at once does not open the lens afterwards`() = run {
        val motion = motion(HeroStage.Connecting)
        motion.enter(HeroStage.Connected)
        frames(2)
        motion.enter(HeroStage.Nearby)
        delay(300)
        frames(30)
        assertEquals(0f, motion.frame.opening, 0.001f)
    }

    @Test
    fun `a tap on its way does not stop it, and does not wait for a second one`() = run {
        val motion = motion(HeroStage.Away)
        motion.enter(HeroStage.Connected)
        frames(10)
        assertFalse(motion.isSpinning)
        assertFalse(motion.isDisplaced)
        motion.catchSpin()
        frames(120)
        assertEquals(HeroStage.Connected.yaw, motion.pose.yaw, 0.1f)
    }

    @Test
    fun `fingers bring it closer from wherever it stands`() = run {
        val motion = motion(HeroStage.Away)
        motion.zoomBy(1.5f)
        motion.endZoom()
        assertEquals(HeroStage.Away.size * 1.5f, motion.pose.zoom, 0.01f)
        motion.returnToRest()
        frames(120)
        assertEquals(HeroStage.Away.size, motion.pose.zoom, 0.01f)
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
        assertEquals(HeroPose(HeroStage.Connected.yaw, HeroStage.Connected.pitch, HeroStage.Connected.size), motion.pose)
        assertEquals(1f, motion.frame.opening, 0f)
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
        delay(300)
        frames(60)
        delay(300)
        frames(300)
        val before = motion.frame
        frames(30) { assertEquals(before, motion.frame) }
    }

    @Test
    fun `the lamp pulses only while connecting, and is still without motion`() = run {
        val motion = motion(HeroStage.Connecting)
        motion.pulse(true)
        var lowest = 1f
        var highest = 0f
        frames(150) {
            lowest = minOf(lowest, motion.frame.lampLevel)
            highest = maxOf(highest, motion.frame.lampLevel)
        }
        assertTrue("$lowest $highest", lowest < 0.2f && highest > 0.9f)
        motion.pulse(false)
        frames(60)
        assertEquals(1f, motion.frame.lampLevel, 0.01f)
        val still = motion(HeroStage.Connecting, reduceMotion = true)
        still.pulse(true)
        frames(5)
        val level = still.frame.lampLevel
        frames(30) { assertEquals(level, still.frame.lampLevel, 0f) }
    }

    @Test
    fun `there is a model on a phone, and none if it is held sideways`() {
        assertTrue(heroHeight(915.dp) in 300.dp..320.dp)
        assertEquals(200.dp, heroHeight(500.dp))
        assertEquals(420.dp, heroHeight(1400.dp))
        assertEquals(0.dp, heroHeight(411.dp))
    }

    @Test
    fun `goes through the steps of pairing and back the short way`() = run {
        val motion = motion(SetupStage.Intro)
        val way = SetupStage.entries + SetupStage.entries.reversed()
        for (stage in way) {
            val before = motion.pose.yaw
            motion.enter(stage)
            frames(200) { assertTrue("$stage from $before by ${motion.pose}", abs(motion.pose.yaw - before) <= 180.5f) }
            delay(260)
            frames(200)
            delay(210)
            frames(200)
            assertTrue("$stage: ${motion.pose}", motion.isSettled)
        }
    }

    @Test
    fun `drifts by itself, until a finger takes it from where it is`() = run {
        val motion = motion(SetupStage.Intro)
        motion.drift(true)
        var last = motion.pose.yaw
        frames(300) {
            assertTrue("slowly", abs(motion.pose.yaw - last) < 0.1f)
            last = motion.pose.yaw
        }
        assertTrue("$last", last > SetupStage.Intro.yaw + 3)
        motion.spinBy(0f, 0f)
        assertEquals("without a jump", last, motion.pose.yaw, 0.01f)
        frames(60)
        assertEquals(last, motion.pose.yaw, 0.01f)
        motion.letGo(0f, 0f)
        motion.returnToRest()
        frames(400)
        assertTrue("again", motion.pose.yaw > SetupStage.Intro.yaw + 1)
        motion.enter(SetupStage.Prepare)
        motion.drift(false)
        frames(300)
        assertEquals(SetupStage.Prepare.yaw, motion.pose.yaw, 0.1f)
    }

    @Test
    fun `without motion it does not drift, and is in the next pose at once`() = run {
        val motion = motion(SetupStage.Intro, reduceMotion = true)
        motion.drift(true)
        frames(100)
        assertEquals(SetupStage.Intro.yaw, motion.pose.yaw, 0f)
        motion.enter(SetupStage.Prepare)
        assertEquals(HeroPose(-164f, SetupStage.Prepare.pitch, SetupStage.Prepare.size), motion.pose.copy(yaw = nearestTurn(-164f, motion.pose.yaw)))
    }

    @Test
    fun `is not settled while on its way or turned by hand`() = run {
        val motion = motion(SetupStage.Paired)
        assertTrue(motion.isSettled)
        motion.spinBy(30f, 0f)
        motion.letGo(0f, 0f)
        frames(30)
        assertFalse(motion.isSettled)
        motion.returnToRest()
        frames(200)
        assertTrue(motion.isSettled)
        motion.enter(SetupStage.Blocked)
        frames(5)
        assertFalse(motion.isSettled)
    }
}
