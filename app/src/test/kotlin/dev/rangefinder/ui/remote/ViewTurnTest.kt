package dev.rangefinder.ui.remote

import androidx.compose.ui.geometry.Offset
import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.CameraOrientation.Landscape
import dev.rangefinder.camera.CameraOrientation.TurnedLeft
import dev.rangefinder.camera.CameraOrientation.TurnedRight
import dev.rangefinder.settings.LiveViewTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class ViewTurnTest {
    @Test
    fun `points are where turning the picture puts them`() {
        // On a 3:2 sensor, the way the picture is drawn: turned clockwise around its centre.
        val width = 3f
        val height = 2f
        for (orientation in CameraOrientation.entries) {
            val angle = Math.toRadians(orientation.degrees.toDouble())
            for (point in POINTS) {
                val x = (point.x - 0.5) * width
                val y = (point.y - 0.5) * height
                val shownWidth = if (orientation.isPortrait) height else width
                val shownHeight = if (orientation.isPortrait) width else height
                val screen = orientation.toScreen(point)
                assertEquals((x * cos(angle) - y * sin(angle)) / shownWidth + 0.5, screen.x.toDouble(), 1e-5)
                assertEquals((x * sin(angle) + y * cos(angle)) / shownHeight + 0.5, screen.y.toDouble(), 1e-5)
            }
        }
    }

    @Test
    fun `a tap focuses on what is under it`() {
        for (orientation in CameraOrientation.entries) for (point in POINTS) {
            val back = orientation.toSensor(orientation.toScreen(point))
            assertEquals(point.x, back.x, 1e-6f)
            assertEquals(point.y, back.y, 1e-6f)
        }
        // With the shutter button on top, the right end of the sensor is at the top of the picture.
        assertEquals(Offset(1f, 0f), TurnedLeft.toSensor(Offset(0f, 0f)))
        assertEquals(Offset(0f, 1f), TurnedRight.toSensor(Offset(0f, 0f)))
    }

    @Test
    fun `a turned frame is portrait`() {
        assertEquals(1.5f, Landscape.shownRatio(1.5f), 0f)
        assertEquals(1 / 1.5f, TurnedLeft.shownRatio(1.5f), 0f)
        assertEquals(1 / 1.5f, TurnedRight.shownRatio(1.5f), 0f)
    }

    @Test
    fun `a choice by hand wins over the camera until it is automatic again`() {
        assertEquals(TurnedRight, shownOrientation(LiveViewTurn.Auto, TurnedRight))
        assertEquals(Landscape, shownOrientation(LiveViewTurn.Auto, null))
        assertEquals(TurnedLeft, shownOrientation(LiveViewTurn.TurnedLeft, TurnedRight))
        assertEquals(Landscape, shownOrientation(LiveViewTurn.Landscape, TurnedRight))
    }

    @Test
    fun `the button goes from automatic through the fixed choices and back`() {
        assertEquals(
            listOf(
                LiveViewTurn.Auto, LiveViewTurn.Landscape, LiveViewTurn.TurnedLeft, LiveViewTurn.TurnedRight, LiveViewTurn.Auto,
            ),
            generateSequence(LiveViewTurn.Auto) { it.next() }.take(5).toList(),
        )
    }

    @Test
    fun `the frame starts turning from where it was`() {
        val turn = FrameTurn(Landscape)
        assertEquals(0f to 1f, turn.at(1f, 1080f))
        assertFalse(turn.turnTo(Landscape))

        // Landscape is 1080 wide, portrait 1350 high; on screen nothing has moved yet.
        assertTrue(turn.turnTo(TurnedLeft))
        assertEquals(90f to 0.8f, turn.at(0f, 1350f))
        assertEquals(45f to 0.9f, turn.at(0.5f, 1350f))

        // Turned on halfway, it goes on from there. The other portrait is half a turn away.
        assertTrue(turn.turnTo(TurnedRight))
        val (degrees, scale) = turn.at(0f, 1350f)
        assertEquals(-135f, degrees, 0f)
        assertEquals(0.9f, scale, 1e-6f)
        val (atRest, full) = turn.at(1f, 1350f)
        assertEquals(0f, atRest, 1e-6f)
        assertEquals(1f, full, 0f)
    }

    @Test
    fun `a frame that has not been drawn does not move`() {
        assertFalse(FrameTurn(Landscape).turnTo(TurnedRight))
    }

    @Test
    fun `the last shot is upright`() {
        assertEquals("its own word first", 270, previewDegrees(8, 1600, 1067, Landscape))
        assertEquals("else as it was shown", 90, previewDegrees(null, 1600, 1067, TurnedRight))
        assertEquals(270, previewDegrees(1, 1600, 1067, TurnedLeft))
        assertEquals("upright already", 0, previewDegrees(null, 1067, 1600, TurnedLeft))
        assertEquals(0, previewDegrees(1, 1600, 1067, Landscape))
    }

    private companion object {
        val POINTS = listOf(Offset(0f, 0f), Offset(1f, 0f), Offset(0.2f, 0.7f), Offset(0.5f, 0.5f))
    }
}
