package dev.rangefinder.ui.settings

import dev.rangefinder.ui.settings.GeotagPermission.BackgroundLocation
import dev.rangefinder.ui.settings.GeotagPermission.Location
import dev.rangefinder.ui.settings.GeotagPermission.Notifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
