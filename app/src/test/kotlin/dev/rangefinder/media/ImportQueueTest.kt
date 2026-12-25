package dev.rangefinder.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportQueueTest {
    private val a = CameraFile(mediaInfo("A.JPG"))
    private val b = CameraFile(mediaInfo("B.JPG"))
    private val c = CameraFile(mediaInfo("C.JPG"))

    private fun ImportQueue.statuses() = entries.associate { it.file.info.fileName.take(1) to it.status }

    @Test
    fun `goes through the files in order and ends inactive`() {
        var queue = ImportQueue().enqueue(listOf(a, b), automatic = false)
        assertEquals(a.key, queue.next()?.key)
        queue = queue.start(a.key).finish(a.key)
        assertEquals(1, queue.finished)
        assertEquals(b.key, queue.next()?.key)
        queue = queue.start(b.key).refuse(b.key)
        assertNull(queue.next())
        assertFalse(queue.isActive)
        assertEquals(mapOf("A" to ImportStatus.Done, "B" to ImportStatus.Refused), queue.statuses())
    }

    @Test
    fun `what the user asks for overtakes automatic imports`() {
        val queue = ImportQueue().enqueue(listOf(a, b), automatic = true).enqueue(listOf(c), automatic = false)
        assertEquals(c.key, queue.next()?.key)
        assertEquals(b.key, queue.enqueue(listOf(b), automatic = false).next()?.key)
        assertEquals(3, queue.enqueue(listOf(b), automatic = false).total)
    }

    @Test
    fun `camera errors are retried a few times, a full phone is not`() {
        var queue = ImportQueue().enqueue(listOf(a), automatic = false)
        repeat(ImportQueue.MAX_ATTEMPTS - 1) {
            queue = queue.start(a.key).fail(a.key, ImportFailure.Camera)
            assertEquals(ImportStatus.Queued, queue[a.key]?.status)
        }
        queue = queue.start(a.key).fail(a.key, ImportFailure.Camera)
        assertEquals(ImportStatus.Failed, queue[a.key]?.status)
        assertEquals(ImportStatus.Queued, queue.retryFailed()[a.key]?.status)

        val full = ImportQueue().enqueue(listOf(b), false).start(b.key).fail(b.key, ImportFailure.Storage)
        assertEquals(ImportStatus.Failed, full[b.key]?.status)
    }

    @Test
    fun `losing the link costs no attempt`() {
        val queue = ImportQueue().enqueue(listOf(a), false).start(a.key).interrupt(a.key)
        assertEquals(0, queue[a.key]?.attempts)
        assertEquals(a.key, queue.next()?.key)
    }

    @Test
    fun `cancelling keeps what is done and ignores late results`() {
        var queue = ImportQueue().enqueue(listOf(a, b, c), false).start(a.key).finish(a.key).start(b.key)
        queue = queue.cancelAll().finish(b.key)
        assertEquals(
            mapOf("A" to ImportStatus.Done, "B" to ImportStatus.Cancelled, "C" to ImportStatus.Cancelled),
            queue.statuses(),
        )
        assertEquals(1, queue.total)
        assertFalse(queue.isActive)
    }

    @Test
    fun `a new batch starts once the last one is over`() {
        val over = ImportQueue().enqueue(listOf(a), false).start(a.key).finish(a.key)
        assertEquals(1, over.enqueue(listOf(b), false).total)
        val running = ImportQueue().enqueue(listOf(a, b), false).start(a.key).finish(a.key)
        assertEquals(3, running.enqueue(listOf(c), false).total)
        assertTrue(running.dismissFinished().entries.single().key == b.key)
    }

    @Test
    fun `progress counts finished files and part of the current one`() {
        val queue = ImportQueue().enqueue(listOf(a, b), false).start(a.key).finish(a.key).start(b.key)
        assertEquals(0.75f, queue.fraction(ImportProgress(b.key, 0.5f)), 0.001f)
        assertEquals(2, queue.position)
    }

    @Test
    fun `progress keeps what an interrupted file already has`() {
        val running = ImportQueue().enqueue(listOf(a, b), false).start(a.key).receive(a.key, 0.5f)
        val stopped = running.interrupt(a.key)
        assertEquals(0.25f, stopped.fraction(null), 0.001f)
        assertEquals("sent again from the start", 0.25f, stopped.fraction(ImportProgress(a.key, 0.1f)), 0.001f)
        assertEquals("another came in between", 0.5f, stopped.fraction(ImportProgress(b.key, 0.5f)), 0.001f)
        assertEquals(0.5f, stopped.start(a.key).finish(a.key).fraction(ImportProgress(a.key, 1f)), 0.001f)
    }
}
