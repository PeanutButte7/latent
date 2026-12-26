package dev.rangefinder.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraLookTest {
    @Test
    fun `the switch of an earlier version counts until there is a choice`() {
        assertEquals(LensHood.None, lensHood(null, null))
        assertEquals(LensHood.Slotted, lensHood(null, true))
        assertEquals(LensHood.None, lensHood("None", true))
        assertEquals(LensHood.Round, lensHood("Round", false))
        assertEquals(LensHood.Vented, lensHood("Vented", null))
        assertEquals("from a later version", LensHood.None, lensHood("Something", null))
    }
}
