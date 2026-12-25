package dev.rangefinder.ui.remote

import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.rangefinder.ui.remote.DialMath.Settle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturePhysicsTest {
    @Test
    fun `rubber band only acts past the ends, and can be undone`() {
        assertEquals(3f, rubberBand(3f, 0f, 10f), 0f)
        assertEquals(-0.5f, rubberBand(-2f, 0f, 10f), 1e-6f)
        assertEquals(11f, rubberBand(14f, 0f, 10f), 1e-6f)
        for (raw in listOf(-7f, 0f, 4.2f, 10f, 23f)) {
            assertEquals(raw, unRubberBand(rubberBand(raw, 0f, 10f), 0f, 10f), 1e-4f)
        }
    }

    @Test
    fun `releasing without speed settles on the nearest option`() {
        assertEquals(2, DialMath.settleTarget(2.4f, 0f, 9))
        assertEquals(3, DialMath.settleTarget(2.6f, 0f, 9))
        assertEquals(0, DialMath.settleTarget(-0.8f, 0f, 9))
        assertEquals(9, DialMath.settleTarget(9.7f, 0f, 9))
        assertEquals(0, DialMath.settleTarget(0.3f, 0f, 0))
    }

    @Test
    fun `a flick carries on in its direction but never past the ends`() {
        assertEquals(6, DialMath.settleTarget(2f, 20f, 51))
        assertEquals(0, DialMath.settleTarget(2f, -20f, 51))
        assertEquals(51, DialMath.settleTarget(40f, 500f, 51))
    }

    @Test
    fun `settling picks the motion that fits`() {
        assertEquals(Settle.Spring, DialMath.settle(2.3f, 0f, 9))
        assertEquals(Settle.Fling, DialMath.settle(2.3f, 15f, 51))
        assertEquals(Settle.FlingToEnd, DialMath.settle(2.3f, -60f, 51))
        assertEquals(Settle.Spring, DialMath.settle(-0.4f, -60f, 51))
    }

    /** The maths repeats Compose's decay formula, so hold it to the real one. */
    @Test
    fun `projection agrees with the decay that is animated`() {
        val decay = exponentialDecay<Float>(DialMath.FRICTION, DialMath.STOP_VELOCITY)
        for (velocity in listOf(-40f, -3f, 0.1f, 8f, 25f)) {
            assertEquals(decay.calculateTargetValue(5f, velocity), DialMath.project(5f, velocity), 1e-2f)
        }
        for (target in listOf(0f, 3f, 9f, 40f)) {
            val velocity = DialMath.velocityToReach(5.3f, target)
            assertEquals(target, decay.calculateTargetValue(5.3f, velocity), 1e-2f)
        }
    }

    @Test
    fun `zoom keeps the pinched point still and maps taps back to the frame`() {
        // A point 100 px right of centre stays put while the scale doubles.
        val offset = ZoomMath.offsetAround(offset = 0f, focus = 100f, scaleChange = 2f)
        assertEquals(-100f, offset, 1e-4f)
        val window = Size(400f, 400f)
        val magnified = PicturePlacement(window, window, 2f, Offset(offset, 0f))
        assertEquals(0.75f, magnified.toPicture(Offset(300f, 200f)).x, 1e-4f)
        assertEquals(0.75f, PicturePlacement(window, window).toPicture(Offset(300f, 200f)).x, 1e-4f)
        assertEquals(200f, ZoomMath.maxOffset(2f, 400f), 0f)
        assertTrue(ZoomMath.maxOffset(0.9f, 400f) == 0f)
    }

    @Test
    fun `a cropped picture rests in the middle, and magnified can be moved up to its own edges`() {
        assertEquals(0f, ZoomMath.maxOffset(1f, window = 400f, picture = 1000f), 0f)
        assertEquals(0f, ZoomMath.maxOffset(0.9f, window = 400f, picture = 1000f), 0f)
        // 2000 px of picture behind 400 px of screen.
        assertEquals(800f, ZoomMath.maxOffset(2f, window = 400f, picture = 1000f), 0f)
        val limits = (100..200).map { ZoomMath.maxOffset(it / 100f, window = 400f, picture = 1000f) }
        assertEquals(limits.sorted(), limits)
    }
}
