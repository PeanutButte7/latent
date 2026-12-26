package dev.rangefinder.link

import dev.rangefinder.camera.CameraException
import dev.rangefinder.link.real.isRefusedByPhone
import java.net.ConnectException
import java.net.SocketException
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class RefusedByPhoneTest {
    @Test
    fun `a socket Android would not bind to the camera's network is the phone's doing`() {
        // As logged on a Pixel 7 Pro with an always-on VPN that blocks connections without it.
        val cause = SocketException("Binding socket to network 164 failed: EPERM (Operation not permitted)")
        assertTrue(CameraException.Io("Cannot reach the camera", cause).isRefusedByPhone())
    }

    @Test
    fun `a camera that does not answer is not`() {
        val cause = ConnectException("failed to connect to /192.168.0.1 (port 55740): ETIMEDOUT")
        assertFalse(CameraException.Io("Cannot reach the camera", cause).isRefusedByPhone())
    }
}
