package dev.rangefinder.link.real

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraHostTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    @Test
    fun `the usual address is used where it can be reached`() {
        assertEquals("192.168.0.1", cameraHost(listOf(ip("192.168.0.21") to 24), ip("192.168.0.1"), null))
        // As an X100V does it.
        val seen = listOf(ip("fe80::98c0:2ff:fe54:c84") to 64, ip("192.168.152.2") to 16)
        assertEquals("192.168.0.1", cameraHost(seen, ip("192.168.152.1"), null))
        assertEquals("192.168.0.1", cameraHost(emptyList(), null, null))
    }

    @Test
    fun `elsewhere it is whoever runs the network`() {
        val local = listOf(ip("10.0.0.5") to 24)
        assertEquals("10.0.0.1", cameraHost(local, ip("10.0.0.1"), ip("10.0.0.254")))
        assertEquals("10.0.0.254", cameraHost(local, null, ip("10.0.0.254")))
        assertEquals("192.168.0.1", cameraHost(local, null, null))
    }
}
