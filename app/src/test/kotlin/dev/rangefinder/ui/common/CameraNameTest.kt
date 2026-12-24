package dev.rangefinder.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraNameTest {
    private fun check(expected: String, name: String) = assertEquals(expected, cameraDisplayName(name))

    @Test
    fun `finds the model in a Bluetooth name`() {
        check("X100V", "4C4FX100V-4C4F")
        check("X100V", "X100V")
        check("X-T5", "FUJIFILM-X-T5-1A2B")
        check("X100VI", "X100VI-00FF")
        check("X-T30 II", "X-T30 II-1A2B")
        check("X-Pro3", "1A2BX-Pro3-1A2B")
        check("X-H2S", "X-H2S")
        check("GFX100S", "4C4FGFX100S-4C4F")
        check("GFX 50S II", "FUJIFILM GFX 50S II")
    }

    @Test
    fun `without a model only the ids go`() {
        check("My camera", "My camera-4C4F")
        check("My camera", "4C4F My camera")
        check("Holiday", "4C4FHoliday-4C4F")
    }

    @Test
    fun `an unrecognisable name stays as it is`() {
        check("Demo: faulty", "Demo: faulty")
        check("MAX100", "MAX100")
        check("Decade", "Decade")
        check("4C4F-4C4F", "4C4F-4C4F")
        check("", "")
    }
}
