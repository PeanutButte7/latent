package dev.rangefinder.ui.home.hero

import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.SettingId
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** What the dials of the model point to, from the settings Remote saw last. Null is not known. */
internal data class HeroDials(
    /** In degrees around the dial's axis. 0 is the neutral mark. */
    val shutter: Float = 0f,
    val exposure: Float = 0f,
    val iso: String? = null,
)

internal fun heroDials(settings: Map<SettingId, RemoteSetting>): HeroDials {
    fun label(id: SettingId) = settings[id]?.current?.label
    return HeroDials(
        shutter = -shutterMark(label(SettingId.ShutterSpeed)) * SHUTTER_STEP,
        exposure = -exposureMark(label(SettingId.ExposureCompensation)) * EXPOSURE_STEP,
        iso = isoText(label(SettingId.Iso)),
    )
}

/**
 * Which mark on the shutter speed dial, counted from "A": the closest one, as the camera sets the
 * thirds between them elsewhere.
 *
 * UNVERIFIED: if the dial stands at A, the camera may still name the speed it chose itself, and the
 * model then shows that. Compare the real dial with "dials: shutter" in the [hero] lines of the log.
 */
internal fun shutterMark(label: String?): Int {
    if (label == null) return 0
    if (label == "Bulb") return BULB
    val seconds = when {
        label.startsWith("1/") -> label.drop(2).toFloatOrNull()?.takeIf { it > 0 }?.let { 1 / it }
        label.endsWith(" s") -> label.dropLast(2).toFloatOrNull()?.takeIf { it > 0 }
        else -> null
    } ?: return 0
    // Longer times are only set with the dial at T.
    if (seconds > 1.2f) return TIME
    return FIRST_SPEED + SPEEDS.indices.minBy { abs(ln(seconds * SPEEDS[it])) }
}

/** Which stop of the exposure compensation dial, counted from 0 the way its minus side goes. */
internal fun exposureMark(label: String?): Int {
    val thirds = ((label?.toFloatOrNull() ?: 0f) * 3).roundToInt()
    return if (abs(thirds) > 9) CUSTOM else Math.floorMod(-thirds, STOPS)
}

/** Short enough for the little window in the dial. */
private fun isoText(label: String?): String? = when {
    label == null -> null
    label.startsWith("Auto") -> "A"
    else -> label.substringAfterLast(' ')
}

// The marks as engraved, in tools/camera-model/bodies/x100v.py. Both dials stop at 22 places, counted here counter-clockwise
// from above. The one for the shutter speed: A - 4000 2000 1000 500 250 125 60 30 15 8 4 2 1 T B - - - - -
private const val STOPS = 22
private val SPEEDS = floatArrayOf(4000f, 2000f, 1000f, 500f, 250f, 125f, 60f, 30f, 15f, 8f, 4f, 2f, 1f)
private const val FIRST_SPEED = 2
private const val TIME = 15
private const val BULB = 16
private const val SHUTTER_STEP = 360f / STOPS

// 0 to -3 in thirds, nothing, C, nothing, then +3 back to 0.
private const val CUSTOM = 11
private const val EXPOSURE_STEP = 360f / STOPS
