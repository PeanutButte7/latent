package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.CameraRemote
import dev.rangefinder.camera.FocusState
import dev.rangefinder.camera.SettingId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiRemoteTest : FujiCameraTestBase() {
    private fun entersRemote(bluetooth: Boolean) = test {
        val camera = connect(bluetooth)
        val remote = camera.openRemote()
        assertEquals(CameraMode.Remote, camera.mode.value)
        assertTrue(server.remoteOpen)
        val frames = remote.liveView.take(3).toList()
        frames.forEach { assertEquals(2000, it.jpeg.size) }
        assertEquals(80, remote.status.value.batteryPercent)
        assertEquals(412, remote.status.value.shotsRemaining)
    }

    @Test
    fun `live view and status in the older dialect`() = entersRemote(bluetooth = false)

    @Test
    fun `live view and status in XApp`() = entersRemote(bluetooth = true)

    private fun CameraRemote.current(id: SettingId) = settings.value[id]?.current?.label
    private fun CameraRemote.labels(id: SettingId) = settings.value.getValue(id).options.map { it.label }
    private fun CameraRemote.option(id: SettingId, label: String) = settings.value.getValue(id).options.first { it.label == label }

    @Test
    fun `settings come from the camera's descriptors`() = test {
        val remote = connect().openRemote()
        assertEquals("400", remote.current(SettingId.Iso))
        assertEquals(listOf("Auto (max 3200)", "200", "400", "800", "1600"), remote.labels(SettingId.Iso))
        assertEquals("1/250", remote.current(SettingId.ShutterSpeed))
        assertTrue("no list of values means read-only", remote.labels(SettingId.ShutterSpeed).isEmpty())
        assertTrue("nor does a single value leave a choice", remote.labels(SettingId.ExposureCompensation).isEmpty())
        assertEquals("f/2.8", remote.current(SettingId.Aperture))
        assertEquals("Provia / Standard", remote.current(SettingId.FilmSimulation))
        assertFalse(SettingId.DriveMode in remote.settings.value)
    }

    @Test
    fun `setting a value reaches the camera`() = test {
        val remote = connect().openRemote()
        remote.set(SettingId.FilmSimulation, remote.option(SettingId.FilmSimulation, "Classic Chrome"))
        assertEquals(11L, server.value(Prop.FILM_SIMULATION))
        assertEquals("Classic Chrome", remote.current(SettingId.FilmSimulation))
        remote.set(SettingId.Iso, remote.option(SettingId.Iso, "Auto (max 3200)"))
        assertEquals(0x80000C80L, server.value(Prop.ISO))
    }

    @Test
    fun `a value the camera rejects leaves the setting alone`() = test {
        val remote = connect().openRemote()
        server.propRefusals[Prop.WHITE_BALANCE] = Rc.INVALID_PROP_VALUE
        val refusal = assertThrows<CameraException.Rejected> {
            remote.set(SettingId.WhiteBalance, remote.option(SettingId.WhiteBalance, "Shade"))
        }
        assertEquals(Rc.INVALID_PROP_VALUE, refusal.responseCode)
        assertEquals("Auto", remote.current(SettingId.WhiteBalance))
        assertThrows<CameraException.Rejected> {
            remote.set(SettingId.ShutterSpeed, remote.settings.value.getValue(SettingId.ShutterSpeed).current!!)
        }
    }

    @Test
    fun `aperture is stepped when it cannot be set directly`() = test {
        val remote = connect().openRemote()
        server.propRefusals[Prop.F_NUMBER] = Rc.ACCESS_DENIED
        remote.set(SettingId.Aperture, remote.option(SettingId.Aperture, "f/4"))
        assertEquals(400L, server.value(Prop.F_NUMBER))
        remote.set(SettingId.Aperture, remote.option(SettingId.Aperture, "f/2"))
        assertEquals(200L, server.value(Prop.F_NUMBER))
    }

    @Test
    fun `dials turned on the camera show up, and change what can be set`() = test {
        val remote = connect().openRemote()
        server.turnDial(Prop.ISO, 1600)
        remote.settings.first { it.getValue(SettingId.Iso).current?.label == "1600" }
        assertTrue(remote.labels(SettingId.Aperture).isNotEmpty())
        server.turnDial(Prop.EXPOSURE_MODE, 4)
        remote.settings.first { it.getValue(SettingId.Aperture).options.isEmpty() }
        assertEquals("Shutter priority", remote.current(SettingId.ExposureMode))
    }

    @Test
    fun `tap to focus moves the point`() = test {
        val remote = connect().openRemote()
        remote.focusAt(0f, 1f)
        assertEquals(0x03020109, server.focusLocked)
        assertEquals(FocusState.Locked, remote.status.value.focus)
        server.focusResult = 3
        remote.focusAt(0.99f, 0f)
        assertEquals(FocusState.Failed, remote.status.value.focus)
        assertNull("a failed attempt is not held", server.focusLocked)
    }

    @Test
    fun `half-press holds until released`() = test {
        val remote = connect().openRemote()
        assertTrue(remote.halfPress())
        assertEquals("uses the current point", 0x03020705, server.focusLocked)
        remote.releaseHalfPress()
        assertNull(server.focusLocked)
        assertEquals(FocusState.Idle, remote.status.value.focus)
        server.focusResult = 0
        assertFalse(remote.halfPress())
        server.refusals[Op.LOCK_S1] = 0x2002
        assertFalse(remote.halfPress())
    }

    @Test
    fun `the ambiguous focus status counts as locked until a clear one was seen`() = test {
        val remote = connect().openRemote()
        server.focusResult = 1
        assertTrue(remote.halfPress())
        server.focusResult = 2
        assertTrue(remote.halfPress())
        server.focusResult = 1
        assertFalse(remote.halfPress())
    }

    private fun captures(bluetooth: Boolean) = test {
        addPhotos(1)
        val camera = connect(bluetooth)
        val remote = camera.openRemote()
        assertNull(remote.lastCapturePreview())
        remote.halfPress()
        val result = remote.capture()
        assertNull("focus is let go", server.focusLocked)
        assertFalse(remote.status.value.busy)
        assertArrayEquals(FakeFujiServer.jpeg(3000, 9), remote.lastCapturePreview())
        remote.status.first { it.shotsRemaining == 411 }
        val newest = camera.openGallery().handles().first()
        // Numbered objects are not named in the event, so the handle is unknown there.
        assertEquals(if (bluetooth) newest else null, result.handle)
        assertEquals("DSCF0002.JPG", camera.openGallery().info(newest).fileName)
    }

    @Test
    fun `captures in the older dialect`() = captures(bluetooth = false)

    @Test
    fun `captures in XApp`() = captures(bluetooth = true)

    @Test
    fun `a capture the camera refuses is reported and the next one works`() = test {
        val remote = connect().openRemote()
        server.focusResult = 3
        assertThrows<CameraException.Rejected> { remote.capture() }
        assertFalse(remote.status.value.busy)
        server.focusResult = 2
        remote.capture()
    }

    @Test
    fun `movie start and stop`() = test {
        val camera = connect()
        val remote = camera.openRemote()
        remote.stopMovie()
        assertEquals(0, server.sent(Op.STOP_MOVIE))
        remote.startMovie()
        assertTrue(server.recording && remote.status.value.recordingMovie)
        assertThrows<CameraException.Rejected> { remote.capture() }
        remote.stopMovie()
        assertFalse(server.recording || remote.status.value.recordingMovie)
        remote.startMovie()
        camera.openGallery()
        assertFalse("leaving remote mode ends the recording", server.recording)
    }
}
