package dev.rangefinder.ui.home.hero

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

class RowPhysicsTest {
    private val frame = 1 / 60.0

    /** Until it rests. Returns the seconds that took. */
    private fun RowPhysics.rest(frame: Double = this@RowPhysicsTest.frame, each: () -> Unit = {}): Double {
        var time = 0.0
        while (isMoving) {
            step(frame)
            time += frame
            each()
            assertTrue("$position, $velocity", position.isFinite() && velocity.isFinite())
            assertTrue("for ever", time < 5)
        }
        return time
    }

    private fun letGo(at: Double, speed: Double, calm: Boolean = false) = RowPhysics().apply {
        isCalm = calm
        grab()
        dragBy(at)
        release(speed)
    }

    @Test
    fun `left alone it stays, and let go on a camera without speed as well`() {
        val row = RowPhysics(3)
        assertFalse(row.isMoving)
        row.step(1.0)
        assertEquals(3.0, row.position, 0.0)
        row.grab()
        row.release(0.0)
        row.rest()
        assertEquals(3.0, row.position, 0.0)
        assertEquals(3, row.landing)
    }

    @Test
    fun `under a finger it goes exactly as far as the finger, and nowhere by itself`() {
        val row = RowPhysics()
        row.grab()
        row.dragBy(0.37)
        row.step(0.5)
        row.dragBy(-1.12)
        assertEquals(-0.75, row.position, 1e-12)
        assertTrue(row.isHeld)
    }

    @Test
    fun `let go slowly it goes to the closest camera, on either side`() {
        for ((at, camera) in listOf(0.3 to 0, 0.49 to 0, 0.6 to 1, -0.4 to 0, -0.7 to -1, 2.2 to 2)) {
            val row = letGo(at, 0.0)
            assertEquals(camera, row.landing)
            row.rest()
            assertEquals("from $at", camera.toDouble(), row.position, 0.0)
            assertEquals(0.0, row.velocity, 0.0)
        }
    }

    @Test
    fun `a short flick goes one on, a strong one past several, both ways`() {
        for (way in listOf(1, -1)) {
            assertEquals(way, letGo(0.2 * way, 4.0 * way).landing)
            val strong = letGo(0.2 * way, 18.0 * way)
            assertTrue("${strong.landing}", strong.landing * way in 4..7)
            assertTrue("no further than that", abs(letGo(0.0, 500.0 * way).landing) <= 7)
        }
    }

    @Test
    fun `it stops where it says from the start, however fast it is`() {
        for (tenth in -200..200 step 7) for (at in listOf(0.0, 0.13, 0.5, 0.86)) {
            val row = letGo(at, tenth / 10.0)
            val landing = row.landing
            row.rest { assertEquals("$at, $tenth", landing, row.landing) }
            assertEquals(landing.toDouble(), row.position, 0.0)
        }
    }

    @Test
    fun `it only ever slows down on its last way, and hardly passes the camera`() {
        for (speed in listOf(11.0, 13.0, 16.0, 20.0)) {
            val row = letGo(0.1, speed)
            var last = speed
            var furthest = 0.0
            val time = row.rest {
                if (row.velocity > 0) {
                    assertTrue("$speed: ${row.velocity} after $last", row.velocity <= last + 0.35)
                    last = row.velocity
                }
                furthest = maxOf(furthest, row.position)
            }
            assertTrue("$furthest", furthest - row.landing in 0.0..0.06)
            assertTrue("$speed: $time s", time in 0.5..1.8)
        }
    }

    @Test
    fun `caught in full spin it stands still there, and goes on from there`() {
        val row = letGo(0.0, 15.0)
        repeat(12) { row.step(frame) }
        val at = row.position
        assertTrue("$at", at > 1)
        row.grab()
        assertEquals(at, row.position, 0.0)
        assertEquals(0.0, row.velocity, 0.0)
        row.step(0.3)
        assertEquals(at, row.position, 0.0)
        row.release(0.0)
        row.step(frame)
        assertEquals("no jump", at, row.position, 0.05)
        row.rest()
        assertEquals(at.roundToInt().toDouble(), row.position, 0.0)
    }

