package dev.latent.camera.fake

import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.CameraOrientation
import dev.latent.camera.ConnectParams
import dev.latent.camera.ConnectStatus
import dev.latent.camera.DisconnectReason
import dev.latent.camera.FocusState
import dev.latent.camera.MediaInfo
import dev.latent.camera.MediaKind
import dev.latent.camera.SettingId
import dev.latent.camera.TransferProgress
import dev.latent.camera.readJpegHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import javax.imageio.ImageIO

@OptIn(ExperimentalCoroutinesApi::class)
class FakeCameraTest {
    private fun TestScope.connector(focusFailureRate: Float = 0f) = FakeCameraConnector(
        encoder = AwtJpegEncoder,
        dispatcher = StandardTestDispatcher(testScheduler),
        timeSource = testScheduler.timeSource,
        focusFailureRate = focusFailureRate,
    )

    private suspend fun FakeCameraConnector.open(
        viaBluetoothHandover: Boolean = true,
        onStatus: (ConnectStatus) -> Unit = {},
    ) = connect(
        sockets = { Socket() },
        params = ConnectParams(clientName = "test", clientGuid = ByteArray(16), viaBluetoothHandover = viaBluetoothHandover),
        onStatus = onStatus,
    )

    private fun decode(jpeg: ByteArray): BufferedImage = ImageIO.read(ByteArrayInputStream(jpeg))

