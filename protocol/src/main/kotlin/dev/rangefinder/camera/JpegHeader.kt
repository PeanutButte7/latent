package dev.rangefinder.camera

/** What a JPEG says about itself before the image data starts. */
data class JpegHeader(
    /** As stored, that is before applying [orientation]. 0 if not found. */
    val width: Int,
    val height: Int,
    /** The EXIF orientation, 1..8, or null if there is no such tag. */
    val orientation: Int?,
    /** Where the low byte of the orientation is, so that it can be changed in place. */
    internal val orientationAt: Int = -1,
)

/** True for the EXIF orientations that swap width and height. */
fun isTurned(orientation: Int): Boolean = orientation in 5..8

/** Reads up to the image size or the end of [bytes], so the start of a file is enough. Null if not a JPEG. */
fun readJpegHeader(bytes: ByteArray): JpegHeader? {
    fun u8(at: Int) = bytes[at].toInt() and 0xFF
    fun u16(at: Int) = (u8(at) shl 8) or u8(at + 1)
    if (bytes.size < 4 || u16(0) != 0xFFD8) return null
    var header = JpegHeader(0, 0, null)
    var at = 2
    while (at + 4 <= bytes.size && u8(at) == 0xFF) {
        val marker = u8(at + 1)
        if (marker == 0xFF) { // Padding before a marker.
            at++
            continue
        }
        if (marker == 0xDA || marker == 0xD9) break
        val length = u16(at + 2)
        if (length < 2) break
        val data = at + 4
        val end = minOf(at + 2 + length, bytes.size)
        // C4, C8 and CC share the range but are not frame headers.
        if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
            return if (data + 5 <= end) header.copy(width = u16(data + 3), height = u16(data + 1)) else header
        }
        if (marker == 0xE1 && header.orientation == null) {
            findOrientation(bytes, data, end)?.let { header = header.copy(orientation = u8(it), orientationAt = it) }
        }
        at += 2 + length
    }
    return header
}

/**
 * The same JPEG with its EXIF orientation set to [orientation], so that every decoder turns it.
 * Adds the smallest possible EXIF block if there is no tag to change.
 */
fun withOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
    require(orientation in 1..8) { "Not an EXIF orientation: $orientation" }
    val header = readJpegHeader(jpeg) ?: return jpeg
    if (header.orientation == orientation) return jpeg
    if (header.orientationAt >= 0) return jpeg.copyOf().also { it[header.orientationAt] = orientation.toByte() }
    val segment = EXIF_ORIENTATION_SEGMENT.copyOf().also { it[ORIENTATION_IN_SEGMENT] = orientation.toByte() }
    // Directly after the start marker, where EXIF belongs.
    return jpeg.copyOf(2) + segment + jpeg.copyOfRange(2, jpeg.size)
}

/** How many bytes [withOrientation] adds to a JPEG without a tag. */
val ORIENTATION_BYTES: Int get() = EXIF_ORIENTATION_SEGMENT.size

/** Index of the orientation's low byte within the APP1 segment at [start] until [end], or null. */
private fun findOrientation(bytes: ByteArray, start: Int, end: Int): Int? {
    fun u8(at: Int) = bytes[at].toInt() and 0xFF
    val tiff = start + EXIF_ID.size
    if (tiff + 8 > end || EXIF_ID.indices.any { bytes[start + it] != EXIF_ID[it] }) return null
    val little = when {
        u8(tiff) == 'I'.code && u8(tiff + 1) == 'I'.code -> true
        u8(tiff) == 'M'.code && u8(tiff + 1) == 'M'.code -> false
        else -> return null
    }
    fun u16(at: Int) = if (little) u8(at) or (u8(at + 1) shl 8) else (u8(at) shl 8) or u8(at + 1)
    val offset = if (little) u16(tiff + 4) or (u16(tiff + 6) shl 16) else (u16(tiff + 4) shl 16) or u16(tiff + 6)
    if (offset < 8 || offset > end - tiff - 2) return null
    val directory = tiff + offset
    for (index in 0 until u16(directory)) {
        val entry = directory + 2 + index * 12
        if (entry + 12 > end) return null
        if (u16(entry) == 0x0112) {
            return (if (little) entry + 8 else entry + 9).takeIf { u16(entry + 8) in 1..8 }
        }
    }
    return null
}

private val EXIF_ID = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)

/** APP1: length 34, "Exif", then a big-endian TIFF header and one directory with one SHORT entry. */
private val EXIF_ORIENTATION_SEGMENT: ByteArray =
    byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 34) + EXIF_ID +
        byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8) +
        byteArrayOf(0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 1, 0, 0) +
        byteArrayOf(0, 0, 0, 0)

private const val ORIENTATION_IN_SEGMENT = 4 + 6 + 8 + 2 + 9
