package dev.latent.link.real

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class FujiProtocolTest {
    private fun hex(value: String) = Bytes.fromHex(value).array

    @Test
    fun `legacy camera in pairing mode advertises its token`() {
        val advertisement =
            FujiAdvertisement.parse(hex("02a1b2c3d4"), listOf(Fuji.ADV_LEGACY_CAMERA_REMOTE))!!
        assertTrue(advertisement.inPairingMode)
        assertFalse(advertisement.secure)
        assertEquals("a1b2c3d4", advertisement.token?.hex)
    }

    @Test
    fun `legacy camera without a token cannot be paired`() {
        for (data in listOf("01a1b2c3d4", "02", "02a1b2c3d4e5", "")) {
            val advertisement = FujiAdvertisement.parse(hex(data), listOf(Fuji.ADV_LEGACY_XAPP))!!
            assertFalse(data, advertisement.inPairingMode)
            assertNull(advertisement.token)
        }
    }

    @Test
    fun `secure camera shows pairing mode by its service`() {
        val data = hex("050102030405")
        val pairing = FujiAdvertisement.parse(data, listOf(Fuji.ADV_SECURE_PAIRING))!!
        assertTrue(pairing.inPairingMode && pairing.secure)
        assertEquals("0102030405", pairing.serial?.hex)
        val paired = FujiAdvertisement.parse(data, listOf(Fuji.ADV_SECURE_PAIRED))!!
        assertFalse(paired.inPairingMode)
        assertTrue(paired.secure)
    }

    @Test
    fun `other devices are not cameras`() {
        assertNull(FujiAdvertisement.parse(null, listOf(UUID.randomUUID())))
        assertNull(FujiAdvertisement.parse(null, emptyList()))
    }

    @Test
    fun `time is little-endian year then single bytes`() {
        assertEquals("ea070c18173b05", FujiCodec.time(LocalDateTime.of(2026, 12, 24, 23, 59, 5)).toHex())
    }

    @Test
    fun `geotag is 23 bytes with signed coordinates`() {
        val fix = GeoFix(latitude = 47.4979, longitude = -19.0402, altitudeMeters = 102.4, timeMillis = 0)
        val payload = FujiCodec.geotag(fix, LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        assertEquals(
            // 474979000, -190402000, 102
            "b89a4f1c" + "30b2a6f4" + "66000000" + "00000000" + "ea070102030405",
            payload.toHex(),
        )
        assertEquals(23, payload.size)
    }

    @Test
    fun `secure status is acknowledged by its last byte`() {
        assertEquals("07960020", FujiCodec.secureAcknowledgement(hex("07960000"))?.toHex())
        assertNull(FujiCodec.secureAcknowledgement(hex("0796")))
    }

    @Test
    fun `text and names are cleaned up`() {
        assertEquals("FUJIFILM-X100V", FujiCodec.text("FUJIFILM-X100V\u0000\u0000junk".encodeToByteArray()))
        assertNull(FujiCodec.text(ByteArray(8)))
        assertEquals("Pixel 9", FujiCodec.phoneName("Pixel 9 📷"))
        assertEquals("Android", FujiCodec.phoneName("手机"))
        assertEquals(20, FujiCodec.phoneName("x".repeat(40)).length)
        assertEquals("X100V", FujiCodec.modelFromName("X100V-1A2B"))
        assertEquals("X-T5", FujiCodec.modelFromName("X-T5"))
        assertEquals("X100V", FujiCodec.modelFromName("X100V"))
    }

    @Test
    fun `password, pairing token, location and names are never loggable`() {
        val location = FujiCodec.geotag(GeoFix(47.4979, 19.0402, 102.4, 0), LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        val secrets = listOf(
            Fuji.password to "secret123".encodeToByteArray(),
            Fuji.legacyToken to hex("a1b2c3d4"),
            Fuji.geotag to location,
            Fuji.legacyIdentifier to "Ann's phone".encodeToByteArray(),
            Fuji.secureIdentifier to "Ann's phone".encodeToByteArray(),
            Fuji.deviceName to "X100V-1A2B".encodeToByteArray(),
            Fuji.ssid to "FUJIFILM-X100V-1A2B".encodeToByteArray(),
        )
        for ((ref, value) in secrets) {
            assertEquals("(${value.size} bytes, hidden)", loggable(ref.characteristic, value))
        }
        assertEquals("a1b2c3d4", loggable(Fuji.wifiStatus.characteristic, hex("a1b2c3d4")))
    }

    @Test
    fun `addresses and names are logged without what identifies the camera`() {
        assertEquals("…FF", "AA:BB:CC:DD:EE:FF".withoutIdentity())
        assertEquals("X100V-…", "X100V-1A2B".withoutIdentity())
        for (model in listOf("X100V", "X-T30", "X-E4", "GFX100S")) assertEquals(model, model.withoutIdentity())
        assertEquals("FUJIFILM-X100V-…, with password", "${AccessPoint("FUJIFILM-X100V-1A2B", "secret123")}")
    }

    @Test
    fun `printing an advertisement or a pairing gives no secrets away`() {
        val token = FujiAdvertisement.parse(hex("02a1b2c3d4"), listOf(Fuji.ADV_LEGACY_CAMERA_REMOTE))!!
        val serial = FujiAdvertisement.parse(hex("050102030405"), listOf(Fuji.ADV_SECURE_PAIRING))!!
        val record = PairingRecord("AA", "X100V", "X100V", token.token, serial.serial)
        for (text in listOf("$token", "$serial", "$record")) {
            assertFalse(text, "a1b2c3d4" in text || "0102030405" in text)
        }
    }
}
