package dev.latent.camera.fuji

import dev.latent.camera.SettingId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FujiLabelsTest {
    @Test
    fun iso() {
        assertEquals("400", FujiLabels.iso(400))
        assertEquals("Auto (max 3200)", FujiLabels.iso(0x80000C80))
        assertEquals("Auto", FujiLabels.iso(0xFFFFFFFF))
        assertEquals("L 80", FujiLabels.iso(0x40000050))
        assertEquals("H 25600", FujiLabels.iso(0x40006400))
    }

    @Test
    fun `shutter speed`() {
        assertEquals("1/60", FujiLabels.shutterSpeed(0x8000EA60))
        assertEquals("1/4000", FujiLabels.shutterSpeed(0x80000000 + 4_000_000))
        assertEquals("0.8 s", FujiLabels.shutterSpeed(0x80000000 + 1300))
        assertEquals("2 s", FujiLabels.shutterSpeed(2000))
        assertEquals("1.3 s", FujiLabels.shutterSpeed(1300))
        assertNull(FujiLabels.shutterSpeed(0xFFFFFFFF))
        assertEquals(1 / 60.0, FujiLabels.shutterSeconds(0x8000EA60)!!, 1e-9)
    }

    @Test
    fun `shutter speed in microseconds`() {
        val names = mapOf(
            30L to "1/32000", 244L to "1/4000", 3906L to "1/250", 7812L to "1/125", 15625L to "1/60", 314980L to "1/3",
            396850L to "0.4 s", 500000L to "0.5 s", 1000000L to "1 s", 1259921L to "1.3 s", 32000000L to "30 s",
            64000000L to "60 s", 0xFFFFFFFFL to "Bulb",
        )
        for ((raw, name) in names) assertEquals(name, FujiLabels.exposureTime(raw))
        assertNull(FujiLabels.exposureTime(0))
        assertNull(FujiLabels.exposureTime(-1))
    }

    @Test
    fun `shutter speed and aperture in sixths of a stop`() {
        val names = mapOf(72L to "1/4000", 42L to "1/125", 10L to "1/3", 6L to "0.5 s", 0L to "1 s", 0xFFFAL to "2 s", 0xFFE1L to "Bulb")
        for ((raw, name) in names) assertEquals(name, FujiLabels.shutterSteps(raw))
        assertEquals(listOf("f/2", "f/2.8", "f/4", "f/8", "f/16"), listOf(12L, 18L, 24L, 36L, 48L).map(FujiLabels::apertureSteps))
        assertNull(FujiLabels.apertureSteps(0))
    }

    @Test
    fun aperture() {
        assertEquals("f/3.6", FujiLabels.aperture(0x168))
        assertEquals("f/2", FujiLabels.aperture(200))
        assertEquals("f/16", FujiLabels.aperture(1600))
        assertNull(FujiLabels.aperture(0xFFFF))
    }

    @Test
    fun `exposure compensation in thirds`() {
        val expected = mapOf(0xFD65L to "-0.7", 0L to "0", 333L to "+0.3", 667L to "+0.7", 1000L to "+1.0", 0xF448L to "-3.0")
        expected.forEach { (raw, label) -> assertEquals(label, FujiLabels.exposureCompensation(raw)) }
    }

    @Test
    fun `film simulations follow the numbering the camera uses`() {
        val wifi = listOf(1L, 2, 3, 11, 6, 7, 4, 5)
        val usb = listOf(1L, 2, 3, 11, 4, 5, 6, 10)
        assertEquals("Pro Neg. Hi", FujiLabels.label(SettingId.FilmSimulation, 6, wifi))
        assertEquals("Sepia", FujiLabels.label(SettingId.FilmSimulation, 5))
        assertEquals("Pro Neg. Hi", FujiLabels.label(SettingId.FilmSimulation, 4, usb))
        assertEquals("Sepia", FujiLabels.label(SettingId.FilmSimulation, 10, usb))
        assertEquals("Classic Neg.", FujiLabels.label(SettingId.FilmSimulation, 17, usb))
    }

    @Test
    fun `white balance follows the numbering the camera uses`() {
        assertEquals("Custom 3", FujiLabels.label(SettingId.WhiteBalance, 0x800A, listOf(0x8007, 0x8008, 0x8009, 0x800A)))
        assertEquals("Underwater", FujiLabels.label(SettingId.WhiteBalance, 0x800A, listOf(0x8006, 0x800A, 0x800B, 0x800C)))
        assertEquals("Shade", FujiLabels.label(SettingId.WhiteBalance, 0x8006))
    }

    @Test
    fun `unknown values are shown, not hidden`() {
        assertEquals("Unknown (0xBEEF)", FujiLabels.label(SettingId.FlashMode, 0xBEEF))
    }

    @Test
    fun battery() {
        assertEquals(100, FujiLabels.batteryPercent(11))
        assertEquals(80, FujiLabels.batteryPercent(10))
        assertEquals(66, FujiLabels.batteryPercent(3))
        assertNull(FujiLabels.batteryPercent(0))
    }
}
