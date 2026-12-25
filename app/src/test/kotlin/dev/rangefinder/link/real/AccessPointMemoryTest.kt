package dev.rangefinder.link.real

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccessPointMemoryTest {
    private fun RememberedAccessPoint?.then(bssid: String, named: Boolean = false, frequency: Int = 2437) =
        RememberedAccessPoint.after(this, SSID, bssid, frequency, named)

    @Test
    fun `it is proven only by a request that named it`() {
        val first = null.then(A)
        assertEquals(KnownAccessPoint(A, 2437, proven = false), first.known(SSID))
        assertEquals("joined by name again", false, first.then(A).known(SSID)?.proven)
        val proven = first.then(A, named = true)
        assertEquals(true, proven.known(SSID)?.proven)
        assertEquals("missed once, found by name", true, proven.then(A).known(SSID)?.proven)
        assertNull(proven.known("FUJIFILM-X-T4"))
    }

    @Test
    fun `it follows the camera to another channel`() {
        val moved = null.then(A, named = true).then(A, named = true, frequency = 2462)
        assertEquals(KnownAccessPoint(A, 2462, proven = true), moved.known(SSID))
    }

    @Test
    fun `an address that is new each time is not used, until it stays`() {
        val changed = null.then(A, named = true).then(B)
        assertNull(changed.known(SSID))
        assertNull(changed.then(C).known(SSID))
        assertEquals(KnownAccessPoint(B, 2437, proven = false), changed.then(B).known(SSID))
    }

    private companion object {
        const val SSID = "FUJIFILM-X100V-1A2B"
        const val A = "aa:aa:aa:aa:aa:aa"
        const val B = "bb:bb:bb:bb:bb:bb"
        const val C = "cc:cc:cc:cc:cc:cc"
    }
}
