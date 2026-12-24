package dev.rangefinder.camera.fuji

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class PacketTest {
    private fun bytes(hex: String) = hex.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `command container is length, type, code, transaction, parameters`() {
        assertArrayEquals(
            bytes("10000000 0100 1510 02000000 12d20000"),
            PtpContainer.command(Op.GET_PROP, 2, listOf(Prop.EVENTS)).encode(),
        )
    }

    @Test
    fun `container survives a round trip`() {
        val encoded = PtpContainer(PtpContainer.RESPONSE, Rc.OK, 7, bytes("01000000 ffffffff")).encode()
        val decoded = PtpContainer.decode(encoded.copyOfRange(4, encoded.size))
        assertEquals(PtpContainer.RESPONSE, decoded.type)
        assertEquals(Rc.OK, decoded.code)
        assertEquals(7, decoded.transaction)
        assertEquals(listOf(1, -1), decoded.params())
    }

    @Test
    fun `handshake is always 82 bytes and the name stays terminated`() {
        val packet = Handshake.request(ByteArray(16) { it.toByte() }, "a name much longer than the camera has room for")
        assertEquals(82, packet.size)
        assertArrayEquals(bytes("52000000 01000000 f2e4538f 00010203"), packet.copyOf(16))
        assertEquals(0, packet[80].toInt())
        assertEquals(0, packet[81].toInt())
        assertEquals('a'.code, packet[28].toInt())
    }

    @Test
    fun `handshake replies`() {
        val accepted = bytes("02000000 01000000") + ByteArray(16) + bytes("5800 3100 3000 3000 5600 0000 4100")
        assertEquals(Handshake.Reply.Accepted("X100V"), Handshake.parseReply(accepted))
        assertEquals(Handshake.Reply.Failed(0x2019), Handshake.parseReply(bytes("05000000 19200000")))
        assertThrows(MalformedPacket::class.java) { Handshake.parseReply(bytes("09000000 19200000")) }
    }

    @Test
    fun `property changes`() {
        assertEquals(
            listOf(PropChange(0xDF00, 6), PropChange(0xD240, 0x8000EA60)),
            parsePropChanges(bytes("0200 00df 06000000 40d2 60ea0080")),
        )
        assertTrue(parsePropChanges(ByteArray(0)).isEmpty())
        assertThrows(MalformedPacket::class.java) { parsePropChanges(bytes("0200 00df 06000000")) }
    }

    @Test
    fun `object info as sent by an X30`() {
        val name = LeWriter().string("DSCF0591.JPG").string("20160102T150136").string("").string("Orientation:1").toByteArray()
        val info = parseObjectInfo(
            bytes(
                "01000010 0138 0000 68810800 01b9 42290000 40010000 f0000000 f0060000 a0040000 00000000 00000000" +
                    "0000 00000000 00000000",
            ) + name,
        )
        assertEquals(ObjectInfo(0x3801, 0x88168, 1776, 1184, "DSCF0591.JPG", "20160102T150136", "Orientation:1"), info)
    }

    @Test
    fun `dates are read in the given zone`() {
        val zone = ZoneId.of("Europe/Prague")
        val expected = LocalDateTime.of(2016, 1, 2, 15, 1, 36).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, parseCameraDate("20160102T150136", zone))
        assertEquals(expected, parseCameraDate("20160102T150136.0", zone))
        assertNull(parseCameraDate("", zone))
        assertNull(parseCameraDate("20161302T150136", zone))
    }

    @Test
    fun `descriptors skip what they cannot read`() {
        val list = LeWriter().u16(0x5005).u16(4).u8(1).u16(2).u16(4).u8(2).u16(2).u16(2).u16(4).toByteArray()
        val range = LeWriter().u16(0xD17C).u16(6).u8(0).i32(1).i32(2).u8(1).i32(1).i32(9).i32(1).toByteArray()
        val text = LeWriter().u16(0xD999).u16(0xFFFF).u8(0).toByteArray()
        val payload = LeWriter().i32(3).apply { listOf(list, text, range).forEach { i32(it.size + 4).bytes(it) } }.toByteArray()
        var skipped = 0
        assertEquals(
            listOf(
                PropDescriptor(0x5005, 4, true, 4, listOf(2, 4), null),
                PropDescriptor(0xD17C, 6, false, 2, emptyList(), PropDescriptor.ValueRange(1, 9, 1)),
            ),
            parsePropDescriptors(payload) { _, _ -> skipped++ },
        )
        assertEquals(1, skipped)
    }

    @Test
    fun `truncated descriptors do not throw`() {
        val payload = LeWriter().i32(5).i32(400).u16(0x5005).toByteArray()
        assertTrue(parsePropDescriptors(payload).isEmpty())
    }

    @Test
    fun `jpeg is found behind a header`() {
        val jpeg = FakeFujiServer.jpeg(50, 1)
        assertArrayEquals(jpeg, jpegFrom(ByteArray(14) + jpeg))
        assertNull(jpegFrom(ByteArray(200) + jpeg))
        assertNull(jpegFrom(ByteArray(2)))
    }

    @Test
    fun `focus grid`() {
        val grid = FocusGrid(0x10090D09, 0x03020705)
        assertEquals(0x03020101, grid.point(0f, 0f))
        assertEquals(0x03020D09, grid.point(1f, 1f))
        assertEquals(0x03020705, grid.point(0.5f, 0.5f))
        assertEquals(0x03020705, grid.current())
        assertEquals(0x03020705, FocusGrid(null, null).current())
    }

    @Test
    fun `model from camera name`() {
        assertEquals("X100V", cameraModel("X100V"))
        assertEquals("X100V", cameraModel("FUJIFILM-X100V-1A2B"))
        assertEquals("X-T30 II", cameraModel("X-T30 II"))
        assertEquals("X-Pro3", cameraModel("X-Pro3"))
        assertEquals("Holiday", cameraModel("Holiday"))
    }
}
