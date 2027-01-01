package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.CameraOrientation
import dev.latent.camera.CameraRemote
import dev.latent.camera.FocusState
import dev.latent.camera.SettingId
import dev.latent.camera.exifOrientation
import dev.latent.camera.jpegTurned
import java.time.LocalDateTime
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
        val handle = remote.capture().handle ?: remote.lastCaptureHandle()
        assertNull("focus is let go", server.focusLocked)
        assertFalse(remote.status.value.busy)
        assertArrayEquals(FakeFujiServer.jpeg(3000, 9), remote.lastCapturePreview())
        remote.status.first { it.shotsRemaining == 411 }
        val newest = camera.openGallery().handles().first()
        assertEquals(newest, handle)
        assertEquals("DSCF0002.JPG", camera.openGallery().info(newest).fileName)
    }

    @Test
    fun `captures in the older dialect`() = captures(bluetooth = false)

    @Test
    fun `captures in XApp`() = captures(bluetooth = true)

    @Test
    fun `captures on a camera that numbers its files in XApp`() {
        server.numbersFiles = true
        captures(bluetooth = true)
    }

    @Test
    fun `a capture the camera accepts but does not take is reported at once`() = test {
        val remote = connect(bluetooth = true).openRemote()
        server.failingCaptures = 1
        val started = TimeSource.Monotonic.markNow()
        assertThrows<CameraException.Rejected> { remote.capture() }
        assertTrue("took ${started.elapsedNow()}", started.elapsedNow() < 500.milliseconds)
        assertFalse(remote.status.value.busy)
        assertNull(remote.lastCapturePreview())
        remote.capture()
        assertArrayEquals(FakeFujiServer.jpeg(3000, 9), remote.lastCapturePreview())
    }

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
    fun `a capture returns before the camera has written the photo`() = test {
        val remote = connect(bluetooth = true).openRemote()
        // What was measured on an X100V: the preview comes 850 ms after the photo.
        server.writeTimeMs = 850
        val started = TimeSource.Monotonic.markNow()
        remote.capture()
        assertTrue("took ${started.elapsedNow()}", started.elapsedNow() < 400.milliseconds)
        assertFalse(remote.status.value.busy)
        remote.liveView.take(5).toList()
        remote.set(SettingId.Iso, remote.option(SettingId.Iso, "800"))
        assertTrue("live view and settings go on: ${started.elapsedNow()}", started.elapsedNow() < 800.milliseconds)
        assertEquals("not asked for before it is there", 0, server.sent(Op.GET_CAPTURE_PREVIEW))
    }

    @Test
    fun `the next photo waits for the preview of the last and no longer`() = test {
        addPhotos(1)
        val remote = connect(bluetooth = true).openRemote()
        server.writeTimeMs = 300
        val started = TimeSource.Monotonic.markNow()
        val handles = List(3) { remote.capture().handle ?: remote.lastCaptureHandle() }
        assertTrue("took ${started.elapsedNow()}", started.elapsedNow() < 1500.milliseconds)
        assertEquals(server.files.drop(1).map { it.id }, handles.map { it?.value })
        assertEquals(0, server.clashes)
        assertArrayEquals(FakeFujiServer.jpeg(3000, 9), remote.lastCapturePreview())
        assertEquals("each preview is fetched once", 3, server.sent(Op.GET_CAPTURE_PREVIEW))
    }

    @Test
    fun `a busy camera is asked again after a photo`() = test {
        val remote = connect().openRemote()
        remote.capture()
        server.busyAnswers = 2
        remote.capture()
        assertEquals(2, server.files.size)
    }

    @Test
    fun `shutter speed and aperture are read one by one if the camera does not list them`() = test {
        server.unlisted += listOf(Prop.SHUTTER_SPEED, Prop.F_NUMBER)
        val remote = connect().openRemote()
        assertFalse(SettingId.Aperture in remote.settings.value)
        val settings = remote.settings.first { SettingId.Aperture in it && SettingId.ShutterSpeed in it }
        assertEquals("f/2.8", settings.getValue(SettingId.Aperture).current?.label)
        assertTrue("read-only", settings.getValue(SettingId.Aperture).options.isEmpty())
        server.turnDial(Prop.F_NUMBER, 400)
        remote.settings.first { it[SettingId.Aperture]?.current?.label == "f/4" }
    }

    @Test
    fun `a camera that never sends previews is not asked for ever`() = test {
        server.ignored += Op.GET_CAPTURE_PREVIEW
        val remote = connect().openRemote()
        repeat(4) {
            remote.capture()
            assertNull(remote.lastCapturePreview())
        }
        assertEquals(2, server.sent(Op.GET_CAPTURE_PREVIEW))
    }

    @Test
    fun `the shots remaining will do when events are missing`() = test {
        server.announcesPreview = false
        server.announcesFile = false
        val remote = connect().openRemote()
        val started = TimeSource.Monotonic.markNow()
        remote.capture()
        assertTrue(started.elapsedNow() < 700.milliseconds)
        assertTrue(timings.any { "shots remaining" in it })
    }

    @Test
    fun `a camera that gives no sign at all holds nothing up for long`() = test {
        server.announcesPreview = false
        server.announcesFile = false
        server.countsShots = false
        val remote = connect().openRemote()
        val started = TimeSource.Monotonic.markNow()
        remote.capture()
        assertTrue("took ${started.elapsedNow()}", started.elapsedNow() < 1500.milliseconds)
    }

    @Test
    fun `live view comes back when its connection drops`() = test {
        val camera = connect()
        val remote = camera.openRemote()
        remote.liveView.first()
        server.dropLiveView()
        while (trace.count { it.startsWith("live view: connected") } < 2) delay(10)
        remote.liveView.first()
        assertNull(camera.disconnected.value)
    }

    private fun candidates(what: String) = trace.filter { it.startsWith("orientation candidate $what=") }.map { it.substringAfter('=') }

    @Test
    fun `frames that say how the camera is held set the orientation, once they have said turned`() = test {
        val remote = connect().openRemote()
        remote.liveView.first()
        server.frameExif = jpegTurned(1)
        while ("1" !in candidates("live-view EXIF")) delay(10)
        assertNull("may be what it always says", remote.status.value.orientation)
        server.frameExif = jpegTurned(8)
        remote.status.first { it.orientation == CameraOrientation.TurnedLeft }
        server.frameExif = jpegTurned(1)
        remote.status.first { it.orientation == CameraOrientation.Landscape }
        assertEquals(listOf("null", "1", "8", "1"), candidates("live-view EXIF"))
    }

    @Test
    fun `a rotation the camera only tells when asked is followed, and each change is logged`() = test {
        server.props[Prop.DETECT_IMAGE_ROTATION] = 2 to 1L
        val remote = connect().openRemote()
        while (candidates("D109").isEmpty()) delay(10)
        assertNull(remote.status.value.orientation)
        server.turnDial(Prop.DETECT_IMAGE_ROTATION, 6)
        remote.status.first { it.orientation == CameraOrientation.TurnedRight }
        server.turnDial(Prop.DETECT_IMAGE_ROTATION, 1)
        remote.status.first { it.orientation == CameraOrientation.Landscape }
        assertEquals(listOf("1", "6", "1"), candidates("D109"))
        // Listed all the time and unexplained, so logged too; ISO is neither.
        assertEquals(listOf("3020705"), candidates("D17C"))
        assertTrue(candidates("D02A").isEmpty())
    }

    @Test
    fun `a value the camera refuses or ignores is asked for once`() = test {
        val remote = connect().openRemote()
        remote.liveView.first()
        delay(1_500)
        for (code in OrientationWatch.POLLED) assertEquals(1, server.operations.count { it.startsWith("${hex(Op.GET_PROP)} ${hex(code)}") })
    }

    @Test
    fun `shutter speed and aperture are found under their other codes`() = test {
        server.unlisted += listOf(Prop.SHUTTER_SPEED, Prop.F_NUMBER)
        server.props -= listOf(Prop.SHUTTER_SPEED, Prop.F_NUMBER)
        server.props[Prop.EXPOSURE_TIME] = 4 to 7812L
        server.props[Prop.APERTURE_STEPS] = 2 to 24L
        val remote = connect().openRemote()
        val settings = remote.settings.first { SettingId.Aperture in it && SettingId.ShutterSpeed in it }
        assertEquals("1/125", settings.getValue(SettingId.ShutterSpeed).current?.label)
        assertEquals("f/4", settings.getValue(SettingId.Aperture).current?.label)
        assertTrue("read-only", settings.values.filter { it.id == SettingId.Aperture || it.id == SettingId.ShutterSpeed }.all { it.options.isEmpty() })
    }

    @Test
    fun `the new file tells how the camera was held if its preview does not`() = test {
        server.readsFilesInRemote = true
        server.captureKeywords = "Orientation:6"
        val remote = connect(bluetooth = true).openRemote()
        remote.capture()
        remote.lastCapturePreview()
        assertEquals(CameraOrientation.TurnedRight, remote.lastCaptureOrientation())

        server.captureKeywords = ""
        remote.capture()
        remote.lastCapturePreview()
        assertEquals("from the start of the file", CameraOrientation.TurnedLeft, remote.lastCaptureOrientation())

        // The id was that of some other file.
        server.captureDate = LocalDateTime.now().minusDays(3)
        server.captureKeywords = "Orientation:6"
        remote.capture()
        remote.lastCapturePreview()
        assertNull(remote.lastCaptureOrientation())
    }

    @Test
    fun `a camera that keeps its files to itself in remote mode is asked once`() = test {
        val remote = connect(bluetooth = true).openRemote()
        server.previewExif = jpegTurned(6)
        val before = server.sent(Op.GET_OBJECT_INFO)
        repeat(2) {
            remote.capture()
            assertEquals(6, exifOrientation(remote.lastCapturePreview()!!))
            assertNull(remote.lastCaptureOrientation())
        }
        assertEquals(1, server.sent(Op.GET_OBJECT_INFO) - before)
        assertEquals(listOf("6", "6"), candidates("photo preview EXIF"))
        remote.halfPress()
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

    @Test
    fun `a recording whose start was cancelled is still ended`() = test {
        val camera = connect()
        val remote = camera.openRemote()
        server.movieStartDelayMs = 200
        val starting = launch { remote.startMovie() }
        while (!server.recording) delay(5)
        starting.cancelAndJoin()
        assertTrue(remote.status.value.recordingMovie)
        camera.openGallery()
        assertFalse(server.recording)
    }

    @Test
    fun `a second photo that fails for coming too soon is tried again`() = test {
        addPhotos(1)
        val remote = connect(bluetooth = true).openRemote()
        server.recoveryMs = 100
        repeat(2) { remote.capture() }
        assertEquals(3, server.files.size)
        assertEquals(2, server.sent(Op.INITIATE_CAPTURE) - 1)
        assertTrue(timings.any { "trying again" in it && "device error 4" in it })
        assertEquals(410, server.value(Prop.SHOTS_REMAINING))
    }

    @Test
    fun `a second photo that keeps failing is reported after two tries`() = test {
        val remote = connect().openRemote()
        remote.capture()
        server.failingCaptures = 5
        assertThrows<CameraException.Rejected> { remote.capture() }
        assertEquals(3, server.sent(Op.INITIATE_CAPTURE))
        assertFalse(remote.status.value.busy)
    }

    @Test
    fun `the status tells while the self-timer runs`() = test {
        server.props[Prop.SELF_TIMER] = 2 to 1L
        // Gives no sign of the photo, so that the capture takes a while.
        server.announcesPreview = false
        server.announcesFile = false
        server.countsShots = false
        val remote = connect().openRemote()
        val taking = launch { remote.capture() }
        assertEquals(1.seconds, remote.status.first { it.selfTimer != null }.selfTimer)
        taking.join()
        assertNull(remote.status.value.selfTimer)
    }

    @Test
    fun `what the camera says about its live view is asked for once per connection`() = test {
        server.props[Prop.LIVE_VIEW_SIZE] = 2 to 2L
        val camera = connect(bluetooth = true)
        fun asked(code: Int) = server.operations.count { it == "${hex(Op.GET_PROP)} ${hex(code)}" }
        camera.openRemote()
        while (timings.count { "live view offer" in it } < 4) delay(10)
        assertTrue(timings.any { "size D174 is 02 00" in it })
        assertTrue(timings.any { "quality D173 is not known" in it })
        camera.openGallery()
        camera.openRemote()
        delay(800)
        assertEquals(1, asked(Prop.LIVE_VIEW_SIZE))
        assertEquals("nor is anything else it did not know", 1, asked(Prop.DETECT_IMAGE_ROTATION))
        assertTrue("and never set", server.operations.none { it.startsWith("${hex(Op.SET_PROP)} D17") })
    }
}
