package dev.latent.camera

/** The EXIF orientation (1..8) of [jpeg], or null if it does not say. Never throws. */
fun exifOrientation(jpeg: ByteArray): Int? = readJpegHeader(jpeg)?.orientation

/** What an EXIF orientation says about how the camera was held. Mirrored and upside-down ones say nothing. */
fun cameraOrientation(exif: Int?): CameraOrientation? = when (exif) {
    1 -> CameraOrientation.Landscape
    6 -> CameraOrientation.TurnedRight
    8 -> CameraOrientation.TurnedLeft
    else -> null
}
