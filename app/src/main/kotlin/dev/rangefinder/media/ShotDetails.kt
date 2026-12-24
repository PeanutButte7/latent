package dev.rangefinder.media

import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Exposure data from a photo's EXIF block, ready to show. Null fields are unknown. */
data class ShotDetails(
    val shutterSpeed: String?,
    val aperture: String?,
    val iso: String?,
    val exposureCompensation: String?,
    val focalLength: String?,
) {
    val isEmpty get() = shutterSpeed == null && aperture == null && iso == null && focalLength == null
}

/** Null if there is nothing to read. */
suspend fun readShotDetails(open: () -> InputStream?): ShotDetails? = withContext(Dispatchers.IO) {
    try {
        val exif = open()?.use(::ExifInterface) ?: return@withContext null
        fun number(tag: String) = exif.getAttributeDouble(tag, Double.NaN).takeUnless { it.isNaN() }
        ShotDetails(
            shutterSpeed = number(ExifInterface.TAG_EXPOSURE_TIME)?.let(::formatShutterSpeed),
            aperture = number(ExifInterface.TAG_F_NUMBER)?.takeIf { it > 0 }?.let { "f/${short(it)}" },
            iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
                .takeIf { it > 0 }?.let { "ISO $it" },
            exposureCompensation = number(ExifInterface.TAG_EXPOSURE_BIAS_VALUE)?.let(::formatCompensation),
            focalLength = number(ExifInterface.TAG_FOCAL_LENGTH)?.takeIf { it > 0 }?.let { "${short(it)} mm" },
        ).takeUnless { it.isEmpty }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

internal fun formatShutterSpeed(seconds: Double): String? = when {
    seconds <= 0 -> null
    seconds < 0.3 -> "1/${(1 / seconds).roundToInt()} s"
    else -> "${short(seconds)} s"
}

internal fun formatCompensation(ev: Double): String {
    val sign = if (ev > 0.05) "+" else if (ev < -0.05) "\u2212" else ""
    return "$sign${short(abs(ev))} EV"
}

private fun short(value: Double) = String.format(Locale.getDefault(), "%.1f", value).removeSuffix(".0").removeSuffix(",0")
