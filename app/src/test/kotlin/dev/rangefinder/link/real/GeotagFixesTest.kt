package dev.rangefinder.link.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GeotagFixesTest {
    private val source = FakeLocation()
    private fun TestScope.fixes() = GeotagFixes(source, { currentTime }) { _, _ -> }
    private fun TestScope.fix(accuracy: Float?, age: Long = 0) = GeoFix(47.5, 19.0, null, currentTime - age, accuracy)

    @Test
    fun `a location the phone knows already costs nothing`() = runTest {
        source.known = fix(accuracy = 10f, age = 20_000)
        assertEquals(source.known, fixes().next(backgroundScope))
        assertTrue(source.looks.isEmpty())
    }

    @Test
    fun `the satellites are used only if Wi-Fi and cell towers are not good enough`() = runTest {
        source.known = fix(accuracy = 10f, age = 60_000)
        source.fix.value = fix(accuracy = 25f)
        assertEquals(25f, fixes().next(backgroundScope)?.accuracyMeters)
        assertEquals(listOf(false), source.looks)

        source.looks.clear()
        source.fix.value = fix(accuracy = 80f)
        source.preciseFix = fix(accuracy = 5f)
        val fixes = fixes()
        assertEquals(5f, fixes.next(backgroundScope)?.accuracyMeters)
        assertEquals(listOf(false, true), source.looks)

        // Here it is no use to try the others again for a while.
        source.looks.clear()
        runCurrent()
        source.moved.emit(Unit)
        advanceTimeBy(51_000)
        source.preciseFix = fix(accuracy = 6f)
        assertEquals(6f, fixes.next(backgroundScope)?.accuracyMeters)
        assertEquals(listOf(true), source.looks)
    }

    @Test
    fun `it is used again for a minute, or for three while the phone lies still`() = runTest {
        source.fix.value = fix(accuracy = 10f)
        val fixes = fixes()
        fixes.next(backgroundScope)
        advanceTimeBy(150_000)
        fixes.next(backgroundScope)
        assertEquals(1, source.looks.size)
        source.moved.emit(Unit)
        runCurrent()
        source.fix.value = fix(accuracy = 11f)
        assertEquals(11f, fixes.next(backgroundScope)?.accuracyMeters)
        assertEquals(2, source.looks.size)
    }

    @Test
    fun `without the sky the satellites are left alone longer and longer`() = runTest {
        val times = mutableListOf<Long>()
        val fixes = fixes()
        while (currentTime < 15 * 60_000) {
            val before = source.looks.count { it }
            val now = currentTime
            assertNull(fixes.next(backgroundScope))
            if (source.looks.count { it } > before) times += now
            advanceTimeBy((fixes.retryAt - currentTime).coerceAtLeast(1_000))
        }
        val gaps = times.zipWithNext { a, b -> b - a }
        assertTrue("$gaps", gaps.last() >= 120_000 && gaps == gaps.sorted())
    }

    @Test
    fun `an older location is sent if a new one takes long, but not after five minutes`() = runTest {
        source.fix.value = fix(accuracy = 10f)
        val fixes = fixes()
        val first = fixes.next(backgroundScope)
        runCurrent()
        source.moved.emit(Unit)
        source.fix.value = null
        advanceTimeBy(60_000)
        val asked = currentTime
        assertEquals(first, fixes.next(backgroundScope))
        assertEquals("the camera is not kept waiting", 10_000L, currentTime - asked)
        advanceTimeBy(300_000)
        assertNull(fixes.next(backgroundScope))
    }

    @Test
    fun `a location that could be anywhere in town is none`() = runTest {
        source.fix.value = fix(accuracy = 2_000f)
        assertNull(fixes().next(backgroundScope))
    }

    @Test
    fun `access to the location depends on the service only in the background`() {
        fun access(
            permitted: Boolean = true, background: Boolean = false, on: Boolean = true, visible: Boolean = false,
            service: ServiceStatus = ServiceStatus.WithLocation,
        ) = locationAccess(permitted, background, on, visible, service)
        assertEquals(LocationAccess.Available, access())
        assertEquals(LocationAccess.NoPermission, access(permitted = false, visible = true))
        assertEquals(LocationAccess.SwitchedOff, access(on = false, visible = true))
        assertEquals(LocationAccess.NotInBackground, access(service = ServiceStatus.WithoutLocation))
        assertEquals(LocationAccess.Available, access(service = ServiceStatus.WithoutLocation, visible = true))
        assertEquals(LocationAccess.Available, access(service = ServiceStatus.WithoutLocation, background = true))
        assertEquals(LocationAccess.NoService, access(service = ServiceStatus.Refused, background = true))
    }
}