    private fun BufferedImage.meanLuma(): Double {
        var sum = 0L
        for (y in 0 until height) for (x in 0 until width) {
            val c = getRGB(x, y)
            sum += (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
        }
        return sum / 3.0 / (width * height)
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("Expected ${T::class.simpleName}")
        error("unreachable")
    }

    @Test
    fun `connect reports every status in order`() = runTest {
        val seen = mutableListOf<ConnectStatus>()
        val camera = connector().open(viaBluetoothHandover = false, seen::add)
        assertEquals(ConnectStatus.entries, seen)
        seen.clear()
        val started = currentTime
        connector().open(onStatus = seen::add)
        assertEquals(ConnectStatus.entries - ConnectStatus.WaitingForCameraConfirmation, seen)
        assertEquals("as measured on the X100V", 1_500, currentTime - started)
        assertEquals(CameraMode.Idle, camera.mode.value)
    }

    @Test
    fun `gallery lists plausible files newest first`() = runTest {
        val gallery = connector().open().openGallery()
        val infos = gallery.handles().map { gallery.info(it) }

        assertEquals(240, infos.size)
        val times = infos.map { it.capturedAtMillis!! }
        assertEquals(times.sortedDescending(), times)
        assertTrue(infos.count { it.kind == MediaKind.Jpeg } > 200)
        assertTrue(infos.any { it.kind == MediaKind.Raw })
        assertTrue(infos.any { it.kind == MediaKind.Movie })
        assertTrue(infos.all { it.fileName.matches(Regex("DSCF\\d{4}\\.(JPG|RAF|MOV)")) })
        assertEquals("file names are unique", infos.size, infos.map { it.fileName }.toSet().size)
        assertTrue(infos.any { it.isPortrait() })
    }

    @Test
    fun `thumbnail and preview are real jpegs of the right shape`() = runTest {
        val gallery = connector().open().openGallery()
        val infos = gallery.handles().map { gallery.info(it) }.filter { it.kind == MediaKind.Jpeg }
        val landscape = infos.first { !it.isPortrait() }.handle
        val portrait = infos.first { it.isPortrait() }.handle

        decode(gallery.thumbnail(landscape)).let { assertEquals(640 to 427, it.width to it.height) }
        decode(gallery.thumbnail(portrait)).let { assertEquals(427 to 640, it.width to it.height) }
        decode(gallery.preview(landscape)).let { assertEquals(1600 to 1067, it.width to it.height) }
        assertFalse(gallery.thumbnail(infos[0].handle).contentEquals(gallery.thumbnail(infos[1].handle)))
    }

    @Test
    fun `most portrait photos are stored on their side, and some thumbnails do not say so`() = runTest {
        val gallery = connector().open().openGallery()
        val jpegs = gallery.handles().map { gallery.info(it) }.filter { it.kind == MediaKind.Jpeg }.take(80)
        val silent = mutableListOf<Int>()
        var tagged = 0
        for (info in jpegs) {
            val thumbnail = gallery.thumbnail(info.handle)
            val preview = gallery.preview(info.handle)
            val orientation = readJpegHeader(preview)!!.orientation ?: continue
            assertTrue(orientation == 6 || orientation == 8)
            assertFalse("the camera reports the stored size", info.isPortrait())
            assertEquals(640 to 427, decode(thumbnail).let { it.width to it.height })
            assertEquals(1600 to 1067, decode(preview).let { it.width to it.height })
            if (readJpegHeader(thumbnail)!!.orientation == null) silent += orientation
            else tagged++.also { assertEquals(orientation, readJpegHeader(thumbnail)!!.orientation) }
        }
        assertEquals("both ways of holding the camera", setOf(6, 8), silent.toSet())
        assertTrue(tagged > 0)
        assertTrue(jpegs.any { it.isPortrait() })
    }

    @Test
    fun `turning a stored picture gives the upright one`() {
        val scene = Scene(7)
        val upright = renderScene(scene, 20, 30, 0)
        for (orientation in listOf(6, 8)) {
            val stored = layOnSide(upright, 20, 30, orientation)
            for (y in 0 until 30) for (x in 0 until 20) {
                val (storedX, storedY) = if (orientation == 6) y to 19 - x else 29 - y to x
                assertEquals(upright[y * 20 + x], stored[storedY * 30 + storedX])
            }
        }
    }

    @Test
    fun `a photo taken with the camera on its side is stored that way and says so`() = runTest {
        val camera = connector().open()
        val remote = camera.openRemote()
        for ((held, exif) in listOf(CameraOrientation.TurnedRight to 6, CameraOrientation.TurnedLeft to 8)) {
            remote.turn(held)
            val handle = remote.capture().handle!!
            val preview = remote.lastCapturePreview()!!
            assertEquals(exif, readJpegHeader(preview)!!.orientation)
            assertEquals(1600 to 1067, decode(preview).let { it.width to it.height })
            // The same photo from the library.
            assertEquals(exif, readJpegHeader(camera.openGallery().preview(handle))!!.orientation)
            camera.openRemote()
        }
        remote.turn(CameraOrientation.Landscape)
        remote.capture()
        assertNull(readJpegHeader(remote.lastCapturePreview()!!)!!.orientation?.takeIf { it != 1 })
    }

    @Test
    fun `movies have no preview`() = runTest {
        val gallery = connector().open().openGallery()
        val movie = gallery.handles().first { gallery.info(it).kind == MediaKind.Movie }
        assertThrows<CameraException.Unsupported> { gallery.preview(movie) }
    }

    @Test
    fun `download streams a decodable jpeg of the advertised size at about 2 MB per second`() = runTest {
        val gallery = connector().open().openGallery()
        val info = gallery.handles().map { gallery.info(it) }.first { it.kind == MediaKind.Jpeg }
        val sink = ByteArrayOutputStream()
        val progress = mutableListOf<TransferProgress>()
        val started = currentTime

        gallery.download(info.handle, sink, progress::add)

        assertEquals(info.sizeBytes, sink.size().toLong())
        assertEquals(TransferProgress(info.sizeBytes!!, info.sizeBytes), progress.last())
        assertEquals(info.sizeBytes / 2_000.0, (currentTime - started).toDouble(), 50.0)
        assertNotNull(decode(sink.toByteArray()))
    }

    @Test
    fun `the original of a photo stored on its side says so and has the advertised size`() = runTest {
        val gallery = connector().open().openGallery()
        val info = gallery.handles().map { gallery.info(it) }
            .first { it.kind == MediaKind.Jpeg && readJpegHeader(gallery.preview(it.handle))!!.orientation != null }
        val sink = ByteArrayOutputStream()
        gallery.download(info.handle, sink)
        assertEquals(info.sizeBytes, sink.size().toLong())
        assertNotNull(readJpegHeader(sink.toByteArray())!!.orientation)
    }

    @Test
    fun `cancelling a download leaves the session usable`() = runTest {
        val gallery = connector().open().openGallery()
        val jpeg = gallery.handles().first { gallery.info(it).kind == MediaKind.Jpeg }
        val sink = ByteArrayOutputStream()
        val job = launch { gallery.download(jpeg, sink) }
        advanceTimeBy(1_000)
        job.cancel()
        job.join()

        val partial = sink.size()
        assertTrue(partial in 1 until gallery.info(jpeg).sizeBytes!!.toInt())
        assertNotNull(decode(gallery.thumbnail(jpeg)))
        assertEquals(partial, sink.size())
    }

    @Test
    fun `calls are serialised`() = runTest {
        val gallery = connector().open().openGallery()
        val handles = gallery.handles().take(10)
        val started = currentTime
        handles.map { async { gallery.thumbnail(it) } }.awaitAll()
        // Listing the card has just read the info of the newest.
        assertEquals(9 * 140 + 10 * 20L, currentTime - started)
    }

    @Test
    fun `padding lands on every size exactly`() {
        val jpeg = AwtJpegEncoder.encode(8, 8, IntArray(64) { -1 }, 80)
        for (extra in listOf(0, 4, 5, 65_537, 65_538, 65_540, 65_541, 131_075)) {
            val padded = jpeg.paddedTo(jpeg.size + extra)
            assertEquals(jpeg.size + extra, padded.size)
            assertEquals(8, decode(padded).width)
        }
    }

    @Test
    fun `remote exposes every setting and locks the physical dials`() = runTest {
        val remote = connector().open().openRemote()
        val settings = remote.settings.value
        assertEquals(SettingId.entries.toSet(), settings.keys)
        val readOnly = settings.values.filter { it.options.isEmpty() }.map { it.id }.toSet()
        assertEquals(setOf(SettingId.Aperture, SettingId.ExposureCompensation), readOnly)
        settings.values.forEach { setting ->
            assertEquals("${setting.id} raw codes", setting.options.size, setting.options.map { it.raw }.toSet().size)
        }

        assertThrows<CameraException.Rejected> { remote.set(SettingId.Aperture, X100VSettings.apertures.first()) }
        val iso = X100VSettings.isos.first { it.label == "800" }
        remote.set(SettingId.Iso, iso)
        assertEquals(iso, remote.settings.value[SettingId.Iso]?.current)
        assertThrows<CameraException.Rejected> { remote.set(SettingId.Iso, iso.copy(raw = 12)) }
    }

    @Test
    fun `live view runs at 20 fps and follows exposure compensation`() = runTest {
        val remote = connector().open().openRemote()
        val started = currentTime
        val frames = remote.liveView.take(21).toList()
        assertEquals(1_000, currentTime - started)
        assertFalse(frames.first().jpeg.contentEquals(frames.last().jpeg))

        val normal = decode(frames.last().jpeg).meanLuma()
        remote.turnDial(SettingId.ExposureCompensation, X100VSettings.exposureCompensations.first())
        val dark = decode(remote.liveView.first().jpeg).meanLuma()
        assertTrue("$dark should be well below $normal", dark < normal * 0.6)
    }

    @Test
    fun `capture adds a file and announces it`() = runTest {
        val camera = connector().open()
        val gallery = camera.openGallery()
        val before = gallery.handles()
        val announced = async { gallery.added.first() }
        runCurrent()

        val remote = camera.openRemote()
        assertNull(remote.lastCapturePreview())
        val started = currentTime
        val handle = remote.capture().handle
        assertEquals(600, currentTime - started)
        assertEquals(handle, announced.await())
        assertFalse(remote.status.value.busy)
        assertNotNull(decode(remote.lastCapturePreview()!!))

        assertEquals(listOf(handle) + before, camera.openGallery().handles())
    }

    @Test
    fun `half press goes through focusing to locked or failed`() = runTest {
        val remote = connector().open().openRemote()
        val press = async { remote.halfPress() }
        advanceTimeBy(100)
        assertEquals(FocusState.Focusing, remote.status.value.focus)
        assertTrue(press.await())
        assertEquals(FocusState.Locked, remote.status.value.focus)
        remote.releaseHalfPress()
        assertEquals(FocusState.Idle, remote.status.value.focus)

        val unlucky = connector(focusFailureRate = 1f).open().openRemote()
        assertFalse(unlucky.halfPress())
        assertEquals(FocusState.Failed, unlucky.status.value.focus)
    }

    @Test
    fun `movie recording ends with a new movie file`() = runTest {
        val camera = connector().open()
        val remote = camera.openRemote()
        remote.startMovie()
        assertTrue(remote.status.value.recordingMovie)
        assertThrows<CameraException.Rejected> { remote.capture() }
        remote.stopMovie()
        assertFalse(remote.status.value.recordingMovie)
        val gallery = camera.openGallery()
        assertEquals(MediaKind.Movie, gallery.info(gallery.handles().first()).kind)
    }

    @Test
    fun `leaving a mode invalidates its calls and close ends the session`() = runTest {
        val camera = connector().open()
        val gallery = camera.openGallery()
        camera.openRemote()
        assertThrows<CameraException.Rejected> { gallery.handles() }

        camera.close()
        camera.close()
        assertEquals(CameraMode.Closed, camera.mode.value)
        assertEquals(DisconnectReason.ClosedByApp, camera.disconnected.value)
        assertThrows<CameraException.Io> { camera.openGallery() }
    }

    @Test
    fun `the card survives a reconnect`() = runTest {
        val connector = connector()
        val first = connector.open()
        val handle = first.openRemote().capture().handle!!
        first.close()

        val gallery = connector.open().openGallery()
        assertEquals(handle, gallery.handles().first())
        assertArrayEquals(gallery.thumbnail(handle), gallery.thumbnail(handle))
    }

    @Test
    fun `the self-timer is announced and then counted`() = runTest {
        val remote = connector().open().openRemote()
        remote.set(SettingId.SelfTimer, X100VSettings.initial.getValue(SettingId.SelfTimer).options.first { it.raw == 2L })
        val taking = launch { remote.capture() }
        advanceTimeBy(1_000)
        assertEquals(2.seconds, remote.status.value.selfTimer)
        advanceTimeBy(1_100)
        assertNull(remote.status.value.selfTimer)
        assertTrue(remote.status.value.busy)
        taking.join()
    }
}

private fun MediaInfo.isPortrait() = (heightPx ?: 0) > (widthPx ?: 0)
