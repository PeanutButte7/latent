package dev.rangefinder.media

import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.fake.FakeCamera
import dev.rangefinder.camera.fake.FakeOriginals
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class ImportManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val MediaHarness.newNames get() = imports.newFiles.value.map { it.info.fileName }

    private suspend fun MediaHarness.finishImports() = imports.queue.first { it.entries.isNotEmpty() && !it.isActive }

    @Test
    fun `new photos are reported while the card is still being read`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        val seen = ArrayList<NewSoFar>()
        val watching = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { media.imports.newSoFar.collect(seen::add) }
        media.connect()
        val whole = media.imports.newSoFar.first { it.complete }
        watching.cancel()
        assertTrue("found before the whole card was read", seen.any { it.files.isNotEmpty() && !it.complete && it.checked < it.total })
        assertEquals(whole.total, whole.checked)
        assertEquals(media.imports.newFiles.first { it.isNotEmpty() }.map { it.key }, whole.files.map { it.key })
    }

    @Test
    fun `imports what is new, and reports RAW as refused for good`() = runTest {
        val ledgerFile = folder.newFile()
        val media = MediaHarness(this, ledgerFile)
        media.connect()
        val new = media.imports.newFiles.first { it.isNotEmpty() }
        assertEquals(12, new.size)
        // Every 11th file on the fake card is a RAW.
        val chosen = new.filter { it.info.kind == MediaKind.Raw } + new.first { it.info.kind == MediaKind.Jpeg }
        media.imports.enqueue(chosen)
        val queue = media.finishImports()
        assertEquals(1, queue.count(ImportStatus.Done))
        assertEquals(1, queue.count(ImportStatus.Refused))
        assertEquals(chosen.last().info.sizeBytes, media.store.album.value.single().sizeBytes)
        assertEquals(0, media.store.open)
        runCurrent()
        assertEquals(10, media.newNames.size)

        val restarted = ImportLedger(ledgerFile).also { it.load() }.history.value!!
        assertEquals(setOf(chosen.last().key), restarted.imported.keys)
        assertEquals(setOf(chosen.first().key), restarted.refused)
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
        for (automatic in listOf(true, false)) {
            val media = MediaHarness(this, folder.newFile(), originals = large)
            val camera = media.connect()
            val file = media.jpegs.first()
            advanceTimeBy(60_000) // Everything there is to read ahead.
            val progress = watchProgress(media)
            media.imports.enqueue(listOf(file), automatic)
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
        for (automatic in listOf(true, false)) {
            val media = MediaHarness(this, folder.newFile(), itemCount = 40, originals = large)
            media.connect()
            advanceTimeBy(5_000) // Now fetching one preview after another, which takes a second each.
            val before = media.previews.files.size
            media.store.savingTime = 500.milliseconds
            val begun = currentTime
            media.imports.enqueue(media.jpegs.take(4), automatic)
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

    @Test
    fun `auto-import takes everything once, and not again after deleting it from the phone`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 3)
        media.autoImport.value = true
        media.connect()
        assertEquals(3, media.finishImports().count(ImportStatus.Done))
        media.store.album.value = emptyList()
        advanceTimeBy(10_000)
        assertEquals(emptyList<String>(), media.newNames)
        assertTrue(media.store.album.value.isEmpty())
    }

    private fun copyOf(file: CameraFile, id: Long) =
        foreignItem(id, file.info.fileName, size = 1_000, taken = file.info.capturedAtMillis!! + 500 - 7_200_000)

    @Test
    fun `auto-import skips what another app brought over, also once that app has deleted it`() = runTest {
        val ledgerFile = folder.newFile()
        val card = MediaHarness(this, folder.newFile(), itemCount = 3)
        card.connect()
        val here = card.files().take(2)

        val media = MediaHarness(this, ledgerFile, itemCount = 3)
        media.elsewhere.value = here.mapIndexed { index, file -> copyOf(file, 1000L + index) }
        media.autoImport.value = true
        media.connect()
        assertEquals("the same card", here.map { it.info.fileName }, media.files().take(2).map { it.info.fileName })
        media.finishImports()
        advanceTimeBy(10_000)
        assertEquals(listOf(media.files()[2].info.fileName), media.store.album.value.map { it.fileName })
        assertEquals(emptyList<String>(), media.newNames)

        val restarted = ImportLedger(ledgerFile).also { it.load() }.history.value!!
        assertEquals(setOf(1000L, 1001L), restarted.seen.values.toSet())
        media.elsewhere.value = emptyList()
        advanceTimeBy(10_000)
        assertEquals(1, media.store.album.value.size)
    }

    @Test
    fun `waiting imports are dropped once access shows that they are here`() = runTest {
        val media = MediaHarness(this, folder.newFile(), itemCount = 5)
        media.connect()
        val jpegs = media.jpegs
        media.imports.enqueue(jpegs, automatic = true)
        media.elsewhere.value = listOf(copyOf(jpegs.last(), 1000))
        media.finishImports()
        assertEquals(ImportStatus.Cancelled, media.imports.queue.value[jpegs.last().key]?.status)
        assertEquals(jpegs.dropLast(1).map { it.info.fileName }.toSet(), media.store.album.value.map { it.fileName }.toSet())
    }
}
