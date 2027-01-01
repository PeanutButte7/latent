package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.DisconnectReason
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiLifecycleTest : FujiCameraTestBase() {
    private fun switches(bluetooth: Boolean) = test {
        addPhotos(2)
        val camera = connect(bluetooth)
        repeat(3) {
            val gallery = camera.openGallery()
            assertSame(gallery, camera.openGallery())
            gallery.thumbnail(gallery.handles().first())
            val remote = camera.openRemote()
            assertSame(remote, camera.openRemote())
            remote.liveView.first()
            assertThrows<CameraException.Rejected> { gallery.handles() }
            camera.openGallery()
            assertThrows<CameraException.Rejected> { remote.capture() }
            assertThrows<CameraException.Rejected> { gallery.handles() }
        }
        assertEquals("the side ports are opened once", 1, trace.count { it.startsWith("live view: connected") })
        assertNull(camera.disconnected.value)
    }

    @Test
    fun `switches back and forth in the older dialect`() = switches(bluetooth = false)

    @Test
    fun `switches back and forth in XApp`() = switches(bluetooth = true)

    @Test
    fun `a failed switch can be repeated`() = test {
        val camera = connect()
        server.refusals[Op.INITIATE_OPEN_CAPTURE] = 0x2002
        assertThrows<CameraException.Rejected> { camera.openRemote() }
        assertEquals(CameraMode.Idle, camera.mode.value)
        server.refusals.clear()
        camera.openRemote().liveView.first()
        assertEquals(CameraMode.Remote, camera.mode.value)
    }

    @Test
    fun `closing says goodbye and is idempotent`() = test {
        val camera = connect()
        val remote = camera.openRemote()
        camera.close()
        camera.close()
        assertEquals(DisconnectReason.ClosedByApp, camera.disconnected.value)
        assertEquals(CameraMode.Closed, camera.mode.value)
        while (!server.goodbyeSeen) delay(10)
        assertTrue(server.sessionClosed)
        assertFalse(server.remoteOpen)
        assertThrows<CameraException.Io> { remote.halfPress() }
        assertThrows<CameraException.Io> { camera.openGallery() }
    }

    @Test
    fun `closing interrupts a download`() = test {
        addPhotos(1, size = 40_000_000)
        server.chunkDelayMs = 100
        val camera = connect()
        val gallery = camera.openGallery()
        val handle = gallery.handles().single()
        val started = CompletableDeferred<Unit>()
        val download = async { runCatching { gallery.download(handle, ByteArrayOutputStream()) { started.complete(Unit) } } }
        started.await()
        withTimeout(2.seconds) { camera.close() }
        assertTrue(download.await().exceptionOrNull() is CameraException.Io)
        while (!server.goodbyeSeen) delay(10)
    }

    @Test
    fun `closing does not wait for a camera that has gone silent`() = test {
        val camera = connect()
        server.ignored += listOf(Op.GET_PROP, Op.CLOSE_SESSION)
        withTimeout(2.seconds) { camera.close() }
        assertEquals(CameraMode.Closed, camera.mode.value)
    }

    @Test
    fun `closing remote mode on a camera that goes away does not crash the app`() = test {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val camera = connect()
            camera.openRemote()
            server.ignored += Op.TERMINATE_OPEN_CAPTURE
            val terminated = server.sent(Op.TERMINATE_OPEN_CAPTURE)
            val closing = launch { camera.close() }
            while (server.sent(Op.TERMINATE_OPEN_CAPTURE) == terminated) delay(5)
            server.dropConnections()
            closing.join()
            delay(200)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertEquals(emptyList<Throwable>(), uncaught)
    }

    @Test
    fun `a dropped connection is noticed without any request`() = test {
        val camera = connect()
        val gallery = camera.openGallery()
        server.dropConnections()
        assertEquals(DisconnectReason.ClosedByCamera, camera.disconnected.first { it != null })
        camera.mode.first { it == CameraMode.Closed }
        assertThrows<CameraException.Io> { gallery.handles() }
        camera.close()
        assertEquals(DisconnectReason.ClosedByCamera, camera.disconnected.value)
    }

    @Test
    fun `a camera that stops answering is a failed connection`() = test {
        val camera = connect()
        server.ignored += Op.GET_PROP
        assertTrue(camera.disconnected.first { it != null } is DisconnectReason.Failed)
    }

    @Test
    fun `one unanswered request does not end the session`() = test {
        addPhotos(1)
        val camera = connect()
        val gallery = camera.openGallery()
        server.ignoredOnce[Op.GET_PROP] = 1
        while (server.ignoredOnce[Op.GET_PROP] != 0) delay(10)
        assertEquals(1, gallery.handles().size)
        assertNull(camera.disconnected.value)
    }

    @Test
    fun `losing the connection interrupts a capture`() = test {
        val camera = connect()
        val remote = camera.openRemote()
        server.ignored += Op.INITIATE_CAPTURE
        val capture = async { runCatching { remote.capture() } }
        while (server.sent(Op.INITIATE_CAPTURE) == 0) delay(5)
        server.dropConnections()
        assertTrue(capture.await().exceptionOrNull() is CameraException.Io)
    }

    @Test
    fun `the trace has operations and values but no image data`() = test {
        addPhotos(1, size = 100_000)
        val gallery = connect().openGallery()
        gallery.download(gallery.handles().single(), ByteArrayOutputStream())
        assertTrue(trace.any { it.contains("SetProp(1016) DF01 = 0x5 (2b) -> OK") })
        assertTrue(trace.any { it.startsWith("events: ") && "DF00=6" in it })
        assertTrue(trace.any { it.startsWith("GetPartialObject") && it.endsWith("100000 bytes") })
        assertTrue(trace.none { "ff d8 ff" in it })
        assertTrue(trace.all { it.length < 7000 })
    }
}
