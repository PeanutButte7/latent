package dev.rangefinder.media

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.TransferProgress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class CameraRequestSchedulerTest {
    private val session = GallerySession(NoGallery)
    private val ran = mutableListOf<String>()

    private fun TestScope.scheduler(attached: Boolean = true) =
        CameraRequestScheduler(backgroundScope, testScheduler.timeSource).also { if (attached) it.attach(session) }

    /** advanceUntilIdle() would not wait for the scheduler, which runs in the background scope. */
    private fun TestScope.settle() = advanceTimeBy(60_000)

    /** Queues a request that takes 100 ms and notes when it starts. */
    private fun TestScope.ask(
        scheduler: CameraRequestScheduler,
        name: String,
        priority: RequestPriority,
        abortable: Boolean = false,
        millis: Long = 100,
    ) = launch {
        scheduler.request(name, priority, abortable = abortable) {
            ran += name
            delay(millis)
        }
    }

    @Test
    fun `runs one at a time, most urgent first, then in order`() = runTest {
        val scheduler = scheduler()
        ask(scheduler, "running", RequestPriority.Index)
        runCurrent()
        val last = ask(scheduler, "import", RequestPriority.Import)
        ask(scheduler, "preview", RequestPriority.VisiblePreview)
        ask(scheduler, "thumb 1", RequestPriority.VisibleThumbnail)
        ask(scheduler, "thumb 2", RequestPriority.VisibleThumbnail)
        ask(scheduler, "viewer", RequestPriority.Viewer)
        last.join()
        assertEquals(listOf("running", "viewer", "thumb 1", "thumb 2", "preview", "import"), ran)
        assertEquals(600, currentTime)
    }

    @Test
    fun `a request whose caller left is never run`() = runTest {
        val scheduler = scheduler()
        ask(scheduler, "running", RequestPriority.VisibleThumbnail)
        val scrolledAway = ask(scheduler, "gone", RequestPriority.VisibleThumbnail)
        ask(scheduler, "visible", RequestPriority.VisibleThumbnail)
        runCurrent()
        scrolledAway.cancel()
        settle()
        assertEquals(listOf("running", "visible"), ran)
    }

    @Test
    fun `a small transfer under way finishes and can be joined again`() = runTest {
        val scheduler = scheduler()
        var finished = 0
        val fetch: suspend (GallerySession) -> Int = { delay(100); ++finished }
        val first = launch { scheduler.request("a", RequestPriority.VisibleThumbnail, block = fetch) }
        advanceTimeBy(50)
        first.cancel()
        runCurrent()
        val again = async { scheduler.request("a", RequestPriority.VisibleThumbnail, block = fetch) }
        assertEquals(1, again.await())
        assertEquals(100, currentTime)
    }

    @Test
    fun `the same key is fetched once, at the higher priority`() = runTest {
        val scheduler = scheduler()
        ask(scheduler, "running", RequestPriority.Viewer)
        runCurrent()
        ask(scheduler, "shared", RequestPriority.Nearby)
        ask(scheduler, "other", RequestPriority.VisiblePreview)
        val boost = ask(scheduler, "shared", RequestPriority.Viewer)
        settle()
        assertTrue(boost.isCompleted)
        assertEquals(listOf("running", "shared", "other"), ran)
    }

    @Test
    fun `cancelling a download aborts it at once`() = runTest {
        val scheduler = scheduler()
        val download = ask(scheduler, "download", RequestPriority.Import, abortable = true, millis = 4_000)
        advanceTimeBy(1_000)
        ask(scheduler, "thumb", RequestPriority.VisibleThumbnail)
        runCurrent()
        assertEquals(listOf("download"), ran)
        download.cancel()
        runCurrent()
        assertEquals(listOf("download", "thumb"), ran)
    }

    @Test
    fun `a long request makes way for what is on screen, and for nothing else`() = runTest {
        val scheduler = scheduler()
        ask(scheduler, "import", RequestPriority.Import, abortable = true, millis = 4_000)
        ask(scheduler, "ahead", RequestPriority.Ahead)
        runCurrent()
        assertFalse(scheduler.mustYield(session))
        val visible = ask(scheduler, "preview", RequestPriority.VisiblePreview)
        runCurrent()
        assertTrue(scheduler.mustYield(session))
        visible.cancel()
        runCurrent()
        assertFalse("scrolled away again", scheduler.mustYield(session))
        scheduler.release()
        assertTrue(scheduler.mustYield(session))
        coroutineContext.cancelChildren()
    }

    @Test
    fun `between two downloads only what is as urgent gets in`() = runTest {
        val scheduler = scheduler()
        ask(scheduler, "ahead", RequestPriority.Ahead)
        ask(scheduler, "visible", RequestPriority.VisiblePreview)
        scheduler.holdFor(RequestPriority.Import, session)
        advanceTimeBy(1_000)
        assertEquals(listOf("visible"), ran)
        ask(scheduler, "download", RequestPriority.Import, abortable = true)
        advanceTimeBy(1_000)
        assertEquals(listOf("visible", "download", "ahead"), ran)

        scheduler.holdFor(RequestPriority.Import, session)
        ask(scheduler, "later", RequestPriority.Ahead)
        advanceTimeBy(1_000)
        assertEquals(3, ran.size)
        scheduler.endHold()
        advanceTimeBy(1_000)
        assertEquals("later", ran.last())
    }

    @Test
    fun `requests wait for a gallery and survive losing one`() = runTest {
        val scheduler = scheduler(attached = false)
        var attempts = 0
        val result = async {
            scheduler.request("a", RequestPriority.VisibleThumbnail) {
                if (++attempts == 1) throw CameraException.Io("gone")
                "ok"
            }
        }
        settle()
        assertEquals(0, attempts)
        scheduler.attach(session)
        settle()
        assertEquals(1, attempts)
        assertNull(scheduler.session.value)
        assertTrue(result.isActive)
        scheduler.attach(GallerySession(NoGallery))
        assertEquals("ok", result.await())
    }

    @Test
    fun `a bound request fails when its session ends, running or not`() = runTest {
        val scheduler = scheduler()
        suspend fun outcome(name: String) = runCatching {
            scheduler.request(name, RequestPriority.Import, boundTo = session, abortable = true) {
                delay(1_000)
                throw CameraException.Rejected(0x2005, "not in this mode")
            }
        }.exceptionOrNull()
        val running = async { outcome("running") }
        val queued = async { outcome("queued") }
        advanceTimeBy(100)
        scheduler.release()
        assertTrue(running.await() is GalleryLostException)
        assertTrue(queued.await() is GalleryLostException)
        assertTrue(outcome("late") is GalleryLostException)
    }

    @Test
    fun `an error for one request leaves the others alone`() = runTest {
        val scheduler = scheduler()
        val failed = async {
            runCatching {
                scheduler.request("bad", RequestPriority.Viewer) { throw CameraException.Rejected(0x2009, "no") }
            }.exceptionOrNull()
        }
        ask(scheduler, "good", RequestPriority.Viewer)
        settle()
        assertTrue(failed.await() is CameraException.Rejected)
        assertEquals(listOf("good"), ran)
    }

    @Test
    fun `background work waits until the screen has had nothing to ask for a while`() = runTest {
        val scheduler = scheduler()
        advanceTimeBy(1_000)
        scheduler.awaitQuiet()
        assertEquals("quiet already", 1_000, currentTime)
        ask(scheduler, "thumb", RequestPriority.VisibleThumbnail)
        runCurrent()
        val background = async { scheduler.awaitQuiet(); currentTime }
        advanceTimeBy(200)
        ask(scheduler, "next step", RequestPriority.VisiblePreview)
        assertEquals(1_000 + 200 + 100 + 300L, background.await())
    }

    private object NoGallery : CameraGallery {
        override suspend fun handles() = emptyList<MediaHandle>()
        override suspend fun info(handle: MediaHandle): MediaInfo = error("unused")
        override suspend fun thumbnail(handle: MediaHandle) = ByteArray(0)
        override suspend fun preview(handle: MediaHandle, onProgress: (TransferProgress) -> Unit) = ByteArray(0)
        override suspend fun download(
            handle: MediaHandle,
            sink: OutputStream,
            onProgress: (TransferProgress) -> Unit,
        ) = Unit
        override val added = emptyFlow<MediaHandle>()
    }
}
