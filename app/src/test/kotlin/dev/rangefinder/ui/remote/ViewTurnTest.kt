package dev.rangefinder.ui.remote

import androidx.compose.ui.geometry.Offset
import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.CameraOrientation.Landscape
import dev.rangefinder.camera.CameraOrientation.TurnedLeft
import dev.rangefinder.camera.CameraOrientation.TurnedRight
import dev.rangefinder.settings.LiveViewTurn
import org.junit.Assert.assertEquals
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
    fun `the button goes round, with automatic only if the camera says how it is held`() {
        fun round(automatic: Boolean) = generateSequence(LiveViewTurn.Landscape) { it.next(automatic) }.take(5).toList()
        val portraits = listOf(LiveViewTurn.Landscape, LiveViewTurn.TurnedLeft, LiveViewTurn.TurnedRight)
        assertEquals(portraits + LiveViewTurn.Auto + LiveViewTurn.Landscape, round(automatic = true))
        // Here automatic is shown as landscape.
        assertEquals(portraits + LiveViewTurn.Auto + LiveViewTurn.TurnedLeft, round(automatic = false))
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
