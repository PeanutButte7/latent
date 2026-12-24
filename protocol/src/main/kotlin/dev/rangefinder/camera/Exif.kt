package dev.rangefinder.camera

/** The EXIF orientation (1..8) of [jpeg], or null if it does not say. Never throws. */
fun exifOrientation(jpeg: ByteArray): Int? {
    fun u8(at: Int) = if (at in jpeg.indices) jpeg[at].toInt() and 0xFF else -1
    fun u16be(at: Int) = (u8(at) shl 8) or u8(at + 1)
    var at = 2
    while (at + 4 < jpeg.size && u8(at) == 0xFF) {
        val marker = u8(at + 1)
        val length = u16be(at + 2)
        // Image data follows; or nonsense does.
        if (marker == 0xDA || length < 2) return null
        val exif = at + 4
        if (marker == 0xE1 && exif + 14 < jpeg.size && String(jpeg, exif, 4, Charsets.ISO_8859_1) == "Exif") {
            val tiff = exif + 6
            val little = u8(tiff) == 'I'.code
            fun u16(p: Int) = if (little) u8(p) or (u8(p + 1) shl 8) else u16be(p)
            fun u32(p: Int) = if (little) u16(p) or (u16(p + 2) shl 16) else (u16(p) shl 16) or u16(p + 2)
            val directory = tiff + u32(tiff + 4)
            if (directory !in tiff until jpeg.size) return null
            repeat(u16(directory).coerceIn(0, 512)) { index ->
                val entry = directory + 2 + index * 12
                if (u16(entry) == ORIENTATION_TAG) return u16(entry + 8).takeIf { it in 1..8 }
            }
            return null
        }
        at += 2 + length
    }
    return null
}

/** What an EXIF orientation says about how the camera was held. Mirrored and upside-down ones say nothing. */
fun cameraOrientation(exif: Int?): CameraOrientation? = when (exif) {
    1 -> CameraOrientation.Landscape
    6 -> CameraOrientation.TurnedRight
    8 -> CameraOrientation.TurnedLeft
    else -> null
}

private const val ORIENTATION_TAG = 0x0112
