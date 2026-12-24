package dev.rangefinder.camera

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExifTest {
    @Test
    fun `reads the orientation in either byte order`() {
        assertEquals(8, exifOrientation(jpegTurned(8, little = true)))
        assertEquals(6, exifOrientation(jpegTurned(6, little = false)))
    }

    @Test
    fun `finds nothing in other data`() {
        assertNull(exifOrientation(ByteArray(0)))
        assertNull(exifOrientation(byteArrayOf(-1, -40, -1, -31, 0, 4, 1, 2)))
        assertNull(exifOrientation(jpegTurned(9, little = true)))
        val whole = jpegTurned(8, little = true)
        repeat(whole.size) { exifOrientation(whole.copyOf(it)) }
    }

    @Test
    fun `a picture that must be turned clockwise comes from a camera turned the other way`() {
        // EXIF 8: the scene's top is at the picture's right, so the camera's right side was up.
        assertEquals(CameraOrientation.TurnedLeft, cameraOrientation(8))
        assertEquals(270, CameraOrientation.TurnedLeft.degrees)
        assertEquals(90, cameraOrientation(6)?.degrees)
        assertNull(cameraOrientation(3))
        assertNull(cameraOrientation(null))
    }
}

/** The start of a JPEG whose only EXIF entries are a dummy and the [orientation]. */
internal fun jpegTurned(orientation: Int, little: Boolean = true): ByteArray {
    val out = ByteArrayOutputStream()
    fun u16(value: Int, littleEndian: Boolean = little) {
        val bytes = byteArrayOf((value shr 8).toByte(), value.toByte())
        out.write(if (littleEndian) bytes.reversedArray() else bytes)
    }
    fun u32(value: Int) = if (little) { u16(value and 0xFFFF); u16(value ushr 16) } else { u16(value ushr 16); u16(value and 0xFFFF) }
    out.write(byteArrayOf(-1, -40, -1, -31))
    u16(2 + 6 + 8 + 2 + 24 + 4, littleEndian = false)
    out.write("Exif".toByteArray() + byteArrayOf(0, 0))
    out.write((if (little) "II" else "MM").toByteArray())
    u16(42)
    u32(8)
    u16(2)
    u16(0x010F); u16(2); u32(4); u32(0)
    u16(0x0112); u16(3); u32(1); u16(orientation); u16(0)
    u32(0)
    out.write(byteArrayOf(-1, -39))
    return out.toByteArray()
}
