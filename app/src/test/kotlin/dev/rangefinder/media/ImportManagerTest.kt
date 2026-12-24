package dev.rangefinder.media

import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ImportManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val MediaHarness.newNames get() = imports.newFiles.value.map { it.info.fileName }

    private suspend fun MediaHarness.finishImports() = imports.queue.first { it.entries.isNotEmpty() && !it.isActive }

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
        assertEquals(0, media.store.open)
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
        assertEquals(1, media.store.discarded)
        assertTrue(media.store.album.value.isEmpty())
    }

    @Test
    fun `a full phone is a storage failure that can be retried`() = runTest {
        val media = MediaHarness(this, folder.newFile())
        media.connect()
        media.store.full = true
        media.imports.enqueue(media.files().filter { it.info.kind == MediaKind.Jpeg }.take(1))
        assertEquals(ImportFailure.Storage, media.finishImports().entries.single().failure)
        assertEquals(0, media.store.open)

        media.store.full = false
        media.imports.retryFailed()
        media.imports.queue.first { it.count(ImportStatus.Done) == 1 }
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
}
