package dev.rangefinder.ui.home

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SheenTest {
    private val clock = BroadcastFrameClock()
    private val sheen = Sheen()

    private fun TestScope.start(): Job = backgroundScope.launch(clock) { sheen.run() }.also { settle() }

    private fun TestScope.settle() {
        Snapshot.sendApplyNotifications()
        runCurrent()
    }

    /** One frame each 16 ms of the test's time. Returns in how many of them somebody waited for it. */
    private suspend fun TestScope.frames(count: Int, each: () -> Unit = {}): Int = (1..count).count {
        delay(16)
        settle()
        val wanted = clock.hasAwaiters
        clock.sendFrame(testScheduler.currentTime * 1_000_000)
        settle()
        each()
        wanted
    }

    @Test
    fun `asks for no frame until a cell waits, and none after the last one`() = runTest {
        start()
        assertEquals(0, frames(10))
        sheen.count(1)
        sheen.count(1)
        settle()
        assertEquals(10, frames(10))
        assertTrue(sheen.progress > 0f)
        sheen.count(-1)
        settle()
        assertEquals("one still waits", 10, frames(10))
        sheen.count(-1)
        settle()
        assertFalse(sheen.isWanted)
        assertEquals(0, frames(10))
        assertEquals(0f, sheen.progress, 0f)
    }

    @Test
    fun `sweeps, pauses without frames, and sweeps again`() = runTest {
        start()
        sheen.count(1)
        settle()
        var highest = 0f
        // Two seconds: a sweep of 1.4 and a pause of 0.6.
        val awake = frames(125) { highest = maxOf(highest, sheen.progress) }
        assertEquals(1f, highest, 0f)
        assertTrue("$awake frames", awake in 86..95)
        frames(20)
        assertTrue(sheen.progress in 0.1f..0.4f)
    }

    @Test
    fun `is off the screen at both ends of a sweep`() {
        val (width, height, band) = listOf(1080f, 2400f, 440f)
        val slope = sheenStart(1f, 0f, 1f, 0f)
        assertTrue("before the first corner", sheenStart(0f, width, height, band) + band <= 0f)
        assertEquals("past the last corner", width + height * slope, sheenStart(1f, width, height, band), 0.5f)
    }

    @Test
    fun `stands out alike from dark and light, and never much`() {
        val white = Color(0xFFFEF7FF)
        fun step(placeholder: Color): Float = sheenAlpha(placeholder, white) * (white.green - placeholder.green)
        assertEquals(step(Color(0xFF202020)), step(Color(0xFF909090)), 0.01f)
        assertTrue(step(Color(0xFFE6E0E9)) in 0.04f..0.1f)
        assertEquals(0f, sheenAlpha(Color.White, white), 0f)
    }
}
