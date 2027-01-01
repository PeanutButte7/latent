package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.DownloadEnd
import dev.latent.camera.DownloadedPart
import dev.latent.camera.MediaKind
import dev.latent.camera.TransferProgress
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FujiGalleryTest : FujiCameraTestBase() {
    private fun lists(bluetooth: Boolean) = test {
        addPhotos(3)
        server.addFile("DSCF0004.RAF", 5000, 0xB103)
        server.addFile("DSCF0005.MOV", 5000, 0x300D, preview = null)
        val gallery = connect(bluetooth).openGallery()
        val infos = gallery.handles().map { gallery.info(it) }
        assertEquals(listOf("DSCF0005.MOV", "DSCF0004.RAF", "DSCF0003.JPG", "DSCF0002.JPG", "DSCF0001.JPG"), infos.map { it.fileName })
        assertEquals(listOf(MediaKind.Movie, MediaKind.Raw, MediaKind.Jpeg), infos.take(3).map { it.kind })
        assertEquals(6240, infos[2].widthPx)
        assertNull("the size while browsing is not the real one", infos[2].sizeBytes)
        assertNotNull(infos[2].capturedAtMillis)
        for ((index, info) in infos.withIndex().shuffled()) {
            assertArrayEquals(FakeFujiServer.jpeg(800, server.files[4 - index].id), gallery.thumbnail(info.handle))
        }
    }

    @Test
    fun `lists newest first with numbered objects`() = lists(bluetooth = false)

    @Test
    fun `lists newest first with real handles`() = lists(bluetooth = true)

    @Test
    fun `notices a camera that numbers the oldest file first`() = test {
        server.oldestFirst = true
        addPhotos(3)
        val gallery = connect().openGallery()
        assertEquals("DSCF0003.JPG", gallery.info(gallery.handles().first()).fileName)
    }

    @Test
    fun `a file with unreadable info does not hide the others`() = test {
        addPhotos(3)
        server.unreadable += "DSCF0001.JPG"
        val gallery = connect().openGallery()
        val handles = gallery.handles()
        assertEquals("DSCF0003.JPG", gallery.info(handles.first()).fileName)
        assertThrows<CameraException.Protocol> { gallery.info(handles.last()) }
    }

    @Test
    fun `listing costs two infos, and the newest thumbnail no more`() = test {
        addPhotos(5)
        val gallery = connect().openGallery()
        val newest = gallery.handles().first()
        assertEquals(2, server.sent(Op.GET_OBJECT_INFO))
        gallery.thumbnail(newest)
        gallery.info(newest)
        assertEquals(2, server.sent(Op.GET_OBJECT_INFO))
    }

    @Test
    fun `a preview reads the info once, also of a file never described`() = test {
        addPhotos(5)
        val gallery = connect().openGallery()
        val handles = gallery.handles()
        val before = server.sent(Op.GET_OBJECT_INFO)
        gallery.preview(handles[2])
        assertEquals(before + 1, server.sent(Op.GET_OBJECT_INFO))
    }

    @Test
    fun `the info says which way up a photo belongs, if the camera does`() = test {
        server.addFile("DSCF0001.JPG", 1000, keywords = "Orientation:8")
        server.addFile("DSCF0002.JPG", 1000, keywords = "")
        val gallery = connect().openGallery()
        assertEquals(listOf(null, 8), gallery.handles().map { gallery.info(it).orientation })
    }

    @Test
    fun `an empty card has no handles`() = test {
        assertTrue(connect().openGallery().handles().isEmpty())
    }

    @Test
    fun `an empty card has no handles in XApp`() = test {
        assertTrue(connect(bluetooth = true).openGallery().handles().isEmpty())
    }

    private fun announcesNewFiles(bluetooth: Boolean) = test {
        addPhotos(2)
        val gallery = connect(bluetooth).openGallery()
        val before = gallery.handles()
        val added = async(start = CoroutineStart.UNDISPATCHED) { gallery.added.first() }
        server.addFile("DSCF0003.JPG", 1000)
        assertEquals("DSCF0003.JPG", gallery.info(added.await()).fileName)
        assertEquals(listOf(added.await()) + before, gallery.handles())
        assertEquals("old handles keep their meaning", "DSCF0002.JPG", gallery.info(before.first()).fileName)
        assertArrayEquals(FakeFujiServer.jpeg(800, server.files[1].id), gallery.thumbnail(before.first()))
    }

    @Test
    fun `announces new files with numbered objects`() = announcesNewFiles(bluetooth = false)

    @Test
    fun `announces new files with real handles`() = announcesNewFiles(bluetooth = true)

    private fun transfers(bluetooth: Boolean) = test {
        addPhotos(1, size = 2_500_000)
        val gallery = connect(bluetooth).openGallery()
        val handle = gallery.handles().single()

        val preview = gallery.preview(handle)
        assertArrayEquals(server.files[0].preview, preview)

        val progress = mutableListOf<TransferProgress>()
        val out = ByteArrayOutputStream()
        gallery.download(handle, out) { progress += it }
        assertArrayEquals(server.files[0].content, out.toByteArray())
        assertEquals(TransferProgress(2_500_000, 2_500_000), progress.last())
        assertEquals(progress.sortedBy { it.bytesTransferred }, progress)
        assertTrue(progress.size > 3)
        assertEquals(2_500_000L, gallery.info(handle).sizeBytes)
        assertEquals("sizes are put back", 0L, server.value(Prop.CORRECT_FILE_SIZE))
        assertEquals("compression is put back", 0L, server.value(Prop.COMPRESS_SMALL))
        gallery.thumbnail(handle)
    }

    @Test
    fun `previews and downloads with numbered objects`() = transfers(bluetooth = false)

    @Test
    fun `previews and downloads with real handles`() = transfers(bluetooth = true)

    @Test
    fun `cancelling a download leaves the session usable`() = test {
        addPhotos(2, size = 20_000_000)
        server.chunkDelayMs = 50
        val gallery = connect().openGallery()
        val handle = gallery.handles().first()
        val started = CompletableDeferred<Unit>()
        val out = ByteArrayOutputStream()
        val job = launch { gallery.download(handle, out) { started.complete(Unit) } }
        started.await()
        withTimeout(1.seconds) { job.cancelAndJoin() }
        assertTrue(out.size() < 20_000_000)
        assertEquals(0L, server.value(Prop.CORRECT_FILE_SIZE))
        server.chunkDelayMs = 0
        gallery.thumbnail(handle)
        val whole = ByteArrayOutputStream()
        gallery.download(handle, whole)
        assertArrayEquals(server.files[1].content, whole.toByteArray())
    }

    private fun carriesOn(bluetooth: Boolean) = test {
        addPhotos(2, size = 3_500_000)
        val gallery = connect(bluetooth).openGallery()
        val handle = gallery.handles().first()
        val content = server.files[1].content
        val out = ByteArrayOutputStream()
        assertEquals(DownloadEnd.Stopped, gallery.download(handle, out, null, { true }) {})
        assertEquals(1 shl 20, out.size())
        assertEquals("sizes are put back", 0L, server.value(Prop.CORRECT_FILE_SIZE))
        assertEquals("compression is put back", 0L, server.value(Prop.COMPRESS_SMALL))
        gallery.thumbnail(handle)

        val part = DownloadedPart(out.size().toLong(), content.size.toLong(), content.copyOf(65_540))
        val progress = mutableListOf<TransferProgress>()
        assertEquals(DownloadEnd.Complete, gallery.download(handle, out, part, { false }, progress::add))
        assertArrayEquals(content, out.toByteArray())
        assertTrue(progress.first().bytesTransferred > part.bytes)
        assertEquals(TransferProgress(3_500_000, 3_500_000), progress.last())
        assertEquals(3_500_000L, gallery.info(handle).sizeBytes)
        assertTrue(timings.toString(), timings.any { "stopped, 1048576 bytes from 0" in it })
        assertTrue(timings.toString(), timings.any { "complete, 2451424 bytes from 1048576" in it })

        // Another file, by its beginning and by its size.
        val nothing = ByteArrayOutputStream()
        val other = gallery.handles().last()
        assertEquals(DownloadEnd.Changed, gallery.download(other, nothing, part, { false }) {})
        val shorter = DownloadedPart(part.bytes, 3_400_000, part.beginning)
        assertEquals(DownloadEnd.Changed, gallery.download(handle, nothing, shorter, { false }) {})
        assertEquals(0, nothing.size())
        gallery.thumbnail(other)
    }

    @Test
    fun `a stopped download carries on with numbered objects`() = carriesOn(bluetooth = false)

    @Test
    fun `a stopped download carries on with real handles`() = carriesOn(bluetooth = true)

    @Test
    fun `failures of the caller's sink and callback do not break the session`() = test {
        addPhotos(1, size = 2_000_000)
        val gallery = connect().openGallery()
        val handle = gallery.handles().single()
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        assertEquals("disk full", assertThrows<IOException> { gallery.download(handle, full) }.message)
        assertThrows<IllegalStateException> { gallery.download(handle, ByteArrayOutputStream()) { error("callback") } }
        gallery.thumbnail(handle)
    }

    @Test
    fun `RAW originals the camera refuses are unsupported`() = test {
        server.addFile("DSCF0001.RAF", 5000, 0xB103)
        server.addFile("DSCF0002.MOV", 5000, 0x300D, preview = null)
        val gallery = connect().openGallery()
        val (movie, raw) = gallery.handles()
        assertThrows<CameraException.Unsupported> { gallery.download(raw, ByteArrayOutputStream()) }
        assertThrows<CameraException.Unsupported> { gallery.preview(movie) }
        assertArrayEquals(server.files[0].preview, gallery.preview(raw))
        gallery.thumbnail(raw)
    }

    @Test
    fun `an operation the camera ignores is unsupported, not fatal`() = test {
        addPhotos(1)
        val camera = connect()
        val gallery = camera.openGallery()
        val handle = gallery.handles().single()
        server.ignored += Op.GET_THUMB
        assertThrows<CameraException.Unsupported> { gallery.thumbnail(handle) }
        server.ignored.clear()
        gallery.thumbnail(handle)
        assertNull(camera.disconnected.value)
    }

    @Test
    fun `concurrent requests are serialised`() = test {
        addPhotos(10)
        val gallery = connect().openGallery()
        val thumbs = gallery.handles().map { async { gallery.thumbnail(it) } }.awaitAll()
        thumbs.forEachIndexed { i, jpeg -> assertArrayEquals(FakeFujiServer.jpeg(800, server.files[9 - i].id), jpeg) }
    }
}
