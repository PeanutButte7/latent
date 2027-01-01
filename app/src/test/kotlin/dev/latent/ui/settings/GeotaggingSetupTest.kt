package dev.latent.ui.settings

import androidx.compose.runtime.mutableStateOf
import dev.latent.ui.settings.GeotagPermission.BackgroundLocation
import dev.latent.ui.settings.GeotagPermission.Location
import dev.latent.ui.settings.GeotagPermission.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeotaggingSetupTest {
    private fun next(vararg granted: GeotagPermission) = nextGeotagPermission(granted::contains)

    @Test
    fun `asks for location, then background location, then notifications`() {
        assertEquals(Location, next())
        assertEquals(BackgroundLocation, next(Location))
        assertEquals(Notifications, next(Location, BackgroundLocation))
        assertNull(next(Location, BackgroundLocation, Notifications))
    }

    @Test
    fun `skips what is already granted`() {
        assertEquals(BackgroundLocation, next(Location, Notifications))
    }

    /** Android, with a user who allows everything but what is in [refusing]. */
    private class Flow(vararg granted: GeotagPermission, private val refusing: GeotagPermission? = null) {
        val granted = granted.toMutableSet()
        val asked = mutableListOf<GeotagPermission>()
        var allowed = 0
        val setup: GeotaggingSetup = GeotaggingSetup(
            isGranted = { it in this.granted }, request = ::answer,
            refusedState = mutableStateOf(null), explainingState = mutableStateOf(false), onAllowed = { allowed++ },
        )

        private fun answer(permission: GeotagPermission) {
            asked += permission
            assertFalse("no prompt while it is being explained", setup.explaining)
            if (permission != refusing) granted += permission
            setup.onResult(permission)
        }
    }

    @Test
    fun `explains once, before the first prompt about the location`() {
        val flow = Flow()
        flow.setup.turnOn()
        assertTrue(flow.setup.explaining)
        assertTrue(flow.asked.isEmpty())
        flow.setup.accept()
        assertFalse(flow.setup.explaining)
        assertEquals(listOf(Location, BackgroundLocation, Notifications), flow.asked)
        assertEquals(1, flow.allowed)
    }

    @Test
    fun `explains as well if only the background is missing, and not if nothing is`() {
        val background = Flow(Location)
        background.setup.turnOn()
        assertTrue(background.setup.explaining)
        background.setup.accept()
        assertEquals(listOf(BackgroundLocation, Notifications), background.asked)
        assertEquals(1, background.allowed)

        val nothing = Flow(Location, BackgroundLocation)
        nothing.setup.turnOn()
        assertFalse(nothing.setup.explaining)
        assertEquals(listOf(Notifications), nothing.asked)
        assertEquals(1, nothing.allowed)
    }

    @Test
    fun `whoever declines is not asked, and geotagging stays off`() {
        val declined = Flow()
        declined.setup.turnOn()
        declined.setup.decline()
        assertFalse(declined.setup.explaining)
        assertTrue(declined.asked.isEmpty())
        assertEquals(Location, declined.setup.missing)

        val refused = Flow(refusing = Location)
        refused.setup.turnOn()
        refused.setup.accept()
        assertEquals(listOf(Location), refused.asked)
        assertEquals(Location, refused.setup.missing)
        assertEquals(0, declined.allowed + refused.allowed)

        val silent = Flow(refusing = Notifications)
        silent.setup.turnOn()
        silent.setup.accept()
        assertEquals("works without them", 1, silent.allowed)
    }
}
