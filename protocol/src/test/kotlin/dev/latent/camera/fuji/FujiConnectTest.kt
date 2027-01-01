package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.ConnectStatus
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiConnectTest : FujiCameraTestBase() {
    @Test
    fun `connects like the older app and ends up browsing`() = test {
        val camera = connect()
        assertEquals("X100V", camera.info.name)
        assertEquals("X100V", camera.info.model)
        assertTrue(camera.info.supportsRemote)
        assertEquals(CameraMode.Gallery, camera.mode.value)
        assertEquals(ClientState.REMOTE_GALLERY, server.clientState)
        assertEquals(
            listOf(ConnectStatus.OpeningSocket, ConnectStatus.Handshake, ConnectStatus.ConfiguringSession, ConnectStatus.Ready),
            statuses,
        )
        assertArrayEquals(guid, server.seenGuids.single())
        assertFalse(server.remoteOpen)
    }

    @Test
    fun `connects like XApp after a Bluetooth handover`() = test {
        val camera = connect(bluetooth = true)
        assertEquals(CameraMode.Gallery, camera.mode.value)
        assertEquals(ClientState.XAPP_GALLERY, server.clientState)
    }

    @Test
    fun `older firmware gets the older sequence even after a handover`() = test {
        server.remoteVersion = 0x20006
        connect(bluetooth = true)
        assertEquals(ClientState.REMOTE_GALLERY, server.clientState)
    }

    @Test
    fun `falls back to the other sequence when the camera refuses one`() = test {
        server.rejectClientState = setOf(ClientState.XAPP_GALLERY)
        connect(bluetooth = true)
        assertEquals(ClientState.REMOTE_GALLERY, server.clientState)
    }

    @Test
    fun `waits for the photographer to confirm`() = test {
        server.pollsUntilAccess = 8
        connect()
        assertEquals(
            listOf(
                ConnectStatus.OpeningSocket, ConnectStatus.Handshake, ConnectStatus.WaitingForCameraConfirmation,
                ConnectStatus.ConfiguringSession, ConnectStatus.Ready,
            ),
            statuses,
        )
    }

    @Test
    fun `reports a prompt that holds up the mode change`() = test {
        server.clientStateDelayMs = 300
        connect()
        assertTrue(ConnectStatus.WaitingForCameraConfirmation in statuses)
        assertEquals(ConnectStatus.Ready, statuses.last())
    }

    @Test
    fun `declining on the camera is a refusal`() = test {
        server.pollsUntilAccess = 3
        server.declineAccess = true
        assertThrows<CameraException.Refused> { connect() }
    }

    @Test
    fun `confirmation that never comes is a refusal`() = test {
        server.pollsUntilAccess = Int.MAX_VALUE
        assertThrows<CameraException.Refused> { connect() }
    }

    @Test
    fun `refusing both sequences is a refusal`() = test {
        server.rejectClientState = setOf(ClientState.XAPP_GALLERY, ClientState.REMOTE)
        assertThrows<CameraException.Refused> { connect() }
    }

    @Test
    fun `busy during the handshake is retried`() = test {
        server.handshakeFailures.addAll(listOf(Rc.DEVICE_BUSY, Rc.DEVICE_BUSY))
        connect()
        assertEquals(3, server.seenGuids.size)
        assertTrue(ConnectStatus.WaitingForCameraConfirmation in statuses)
    }

    @Test
    fun `an unknown client id is retried with the known prefix, then refused`() = test {
        server.handshakeFailures.addAll(listOf(1, 1))
        assertThrows<CameraException.Refused> { connect() }
        assertArrayEquals(guid, server.seenGuids[0])
        assertEquals(0xAD.toByte(), server.seenGuids[1][0])
        assertArrayEquals(guid.copyOfRange(12, 16), server.seenGuids[1].copyOfRange(12, 16))
    }

    @Test
    fun `an unreachable camera is an IO error`() = test {
        // Bound but not listening, so the port refuses and no other test's server can be given it meanwhile.
        Socket().use { held ->
            held.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            assertThrows<CameraException.Io> { connect(port = held.localPort) }
        }
    }

    @Test
    fun `connecting can be cancelled while waiting for confirmation`() = test {
        server.pollsUntilAccess = Int.MAX_VALUE
        val job = launch { connect() }
        while (ConnectStatus.WaitingForCameraConfirmation !in statuses) delay(10)
        withTimeout(1.seconds) { job.cancelAndJoin() }
        // Else it would keep its access point up, and not answer over Bluetooth.
        withTimeout(1.seconds) { while (!server.goodbyeSeen) delay(10) }
        assertTrue(server.sessionClosed)
    }

    @Test
    fun `a camera without remote control can still be browsed`() = test {
        server.remoteVersion = null
        addPhotos(2)
        val camera = connect()
        assertFalse(camera.info.supportsRemote)
        assertEquals(2, camera.openGallery().handles().size)
        assertThrows<CameraException.Unsupported> { camera.openRemote() }
    }
}
