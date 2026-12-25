package dev.rangefinder.ui.remote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.rangefinder.camera.CameraOrientation
import org.junit.Assert.assertEquals
import org.junit.Test

class PicturePlacementTest {
    @Test
    fun `filling covers the screen and keeps the shape`() {
        // A landscape frame is as high as the screen, and mostly cropped.
        assertSize(Size(3600f, 2400f), coverSize(SCREEN, 1.5f))
        assertSize(Size(1600f, 2400f), coverSize(SCREEN, 1 / 1.5f))
        // One narrower than the screen is as wide as it.
        assertSize(Size(1080f, 4320f), coverSize(SCREEN, 0.25f))
    }

    @Test
    fun `the whole frame is exactly its own box`() {
        assertSize(Size(1080f, 720f), coverSize(Size(1080f, 720f), 1.5f))
        val whole = PicturePlacement(Size(1080f, 720f), coverSize(Size(1080f, 720f), 1.5f))
        assertOffset(Offset(270f, 540f), whole.toWindow(Offset(0.25f, 0.75f)))
        assertOffset(Offset(1f, 0f), whole.toPicture(Offset(1080f, 0f)))
    }

    @Test
    fun `filled, the edges of the screen are inside the picture`() {
        val filled = PicturePlacement(SCREEN, coverSize(SCREEN, 1.5f))
        assertOffset(Offset(0.5f, 0.5f), filled.toPicture(Offset(540f, 1200f)))
        // 1080 of 3600 px are in sight: 0.35 to 0.65.
        assertOffset(Offset(0.35f, 0f), filled.toPicture(Offset.Zero))
        assertOffset(Offset(0.65f, 1f), filled.toPicture(Offset(1080f, 2400f)))
        // The left third line is just outside.
        assertEquals(-60f, filled.toWindow(Offset(1 / 3f, 0.5f)).x, 1e-2f)
    }

    @Test
    fun `the focus ring lands where the finger was`() {
        val windows = listOf(SCREEN, Size(1080f, 720f), Size(800f, 1200f))
        val views = listOf(1f to Offset.Zero, 2.5f to Offset(-300f, 120f))
        for (window in windows) for (orientation in CameraOrientation.entries) for ((scale, offset) in views) {
            val placement = PicturePlacement(window, coverSize(window, orientation.shownRatio(1.5f)), scale, offset)
            for (tap in listOf(window.toPoint(0.5f, 0.5f), window.toPoint(0.3f, 0.6f), window.toPoint(0.7f, 0.4f))) {
                val focused = orientation.toSensor(placement.toPicture(tap))
                assertOffset(tap, placement.toWindow(orientation.toScreen(focused)))
            }
        }
    }

    @Test
    fun `a tap past the picture counts for its edge`() {
        val moved = PicturePlacement(Size(300f, 200f), Size(300f, 200f), 1f, Offset(30f, 0f))
        assertOffset(Offset(0f, 0.5f), moved.toPicture(Offset(10f, 100f)))
    }

    private fun Size.toPoint(x: Float, y: Float) = Offset(width * x, height * y)

    private fun assertSize(expected: Size, actual: Size) {
        assertEquals(expected.width, actual.width, 1e-2f)
        assertEquals(expected.height, actual.height, 1e-2f)
    }

    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 1e-2f)
        assertEquals(expected.y, actual.y, 1e-2f)
    }

    private companion object {
        val SCREEN = Size(1080f, 2400f)
    }
}
