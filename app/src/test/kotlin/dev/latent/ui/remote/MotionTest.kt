package dev.latent.ui.remote

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The moving parts of the dial and the magnifier, on a virtual 60 Hz clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class MotionTest {
    private fun TestScope.animating(): CoroutineScope = backgroundScope + object : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(16)
            return onFrame(currentTime * 1_000_000)
        }
    }

    private val settled = mutableListOf<Int>()
    private var ticks = 0

    private fun TestScope.dial(last: Int = 20, start: Int = 5) = DialMotion(animating(), last, start).apply {
        onSettle = { settled += it }
        onTick = { ticks++ }
    }

    @Test
    fun `dragging tracks the finger, ticks per option and sends nothing`() = runTest {
        val dial = dial()
        dial.grab()
        repeat(10) { dial.dragBy(0.25f) }
        assertEquals(7.5f, dial.position, 1e-4f)
        assertTrue(ticks in 2..3)
        advanceTimeBy(2_000)
        assertEquals(emptyList<Int>(), settled)
        dial.release(0f)
        advanceTimeBy(2_000)
        assertEquals(1, settled.size)
        assertEquals(settled.single().toFloat(), dial.position, 0f)
    }

    @Test
    fun `a fling settles once, within about a second, on a whole option`() = runTest {
        val dial = dial(last = 50)
        dial.grab()
        dial.release(30f)
        advanceTimeBy(1_100)
        assertEquals(listOf(11), settled)
        assertEquals(11f, dial.position, 0f)
        assertEquals(6, ticks)
    }

    @Test
    fun `flinging off the end lands on the last option`() = runTest {
        val dial = dial()
        dial.grab()
        dial.release(200f)
        var furthest = 0f
        repeat(100) {
            advanceTimeBy(16)
            furthest = maxOf(furthest, dial.position)
        }
        assertEquals(listOf(20), settled)
        assertTrue("overshot to $furthest", furthest > 20f && furthest <= 20.5f)
    }

    @Test
    fun `a finger catches a moving dial without a jump and cancels its choice`() = runTest {
        val dial = dial(last = 50)
        dial.grab()
        dial.release(30f)
        advanceTimeBy(100)
        assertTrue(dial.isMoving)
        val caught = dial.position
        dial.grab()
        dial.dragBy(0f)
        assertEquals(caught, dial.position, 1e-4f)
        advanceTimeBy(2_000)
        assertEquals(caught, dial.position, 1e-4f)
        assertEquals(emptyList<Int>(), settled)
    }

    @Test
    fun `past the end it moves a quarter as far, and can be caught there`() = runTest {
        val dial = dial(start = 0)
        dial.grab()
        dial.dragBy(-2f)
        assertEquals(-0.5f, dial.position, 1e-4f)
        dial.release(0f)
        dial.grab()
        dial.dragBy(1f)
        assertEquals(-0.25f, dial.position, 1e-4f)
    }

    @Test
    fun `it follows the camera silently, but not from under a finger`() = runTest {
        val dial = dial()
        dial.follow(9)
        advanceTimeBy(1_000)
        assertEquals(9f, dial.position, 0f)
        dial.grab()
        dial.follow(2)
        advanceTimeBy(1_000)
        assertEquals(9f, dial.position, 0f)
        assertEquals(0, ticks)
        assertEquals(emptyList<Int>(), settled)
    }

    @Test
    fun `closing mid-fling keeps the choice, once`() = runTest {
        val dial = dial(last = 50)
        dial.grab()
        dial.release(30f)
        advanceTimeBy(50)
        dial.finish()
        dial.finish()
        advanceTimeBy(2_000)
        assertEquals(listOf(11), settled)
    }

    @Test
    fun `with animations removed it goes straight to the nearest option`() = runTest {
        val dial = dial().apply { reduceMotion = true }
        dial.grab()
        dial.dragBy(1.2f)
        dial.release(30f)
        advanceTimeBy(1)
        assertEquals(6f, dial.position, 0f)
        assertEquals(listOf(6), settled)
    }

    @Test
    fun `magnifier stays inside the picture and resets fully`() = runTest {
        val zoom = PreviewZoom(animating())
        zoom.grab(FRAME, FRAME)
        zoom.pinchBy(3f, Offset(200f, 0f))
        zoom.release(Velocity.Zero)
        advanceTimeBy(1_000)
        assertEquals(3f, zoom.scale, 0f)
        assertEquals(-400f, zoom.offsetX, 1f)

        zoom.grab(FRAME, FRAME)
        zoom.panBy(-300f, 0f)
        zoom.release(Velocity(-5_000f, 0f))
        advanceTimeBy(2_000)
        assertEquals(-900f, zoom.offsetX, 1f)

        zoom.reset()
        advanceTimeBy(1_000)
        assertEquals(1f, zoom.scale, 0f)
        assertEquals(0f, zoom.offsetX, 0f)
        assertFalse(zoom.isMagnified)
    }

    @Test
    fun `over-pinching springs back to the limits`() = runTest {
        val zoom = PreviewZoom(animating())
        zoom.grab(FRAME, FRAME)
        zoom.pinchBy(0.5f, Offset(100f, 50f))
        assertEquals(0.875f, zoom.scale, 1e-4f)
        zoom.release(Velocity.Zero)
        advanceTimeBy(1_000)
        assertEquals(1f, zoom.scale, 0f)
        assertEquals(0f, zoom.offsetX, 0f)

        zoom.grab(FRAME, FRAME)
        zoom.pinchBy(10f, Offset.Zero)
        zoom.release(Velocity.Zero)
        advanceTimeBy(1_000)
        assertEquals(ZoomMath.MAX_SCALE, zoom.scale, 0f)
    }

    @Test
    fun `a cropped picture goes back to its middle`() = runTest {
        val zoom = PreviewZoom(animating())
        zoom.grab(Size(400f, 900f), Size(1350f, 900f))
        zoom.pinchBy(2f, Offset.Zero)
        zoom.panBy(-2_000f, 0f)
        zoom.release(Velocity.Zero)
        advanceTimeBy(2_000)
        // 2700 px of picture behind 400: its right edge is at the screen's.
        assertEquals(-1150f, zoom.offsetX, 1f)

        zoom.reset()
        advanceTimeBy(1_000)
        assertEquals(1f, zoom.scale, 0f)
        assertEquals(0f, zoom.offsetX, 0f)
    }

    @Test
    fun `icons turn the short way and hold still near the diagonals`() {
        assertEquals(0, uprightAngle(0, 50))
        assertEquals(-90, uprightAngle(0, 80))
        assertEquals(90, uprightAngle(0, 270))
        assertEquals(0, uprightAngle(-90, 355))
        assertEquals(-180, uprightAngle(-90, 175))
        assertEquals(-270, uprightAngle(-180, 270))
        assertEquals(-360, uprightAngle(-270, 2))
    }

    private companion object {
        val FRAME = Size(900f, 600f)
    }
}
