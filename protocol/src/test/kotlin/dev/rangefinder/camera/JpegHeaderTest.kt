package dev.rangefinder.camera

import dev.rangefinder.camera.fake.AwtJpegEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class JpegHeaderTest {
    private val plain = AwtJpegEncoder.encode(48, 32, IntArray(48 * 32), 80)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** An EXIF block in the byte order Fujifilm uses, with another tag before the orientation. */
    private fun littleEndianExif(orientation: Int): ByteArray {
        val body = "Exif".toByteArray() + bytes(0, 0) +
            "II".toByteArray() + bytes(42, 0, 8, 0, 0, 0) +
            bytes(2, 0) +
            bytes(0x0F, 0x01, 2, 0, 4, 0, 0, 0, 'F'.code, 'U'.code, 'J'.code, 0) +
            bytes(0x12, 0x01, 3, 0, 1, 0, 0, 0, orientation, 0, 0, 0) +
            bytes(0, 0, 0, 0)
        return bytes(0xFF, 0xE1, 0, body.size + 2) + body
    }

    private fun ByteArray.withSegment(segment: ByteArray) = copyOf(2) + segment + copyOfRange(2, size)

    @Test
    fun `reads size and orientation`() {
        assertEquals(48 to 32, readJpegHeader(plain)!!.let { it.width to it.height })
        assertNull(readJpegHeader(plain)!!.orientation)
        val turned = readJpegHeader(plain.withSegment(littleEndianExif(6)))!!
        assertEquals(6, turned.orientation)
        assertEquals("size as stored", 48 to 32, turned.width to turned.height)
    }

    @Test
    fun `every orientation can be added and changed`() {
        for (orientation in 1..8) {
            val added = withOrientation(plain, orientation)
            assertEquals(orientation, readJpegHeader(added)!!.orientation)
            assertEquals(plain.size + ORIENTATION_BYTES, added.size)
            assertEquals(48, ImageIO.read(ByteArrayInputStream(added)).width)
            val changed = withOrientation(plain.withSegment(littleEndianExif(1)), orientation)
            assertEquals(orientation, readJpegHeader(changed)!!.orientation)
            assertEquals("changed in place", plain.size + littleEndianExif(1).size, changed.size)
        }
        val tagged = withOrientation(plain, 8)
        assertSame(tagged, withOrientation(tagged, 8))
    }

    @Test
    fun `broken and cut off files do not throw`() {
        assertNull(readJpegHeader(ByteArray(0)))
        assertNull(readJpegHeader(ByteArray(40)))
        val tagged = plain.withSegment(littleEndianExif(6))
        for (length in 0..tagged.size) readJpegHeader(tagged.copyOf(length))
        for (at in 2 until 60) readJpegHeader(tagged.copyOf().also { it[at] = 0xFF.toByte() })
        assertNull("not an orientation", readJpegHeader(plain.withSegment(littleEndianExif(9)))!!.orientation)
        val junk = ByteArray(4)
        assertArrayEquals(junk, withOrientation(junk, 6))
    }

    @Test
    fun `the start of a file is enough for the orientation`() {
        val start = plain.withSegment(littleEndianExif(6)).copyOf(80)
        assertEquals(6, readJpegHeader(start)!!.orientation)
    }
}
