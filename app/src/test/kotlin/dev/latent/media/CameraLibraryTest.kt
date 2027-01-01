package dev.latent.media

import dev.latent.camera.CameraException
import dev.latent.camera.DisconnectReason
import dev.latent.camera.MediaKind
import dev.latent.camera.isTurned
import dev.latent.camera.readJpegHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import org.junit.Assert.assertNull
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
        assertTrue("an empty one would mean an empty card", state.restored)
        assertEquals(12, state.items.size)
        assertEquals(state.items.sortedByDescending { it.id }, state.items)
        runCurrent()
        assertEquals(media.files().map { it.info }, media.snapshots.saved.values.single())
    }

    @Test
    fun `an empty list only counts once the one from last time was read`() = runTest {
        val before = MediaHarness(this, folder.newFile())
        before.connect()
        runCurrent()

        val media = MediaHarness(this, folder.newFile(), snapshots = before.snapshots)
        assertFalse(media.library.state.value.restored)
        val restored = media.library.state.first { it.restored }
        assertEquals(12, restored.items.size)

        media.link.forget()
        runCurrent()
        assertTrue(media.library.state.value.restored)
        assertTrue(media.library.state.value.items.isEmpty())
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
        val preview = media.library.load(item, Rendition.Preview, RequestPriority.Viewer)

        camera.disconnect(DisconnectReason.ClosedByCamera)
        media.library.state.first { it.phase == LibraryPhase.Offline }
        val before = currentTime
        assertSame(item, media.library.state.value.items.first { it.id == item.id })
        assertArrayEquals(preview, media.library.load(item, Rendition.Preview, RequestPriority.Viewer))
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
        assertEquals(1600, readJpegHeader(waiting.await())!!.run { maxOf(width, height) })
    }

    @Test
    fun `new shots appear first, and Remote is not disturbed while no library screen is open`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val camera = media.connect()
        media.library.onScreenPaused()
        val shot = camera.openRemote().capture().handle!!
        advanceTimeBy(20_000)
        assertEquals(dev.latent.camera.CameraMode.Remote, camera.mode.value)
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

    private fun MediaHarness.jpegs() =
        library.state.value.items.filter { it.file.value?.info?.kind == MediaKind.Jpeg }

    private fun isPortrait(jpeg: ByteArray) = readJpegHeader(jpeg)!!.let {
        if (isTurned(it.orientation ?: 1)) it.width > it.height else it.height > it.width
    }

    @Test
    fun `a thumbnail on its side is only trusted once the preview told how to turn it`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40)
        media.connect()
        val silent = media.jpegs().filter { it.shape.value == null }
        assertTrue(silent.isNotEmpty())
        assertTrue("some do tell", media.jpegs().any { it.shape.value?.isPortrait == true })
        silent.forEach { media.library.load(it, Rendition.Preview, RequestPriority.Viewer) }
        assertTrue(silent.any { it.shape.value!!.isPortrait })
        assertTrue(silent.any { !it.shape.value!!.isPortrait })
        for (item in media.jpegs()) {
            val thumbnail = media.library.load(item, Rendition.Thumbnail, RequestPriority.Viewer)
            assertEquals(item.shape.value!!.isPortrait, isPortrait(thumbnail))
        }
    }

    @Test
    fun `the next visit knows every shape at once and asks the camera for one file only`() = runTest {
        val first = MediaHarness(this, folder.newFile(), itemCount = 40)
        first.connect()
        first.jpegs().forEach { first.library.load(it, Rendition.Preview, RequestPriority.Viewer) }
        runCurrent()
        val shapes = first.jpegs().associate { it.id to it.shape.value }

        val second = MediaHarness(
            this, folder.newFile(), itemCount = 40, shapesFile = first.shapesFile, snapshots = first.snapshots,
        )
        second.library.state.first { it.items.isNotEmpty() }
        assertEquals("offline", shapes, second.jpegs().associate { it.id to it.shape.value })
        backgroundScope.launch { second.connect() }
        second.library.state.first { it.phase == LibraryPhase.Live }
        val live = currentTime
        second.library.state.first { it.indexed }
        assertTrue("took ${currentTime - live} ms", currentTime - live < 300)
        assertEquals(shapes, second.jpegs().associate { it.id to it.shape.value })
        assertEquals(40, second.files().count { second.library.isConfirmed(it.key, second.scheduler.session.value!!) })
    }

    @Test
    fun `one preview is enough to believe the orientation in the file infos`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40, infoTellsOrientation = true)
        backgroundScope.launch { media.connect() }
        media.library.state.first { it.phase == LibraryPhase.Live }
        val visible = media.library.state.value.items.take(20)
        visible.forEach { media.library.prepareThumbnail(it, RequestPriority.VisibleThumbnail) }
        assertTrue(visible.any { it.shape.value == null })
        val before = currentTime
        visible.map { async { media.library.learnOrientation(it, RequestPriority.VisiblePreview) } }.awaitAll()
        assertTrue("took ${currentTime - before} ms", currentTime - before <= 1_200)
        for (item in visible.filter { it.file.value?.info?.kind != MediaKind.Movie }) {
            assertEquals(item.file.value!!.info.orientation, item.shape.value!!.orientation)
            if (isTurned(item.shape.value!!.orientation)) assertTrue(item.shape.value!!.isPortrait)
        }
    }

    @Test
    fun `orientations in the file infos stay proven on the next visit`() = runTest {
        val first = MediaHarness(this, folder.newFile(), itemCount = 40, infoTellsOrientation = true)
        first.connect()
        first.library.learnOrientation(first.library.state.value.items.first(), RequestPriority.VisiblePreview)
        runCurrent()
        // As if the newest had been taken since.
        val snapshots = MemorySnapshots()
        first.snapshots.saved.forEach { (camera, files) -> snapshots.saved[camera] = files.drop(10) }
        val second = MediaHarness(
            this, folder.newFile(), itemCount = 40, shapesFile = first.shapesFile.apply {
                val old = snapshots.saved.values.single().map { it.fileName }
                writeText(readLines().filter { it.substringBefore('|') in old }.joinToString("\n", postfix = "\n"))
            },
            snapshots = snapshots, infoTellsOrientation = true,
        )
        second.connect()
        val new = second.library.state.value.items.take(10).filter { it.file.value!!.info.kind != MediaKind.Movie }
        assertTrue(new.all { it.shape.value != null })
        assertTrue(second.previews.files.isEmpty())
    }

    @Test
    fun `without a word in the file infos every orientation is learned from its preview`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40)
        media.connect()
        val unknown = media.jpegs().filter { it.shape.value == null }
        unknown.map { async { media.library.learnOrientation(it, RequestPriority.VisiblePreview) } }.awaitAll()
        assertTrue(unknown.any { it.shape.value!!.isPortrait })
        assertTrue(unknown.all { it.shape.value != null })
    }

    @Test
    fun `the preview of a RAW saves that of its JPEG`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40)
        media.connect()
        val items = media.library.state.value.items
        val raw = items.first { it.file.value!!.info.kind == MediaKind.Raw && it.shape.value == null }
        val jpeg = items.first { it !== raw && it.file.value!!.shot == raw.file.value!!.shot }
        listOf(raw, jpeg).map { async { media.library.learnOrientation(it, RequestPriority.VisiblePreview) } }.awaitAll()
        assertEquals(raw.shape.value!!.orientation, jpeg.shape.value!!.orientation)
        assertTrue(raw.file.value!!.key in media.previews.files)
        assertFalse(jpeg.file.value!!.key in media.previews.files)
    }

    @Test
    fun `what comes next is fetched before the rest of the card, and only while nobody waits`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 400)
        backgroundScope.launch { media.connect() }
        media.library.state.first { it.phase == LibraryPhase.Live }
        val items = media.library.state.value.items
        val ahead = items.subList(300, 310)
        backgroundScope.launch { media.library.loadAhead(ahead) { false } }
        media.library.prepareThumbnail(items[200], RequestPriority.VisibleThumbnail)
        assertTrue(ahead.all { it.thumbnailEdge.value == null })
        advanceTimeBy(5_000)
        assertTrue(ahead.all { it.thumbnailEdge.value == 640 })
        assertTrue(ahead.all { it.shape.value == null || it.file.value != null })
    }

    @Test
    fun `colours are there on the next visit before the camera is`() = runTest {
        val first = MediaHarness(this, folder.newFile())
        first.connect()
        runCurrent()
        val colors = first.library.state.value.items.associate { it.id to it.color.value }
        assertTrue(colors.values.all { it != null })
        val second = MediaHarness(this, folder.newFile(), shapesFile = first.shapesFile, snapshots = first.snapshots)
        val items = second.library.state.first { it.items.isNotEmpty() }.items
        assertEquals(colors, items.associate { it.id to it.color.value })
    }

    @Test
    fun `another card is not mistaken for the one from last time`() = runTest {
        val first = MediaHarness(this, folder.newFile())
        first.connect()
        runCurrent()
        val truth = first.files().map { it.info }
        val (camera, infos) = first.snapshots.saved.entries.single()
        // As if files had been deleted since: every handle now means another file.
        val shifted = infos.mapIndexed { index, info -> infos[(index + 1) % infos.size].copy(handle = info.handle) }
        val snapshots = MemorySnapshots().also { it.saved[camera] = shifted }
        val second = MediaHarness(this, folder.newFile(), snapshots = snapshots)
        second.connect()
        assertEquals(truth, second.files().map { it.info })
    }

    @Test
    fun `what is on screen does not wait for the rest of the card, which is saved along the way`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 400)
        backgroundScope.launch { media.connect() }
        media.library.state.first { it.phase == LibraryPhase.Live }
        advanceTimeBy(1_010)
        val visible = media.library.state.value.items[300]
        assertNull(visible.file.value)
        val before = currentTime
        media.library.prepareThumbnail(visible, RequestPriority.VisibleThumbnail)
        assertTrue("took ${currentTime - before} ms", currentTime - before <= 320)
        assertEquals(640, visible.thumbnailEdge.value)

        advanceTimeBy(12_000)
        assertFalse(media.library.state.value.indexed)
        assertTrue(media.snapshots.saved.values.single().size > 20)
    }

    @Test
    fun `describes the first few images in the log`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40)
        media.connect()
        val lines = media.log.filter { it.startsWith("Thumbnail of") }
        assertEquals(8, lines.size)
        assertTrue(lines.first(), lines.first().contains(Regex("DSCF\\d+\\.\\w+: \\d+x\\d+, \\d+ bytes, EXIF orientation")))
        assertTrue(lines.any { "orientation missing" in it })
    }
}
