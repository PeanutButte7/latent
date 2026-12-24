package dev.rangefinder.ui.remote

import androidx.compose.ui.geometry.Offset
import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.settings.LiveViewTurn

/*
 * The camera sends its picture as the sensor sees it, on its side when the camera is held upright.
 * The screen turns it back. Positions on screen and positions the camera understands therefore
 * differ; both run 0..1 from the top left of their own picture.
 */

/** How to show the picture: the user's [choice], or what the camera [reported]. */
internal fun shownOrientation(choice: LiveViewTurn, reported: CameraOrientation?): CameraOrientation = when (choice) {
    LiveViewTurn.Auto -> reported ?: CameraOrientation.Landscape
    LiveViewTurn.Landscape -> CameraOrientation.Landscape
    LiveViewTurn.TurnedLeft -> CameraOrientation.TurnedLeft
    LiveViewTurn.TurnedRight -> CameraOrientation.TurnedRight
}

/**
 * The next choice of the turn button. Without a camera that reports its orientation, automatic and
 * landscape look the same, so they are one stop.
 */
internal fun LiveViewTurn.next(canBeAutomatic: Boolean): LiveViewTurn = when (this) {
    LiveViewTurn.Auto -> if (canBeAutomatic) LiveViewTurn.Landscape else LiveViewTurn.TurnedLeft
    LiveViewTurn.Landscape -> LiveViewTurn.TurnedLeft
    LiveViewTurn.TurnedLeft -> LiveViewTurn.TurnedRight
    LiveViewTurn.TurnedRight -> LiveViewTurn.Auto
}

internal val CameraOrientation.isPortrait: Boolean get() = this != CameraOrientation.Landscape

/** Width over height on screen of a picture that is [sensorRatio] on the sensor. */
internal fun CameraOrientation.shownRatio(sensorRatio: Float): Float =
    if (isPortrait) 1f / sensorRatio else sensorRatio

/** Where a point of the sensor's picture is on screen. */
internal fun CameraOrientation.toScreen(sensor: Offset): Offset = when (this) {
    CameraOrientation.Landscape -> sensor
    CameraOrientation.TurnedLeft -> Offset(sensor.y, 1f - sensor.x)
    CameraOrientation.TurnedRight -> Offset(1f - sensor.y, sensor.x)
}

/** Which point of the sensor's picture is shown at a point on screen. */
internal fun CameraOrientation.toSensor(screen: Offset): Offset = when (this) {
    CameraOrientation.Landscape -> screen
    CameraOrientation.TurnedLeft -> Offset(1f - screen.y, screen.x)
    CameraOrientation.TurnedRight -> Offset(screen.y, 1f - screen.x)
}

/**
 * How far to turn a photo's preview clockwise. The photo's own word counts if it says portrait;
 * otherwise it is shown like the live view was when it was taken.
 */
internal fun previewDegrees(exif: Int?, width: Int, height: Int, shown: CameraOrientation): Int = when (exif) {
    3 -> 180
    6 -> 90
    8 -> 270
    // One that is already portrait needs no turning.
    else -> if (width > height) shown.degrees else 0
}
