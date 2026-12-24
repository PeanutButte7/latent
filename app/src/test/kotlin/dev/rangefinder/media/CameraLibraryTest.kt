package dev.rangefinder.media

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CameraLibraryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `lists the card, learns every file, and remembers it for next time`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        media.connect()
        val state = media.library.state.value
        assertEquals(LibraryPhase.Live, state.phase)
        assertEquals(12, state.items.size)
        assertEquals(state.items.sortedByDescending { it.id }, state.items)
        runCurrent()
        assertEquals(media.files().map { it.info }, media.snapshots.saved.values.single())
    }

    @Test
    fun `a gallery refused once opens without a message, refused twice says so`() = runTest {
        for ((refusals, message) in listOf(1 to false, 2 to true)) {
            val media = MediaHarness(this, folder.newFile())
            media.galleryRefusals = refusals
            val phases = mutableListOf<LibraryPhase>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                media.library.state.collect { phases += it.phase }
            }
            media.library.onScreenResumed()
            media.link.openWifi()
            media.library.state.first { it.phase == LibraryPhase.Live }
            assertEquals(message, LibraryPhase.OpenFailed in phases)
        }
    }

    @Test
    fun `nothing is fetched twice, even after reconnecting`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val camera = media.connect()
        val item = media.library.state.value.items.first { it.file.value?.info?.kind == MediaKind.Jpeg }
        media.library.load(item, Rendition.Preview, RequestPriority.Viewer)

        camera.disconnect(DisconnectReason.ClosedByCamera)
        media.library.state.first { it.phase == LibraryPhase.Offline }
        val before = currentTime
        assertSame(item, media.library.state.value.items.first { it.id == item.id })
        assertArrayEquals(ByteArray(4), media.library.load(item, Rendition.Preview, RequestPriority.Viewer))
        assertEquals(before, currentTime)
    }

    @Test
    fun `a cell waiting for its image gets it after a reconnect`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val camera = media.connect()
        val item = media.library.state.value.items.first { it.file.value?.info?.kind == MediaKind.Jpeg }
        camera.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
        media.library.state.first { it.phase == LibraryPhase.Offline }

        val waiting = async { media.library.load(item, Rendition.Preview, RequestPriority.VisiblePreview) }
        advanceTimeBy(10_000)
        assertFalse(waiting.isCompleted)
        media.link.openWifi()
        assertEquals(4, waiting.await().size)
    }

    @Test
    fun `new shots appear first, and Remote is not disturbed while no library screen is open`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val camera = media.connect()
        media.library.onScreenPaused()
        val shot = camera.openRemote().capture().handle!!
        advanceTimeBy(20_000)
        assertEquals(dev.rangefinder.camera.CameraMode.Remote, camera.mode.value)
        assertEquals(LibraryPhase.RemoteInUse, media.library.state.value.phase)

        media.library.onScreenResumed()
        val state = media.library.state.first { it.phase == LibraryPhase.Live }
        assertEquals(shot, state.items.first().handle)
    }

    @Test
    fun `movies have no preview and say so without asking the camera`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 27)
        media.connect()
        val movie = media.library.state.value.items.first { it.file.value?.info?.kind == MediaKind.Movie }
        val before = currentTime
        val error = runCatching { media.library.load(movie, Rendition.Preview, RequestPriority.Viewer) }
        assertTrue(error.exceptionOrNull() is CameraException.Unsupported)
        assertEquals(before, currentTime)
    }
}
