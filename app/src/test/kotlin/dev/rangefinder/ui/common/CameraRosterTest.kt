package dev.rangefinder.ui.common

import dev.rangefinder.link.PairedCamera
import dev.rangefinder.ui.common.RosterCamera.GFX100S
import dev.rangefinder.ui.common.RosterCamera.GFX50S2
import dev.rangefinder.ui.common.RosterCamera.X100V
import dev.rangefinder.ui.common.RosterCamera.X100VI
import dev.rangefinder.ui.common.RosterCamera.XE4
import dev.rangefinder.ui.common.RosterCamera.XS10
import dev.rangefinder.ui.common.RosterCamera.XT3
import dev.rangefinder.ui.common.RosterCamera.XT30
import dev.rangefinder.ui.common.RosterCamera.XT4
import dev.rangefinder.ui.common.RosterCamera.XT5
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRosterTest {
    /** The bodies Fujifilm's XApp works with. */
    private val bodies = mapOf(
        "X100V" to X100V, "X100VI" to X100VI, "X-T5" to XT5, "X-T4" to XT4, "X-T3" to XT3, "X-T30" to XT30,
        "X-S10" to XS10, "X-E4" to XE4, "GFX100S" to GFX100S, "GFX50S II" to GFX50S2,
        // Without an entry of their own.
        "X-E5" to XE4, "X-S20" to XS10, "X-H2S" to XS10, "X-H2" to XS10, "GFX100RF" to X100VI, "GFX100 II" to GFX100S,
        "GFX100S II" to GFX100S, "X-M5" to XE4, "X-T50" to XT30, "X-T30 II" to XT30, "X-T30 III" to XT30, "X-T6" to XT5,
        "X-Pro3" to XE4, "GFX 50R" to XE4, "GFX100" to GFX100S,
    )

    @Test
    fun `every body has its model, however its name is written`() {
        assertEquals(25, bodies.size)
        for ((name, camera) in bodies) {
            val written = listOf(
                name, name.lowercase(), name.uppercase(), "  $name ", name.replace(" ", ""), name.replace('-', ' '), name.replace("-", ""),
                "$name-1A2B", "FUJIFILM-$name-1A2B", "FUJIFILM $name", "4C4F$name-4C4F", "4c4f${name.lowercase()}-4c4f",
            )
            for (w in written) assertEquals(w, camera, rosterMatch(w).camera)
        }
    }

    @Test
    fun `a name is shown whole, so that a second version is not taken for the first`() {
        for (name in bodies.keys) assertEquals(name, cameraDisplayName("4C4F$name-4C4F"))
    }

    @Test
    fun `only the X100V and X100VI take the hoods, whatever stands in for the others`() {
        assertEquals(setOf("X100V", "X100VI"), bodies.keys.filter { rosterMatch(it).takesHoods }.toSet())
    }

    @Test
    fun `a renamed camera goes by its model number, and one that says nothing is an X100V`() {
        assertEquals(XT4, PairedCamera("1", "Holiday", "X-T4").rosterMatch().camera)
        assertEquals("the name counts first", XT5, rosterMatch("X-T5", "X-T4").camera)
        for (model in listOf(null, "", "FF190005")) assertEquals(RosterMatch(X100V, takesHoods = true), rosterMatch("Holiday", model))
        assertEquals(X100V, rosterMatch("", null).camera)
    }

    @Test
    fun `what has no file is stood in for by its family, then by the X100V`() {
        val none = emptyList<RosterCamera>()
        for (camera in RosterCamera.entries) {
            assertEquals(camera, camera.orNearest(RosterCamera.entries))
            assertEquals("as today", X100V, camera.orNearest(listOf(X100V)))
            assertNull(camera.orNearest(none))
        }
        assertEquals(XT5, XT4.orNearest(listOf(X100V, XT5, XT30)))
        assertEquals(XT30, XS10.orNearest(listOf(X100V, XT5, XT30)))
        assertEquals(GFX50S2, GFX100S.orNearest(listOf(X100V, XE4, GFX50S2)))
        assertEquals(X100V, XE4.orNearest(listOf(X100V, XT5)))
        assertEquals("without an X100V", XT5, XE4.orNearest(listOf(XT5, GFX100S)))
    }

    @Test
    fun `there are as many models as files, in the order of the roster`() {
        val files = listOf("glow.glb", "xt5.glb", "x100v.glb", "shadow.glb", "studio_ibl.ktx", "xt30.glb.txt")
        assertEquals(listOf(X100V, XT5), RosterCamera.among(files))
        assertEquals("hero/x100v.glb", X100V.file)
        assertEquals("ids are file names", RosterCamera.entries.size, RosterCamera.entries.map { it.id }.toSet().size)
        assertTrue(RosterCamera.entries.all { it.id.matches(Regex("[a-z0-9]+")) })
        assertFalse(RosterCamera.among(emptyList()).isNotEmpty())
    }
}
