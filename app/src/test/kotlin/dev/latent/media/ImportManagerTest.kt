package dev.latent.media

import dev.latent.camera.CameraMode
import dev.latent.camera.DisconnectReason
import dev.latent.camera.MediaKind
import dev.latent.camera.fake.FakeCamera
import dev.latent.camera.fake.FakeOriginals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ImportManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private suspend fun MediaHarness.finishImports() = imports.queue.first { it.entries.isNotEmpty() && !it.isActive }

    @Test
    fun `imports what was chosen, and reports RAW as refused`() = runTest {
        val ledgerFile = folder.newFile()
        val media = MediaHarness(this, ledgerFile)
        media.connect()
        val files = media.files()
        // Every 11th file on the fake card is a RAW.
        val chosen = files.filter { it.info.kind == MediaKind.Raw } + files.first { it.info.kind == MediaKind.Jpeg }
        media.imports.enqueue(chosen)
        val queue = media.finishImports()
        assertEquals(1, queue.count(ImportStatus.Done))
        assertEquals(1, queue.count(ImportStatus.Refused))
        assertEquals(chosen.last().info.sizeBytes, media.store.album.value.single().sizeBytes)
        assertEquals(0, media.store.open)

        val restarted = ImportLedger(ledgerFile).also { it.load() }.imported.value!!
        assertEquals(setOf(chosen.last().key), restarted.keys)
        assertEquals(1L, ImportedIndex(media.store.album.value, restarted).find(chosen.last())?.id)
    }

    @Test
    fun `a dropped link pauses the import and a new one resumes it`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val camera = media.connect()
        val file = media.files().first { it.info.kind == MediaKind.Jpeg }
        media.imports.enqueue(listOf(file))
        advanceTimeBy(1_000)
        assertEquals(ImportStatus.Running, media.imports.queue.value[file.key]?.status)
        camera.disconnect(DisconnectReason.ClosedByCamera)
        media.imports.phase.first { it == ImportPhase.Waiting }
        advanceTimeBy(1_000)
        assertEquals("kept, to carry on with", 1, media.store.open)
        assertTrue(media.store.album.value.isEmpty())

        media.link.openWifi()
        assertEquals(1, media.finishImports().count(ImportStatus.Done))
        assertEquals(file.info.sizeBytes, media.store.album.value.single().sizeBytes)
    }

    @Test
    fun `cancelling stops mid-transfer and leaves nothing behind`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        media.connect()
        media.imports.enqueue(media.files().filter { it.info.kind == MediaKind.Jpeg }.take(2))
        // A preview that was being fetched ahead is allowed to finish first.
        advanceTimeBy(2_000)
        media.imports.cancelAll()
        runCurrent()
        assertEquals(ImportPhase.Idle, media.imports.phase.value)
        assertEquals(0, media.store.open)
        assertEquals("the one under way, and the one made ready", 2, media.store.discarded)
        assertTrue(media.store.album.value.isEmpty())
    }

    @Test
    fun `cancelling a file that waits for the one before to be saved deletes it`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        media.connect()
        advanceTimeBy(60_000)
        media.imports.enqueue(media.jpegs.take(2))
        advanceTimeBy(5_000) // Both are created, and the first is on its way.
        media.store.savingTime = 60.seconds
        advanceTimeBy(25_000) // The first is being saved, and all of the second is there.
        media.imports.cancelAll()
        runCurrent()
        assertEquals(1, media.store.discarded)
        advanceTimeBy(60_000)
        assertEquals("too late to stop", 1, media.store.album.value.size)
        assertEquals(0, media.store.open)
    }

    @Test
    fun `a file that is neither an image nor a video is refused`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        media.connect()
        val file = media.files().first()
        media.imports.enqueue(listOf(file.copy(info = file.info.copy(kind = MediaKind.Other))))
        assertEquals(1, media.finishImports().count(ImportStatus.Refused))
        assertEquals(0, media.store.open)
    }

    @Test
    fun `a full phone is a storage failure that can be retried`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        media.connect()
        media.store.full = true
        media.imports.enqueue(media.files().filter { it.info.kind == MediaKind.Jpeg }.take(1))
        assertEquals(ImportFailure.Storage, media.finishImports().entries.single().failure)
        runCurrent()
        assertEquals(0, media.store.open)

        media.store.full = false
        media.imports.retryFailed()
        media.imports.queue.first { it.count(ImportStatus.Done) == 1 }
    }

    /** What the camera would send for [file] if nothing came in between. */
    private suspend fun FakeCamera.original(file: CameraFile) =
        ByteArrayOutputStream().also { openGallery().download(file.info.handle, it) }.toByteArray()

    private val large = FakeOriginals(sizeBytes = 20_000_000)
    private val MediaHarness.jpegs get() = files().filter { it.info.kind == MediaKind.Jpeg }

    /** Watches that the progress of the batch never goes back. */
    private fun TestScope.watchProgress(media: MediaHarness): List<Float> {
        val seen = mutableListOf<Float>()
        backgroundScope.launch {
            combine(media.imports.queue, media.imports.progress) { queue, now -> queue.fraction(now) }.collect(seen::add)
        }
        return seen
    }

    @Test
    fun `browsing holds up an import for as long as it takes, without sending anything twice`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        val camera = media.connect()
        val file = media.jpegs.first()
        advanceTimeBy(60_000) // Everything there is to read ahead.
        val progress = watchProgress(media)
        media.imports.enqueue(listOf(file))
        val begun = currentTime
        repeat(5) {
            advanceTimeBy(1_500)
            val asked = currentTime
            media.scheduler.request("cell $it", RequestPriority.VisibleThumbnail) { delay(100) }
            assertTrue("waited ${currentTime - asked} ms", currentTime - asked <= 525 + 100)
        }
        media.finishImports()
        val took = currentTime - begun
        // Each time: the request, a pause for the next step on screen, and asking what file this is.
        assertTrue("took $took ms", took <= 10_000 + 5 * (100 + 300 + 140) + 50)
        assertArrayEquals(camera.original(file), media.store.contents.single())
        assertEquals(progress.sorted(), progress)
        assertEquals(1f, progress.last())
    }

    @Test
    fun `Remote interrupts an import, which carries on once Remote is closed`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        val camera = media.connect()
        val file = media.jpegs.first()
        advanceTimeBy(60_000)
        val progress = watchProgress(media)
        media.imports.enqueue(listOf(file))
        advanceTimeBy(6_000)
        media.library.setRemoteOpen(true)
        val opening = currentTime
        camera.openRemote()
        assertTrue("Remote waited ${currentTime - opening} ms", currentTime - opening <= 525 + 400)
        media.library.onScreenPaused()
        advanceTimeBy(30_000)
        assertEquals(ImportPhase.RemoteOpen, media.imports.phase.value)
        assertEquals(LibraryPhase.RemoteInUse, media.library.state.value.phase)
        assertEquals(CameraMode.Remote, camera.mode.value)

        // No library screen has arrived yet.
        media.library.setRemoteOpen(false)
        val closed = currentTime
        media.imports.phase.first { it == ImportPhase.Running }
        assertTrue("took ${currentTime - closed} ms", currentTime - closed <= 600)
        media.finishImports()
        assertTrue("sent the rest only", currentTime - closed <= 4_000 + 1_500)
        assertArrayEquals(camera.original(file), media.store.contents.single())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun `the camera does not wait while the phone creates and publishes files`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        media.connect()
        advanceTimeBy(60_000)
        media.store.savingTime = 500.milliseconds
        val begun = currentTime
        media.imports.enqueue(media.jpegs.take(4))
        assertEquals(4, media.finishImports().count(ImportStatus.Done))
        // The first file is created before, and the last one published after.
        assertEquals(40_000 + 1_000.0, (currentTime - begun).toDouble(), 20.0)
        assertEquals(0, media.store.open)
    }

    @Test
    fun `previews fetched ahead of time do not slip in between two files`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 40, originals = large)
        media.connect()
        advanceTimeBy(5_000) // Now fetching one preview after another, which takes a second each.
        val before = media.previews.files.size
        media.store.savingTime = 500.milliseconds
        val begun = currentTime
        media.imports.enqueue(media.jpegs.take(4))
        advanceTimeBy(3_000)
        // One on screen interrupts the first file, which must not let the others in either.
        media.scheduler.request("cell", RequestPriority.VisibleThumbnail) { delay(100) }
        assertEquals(4, media.finishImports().count(ImportStatus.Done))
        // The one under way, and at most one more until the first file is created.
        val previews = media.previews.files.size - before
        assertTrue("$previews previews", previews <= 2)
        val took = currentTime - begun
        assertTrue("took $took ms", took <= previews * 1_000 + 40_000 + 500 + 540 + 100)
        advanceTimeBy(10_000)
        assertTrue("and then the previews go on", media.previews.files.size > before + 5)
    }

    @Test
    fun `starts over if the file is not the one that was interrupted`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        val camera = media.connect()
        val file = media.jpegs.first()
        advanceTimeBy(60_000)
        val progress = watchProgress(media)
        media.changesOnce = true
        media.imports.enqueue(listOf(file))
        advanceTimeBy(5_000)
        media.scheduler.request("cell", RequestPriority.VisibleThumbnail) { }
        assertEquals(1, media.finishImports().count(ImportStatus.Done))
        assertArrayEquals(camera.original(file), media.store.contents.single())
        assertEquals(progress.sorted(), progress)
    }

    @Test
    fun `a camera that does not carry on gets to send files whole`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        val camera = media.connect()
        val (first, second) = media.jpegs
        advanceTimeBy(60_000)
        media.carryingOnFails = true
        media.imports.enqueue(listOf(first, second))
        val browsing = launch {
            while (true) {
                delay(2_000)
                media.scheduler.request("cell", RequestPriority.VisibleThumbnail) { }
            }
        }
        val queue = media.finishImports()
        browsing.cancel()
        assertEquals(2, queue.count(ImportStatus.Done))
        assertEquals(1, queue.entries.first().attempts)
        assertArrayEquals(camera.original(first), media.store.contents.first())
        assertArrayEquals(camera.original(second), media.store.contents.last())
    }

    @Test
    fun `cancelling while Remote is open deletes what there is`() = runTest {
        val media = MediaHarness(this, folder.newFile(), originals = large)
        media.connect()
        media.imports.enqueue(media.jpegs.take(3))
        advanceTimeBy(5_000)
        media.library.setRemoteOpen(true)
        advanceTimeBy(1_000)
        assertEquals("the one interrupted, and the one made ready", 2, media.store.open)
        media.imports.cancelAll()
        runCurrent()
        assertEquals(0, media.store.open)
    }
}