    @Test
    fun `by itself it goes one on, starts softly and stops firmly`() {
        val row = RowPhysics(4)
        row.advance()
        assertEquals(5, row.landing)
        var arrived = 0.0
        var time = 0.0
        var furthest = 0.0
        row.step(frame)
        assertTrue("${row.position}", row.position - 4 < 0.01)
        row.rest {
            time += frame
            if (arrived == 0.0 && row.position > 4.97) arrived = time
            furthest = maxOf(furthest, row.position)
        }
        assertEquals(5.0, row.position, 0.0)
        assertTrue("there after $arrived s", arrived in 0.35..0.55)
        assertTrue("$furthest", furthest in 5.005..5.03)
        assertTrue("at rest after $time s", time < 0.9)
    }

    @Test
    fun `a finger takes over from the push, and the push leaves nothing behind`() {
        val row = RowPhysics()
        row.advance()
        repeat(15) { row.step(frame) }
        val at = row.position
        assertTrue("$at", at in 0.2..0.8)
        row.advance()
        assertEquals("one at a time", 1, row.landing)
        row.grab()
        row.dragBy(-0.6)
        assertEquals(at - 0.6, row.position, 1e-12)
        row.release(0.0)
        row.rest()
        assertEquals((at - 0.6).roundToInt().toDouble(), row.position, 0.0)
    }

    @Test
    fun `it can be sent to a camera from full spin`() {
        val row = letGo(0.0, 20.0)
        repeat(5) { row.step(frame) }
        row.settleOn(2)
        row.rest()
        assertEquals(2.0, row.position, 0.0)
    }

    @Test
    fun `calm it takes the closest and never passes it`() {
        for ((at, speed) in listOf(0.3 to 0.0, 0.3 to 20.0, 0.7 to -20.0, 0.45 to 3.0, -0.2 to 1.0)) {
            val row = letGo(at, speed, calm = true)
            val landing = row.landing.toDouble()
            val side = landing >= at
            row.rest { assertTrue("$at, $speed: ${row.position}", if (side) row.position <= landing + 1e-9 else row.position >= landing - 1e-9) }
            assertEquals(landing, row.position, 0.0)
        }
    }

    @Test
    fun `it says who has come past, once each`() {
        val row = letGo(0.0, 16.0)
        val passed = mutableListOf<Int>()
        row.rest { if (row.notch != passed.lastOrNull() && row.notch != 0) passed += row.notch }
        assertEquals((1..row.landing).toList(), passed)
        row.grab()
        repeat(20) { row.dragBy(if (it % 2 == 0) 0.04 else -0.04) }
        assertEquals("a hand that trembles", row.landing, row.notch)
    }

    @Test
    fun `odd frame times and odd fingers do no harm`() {
        val random = Random(7)
        val times = listOf(0.0, -1.0, Double.NaN, 1e-9, 0.001, 0.016, 0.05, 0.4, 30.0, Double.POSITIVE_INFINITY)
        val odd = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, 1e12, -3.0, 7.0)
        val row = RowPhysics()
        repeat(20_000) {
            when (random.nextInt(12)) {
                0 -> row.grab()
                1 -> row.dragBy(if (random.nextInt(4) == 0) Double.NaN else random.nextDouble(-1.0, 1.0))
                2 -> row.release(odd.random(random))
                3 -> row.advance()
                else -> row.step(times.random(random))
            }
            assertTrue("${row.position}, ${row.velocity}", row.position.isFinite() && abs(row.velocity) < 40)
        }
        row.grab()
        row.release(5.0)
        row.rest()
        assertEquals(row.landing.toDouble(), row.position, 0.0)
    }

    @Test
    fun `the frame rate makes no difference to where it stops, and hardly to how long it takes`() {
        for (speed in listOf(3.0, 9.0, 14.0, 20.0)) {
            val ends = listOf(30, 60, 90, 120).map { rate -> letGo(0.2, speed).let { row -> row.rest(1.0 / rate) to row.position } }
            assertEquals("$speed: $ends", 1, ends.map { it.second }.distinct().size)
            assertTrue("$speed: $ends", ends.maxOf { it.first } - ends.minOf { it.first } < 0.06)
        }
    }
}
