package dev.rangefinder.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class GeotagWatchdogTest {
    private val dog = GeotagWatchdog()
    private fun waiting(reason: GeotagWait, since: Long = 0) = GeotagState.Waiting(reason, since)

    @Test
    fun `what is normal is never a reason to warn`() {
        for (reason in listOf(GeotagWait.Camera, GeotagWait.Wifi, GeotagWait.Request)) {
            assertNull(dog.check(waiting(reason), 10 * HOUR))
            assertNull(dog.changesIn(waiting(reason), 0))
        }
        assertNull(dog.check(GeotagState.Off, HOUR))
        assertNull(dog.check(GeotagState.Active(0), HOUR))
    }

    @Test
    fun `a missing location is worth a warning after two minutes, or six requests if that is longer`() {
        val state = waiting(GeotagWait.Fix, since = 1_000)
        assertNull(dog.check(state, 1_000))
        assertEquals(120_000L, dog.changesIn(state, 1_000))
        assertNull(dog.check(state, 120_999))
        assertEquals(GeotagWait.Fix, dog.check(state, 121_000))
        assertNull("nothing more to come", dog.changesIn(state, 121_000))

        val seldom = state.copy(interval = 60.seconds)
        assertEquals(360_000L, GeotagWatchdog().changesIn(seldom, 1_000))
    }

    @Test
    fun `what cannot work is told sooner`() {
        for (reason in listOf(GeotagWait.LocationPermission, GeotagWait.LocationOff, GeotagWait.Background)) {
            assertEquals(15_000L, GeotagWatchdog().changesIn(waiting(reason), 0))
            assertNull(GeotagWatchdog().check(waiting(reason), 14_999))
            assertEquals(reason, GeotagWatchdog().check(waiting(reason), 15_000))
        }
        assertEquals(GeotagWait.Service, dog.check(waiting(GeotagWait.Service), 5_000))
    }

    @Test
    fun `a warning stays until its cause is gone, not just the camera`() {
        dog.check(waiting(GeotagWait.Fix), HOUR)
        assertEquals(GeotagWait.Fix, dog.check(waiting(GeotagWait.Camera, HOUR), 2 * HOUR))
        assertEquals(GeotagWait.Fix, dog.check(waiting(GeotagWait.Request, 2 * HOUR), 3 * HOUR))
        assertNull(dog.check(GeotagState.Active(3 * HOUR), 3 * HOUR))

        dog.check(waiting(GeotagWait.LocationOff), HOUR)
        assertEquals(GeotagWait.LocationOff, dog.check(waiting(GeotagWait.Camera, HOUR), HOUR))
        assertNull(dog.check(waiting(GeotagWait.Request, HOUR), HOUR))
    }

    @Test
    fun `another cause replaces the first, and switching geotagging off ends it`() {
        dog.check(waiting(GeotagWait.Fix), HOUR)
        val off = waiting(GeotagWait.LocationOff, HOUR)
        assertEquals(GeotagWait.Fix, dog.check(off, HOUR))
        assertEquals(15_000L, dog.changesIn(off, HOUR))
        assertEquals(GeotagWait.LocationOff, dog.check(off, HOUR + 15_000))
        assertNull(dog.check(GeotagState.Off, HOUR + 16_000))
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
