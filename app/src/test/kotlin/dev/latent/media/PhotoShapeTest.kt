package dev.latent.media

import dev.latent.camera.JpegHeader
import dev.latent.camera.MediaInfo
import dev.latent.camera.MediaKind
import dev.latent.camera.readJpegHeader
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoShapeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val landscapeInfo = mediaInfo()
    private val portraitInfo = mediaInfo().copy(widthPx = 4160, heightPx = 6240)

    @Test
    fun `a thumbnail lying down without a word leaves the orientation open`() {
        assertNull(shapeFromThumbnail(JpegHeader(640, 480, null), landscapeInfo))
        assertNull(shapeFromThumbnail(JpegHeader(640, 480, 1), landscapeInfo))
        assertEquals(
            "believed once the camera is known to mark turned ones",
            PhotoShape(1, 640, 427),
            shapeFromThumbnail(JpegHeader(640, 480, 1), landscapeInfo, marksTurned = true),
        )
        assertNull(shapeFromThumbnail(JpegHeader(640, 480, null), landscapeInfo, marksTurned = true))
    }

    @Test
    fun `a thumbnail that is turned or upright tells, whatever its padding`() {
        assertEquals(PhotoShape(6, 427, 640), shapeFromThumbnail(JpegHeader(640, 480, 6), landscapeInfo))
        assertEquals(PhotoShape(8, 427, 640), shapeFromThumbnail(JpegHeader(640, 427, 8), landscapeInfo))
        assertEquals(PhotoShape(1, 427, 640), shapeFromThumbnail(JpegHeader(427, 640, null), portraitInfo))
    }

    @Test
    fun `aspect ratio is a guess at first and exact later`() {
        fun ratio(shape: PhotoShape?, info: MediaInfo = landscapeInfo) =
            aspectRatio(CameraFile(info), shape)
        assertEquals("nothing known", 1.5f, aspectRatio(null, null), 0f)
        assertEquals("a landscape size may be a photo on its side, and is not taken at its word", 1.5f, ratio(null, landscapeInfo.copy(widthPx = 4000, heightPx = 3000)), 0f)
        assertEquals("a portrait size may not", 4160 / 6240f, ratio(null, portraitInfo), 0f)
        assertEquals(1.5f, ratio(null, mediaInfo(kind = MediaKind.Movie)), 0f)

        val exact = 4160 / 6240f
        assertEquals("rounding does not move the layout", exact, ratio(PhotoShape(6, 1067, 1600)), 0f)
        assertEquals(exact, ratio(PhotoShape(6, 1067, 1600), portraitInfo), 0f)
        assertEquals(1.5f, ratio(PhotoShape(1, 1600, 1067)), 0f)
        assertEquals("the info was wrong", 1f, ratio(PhotoShape(1, 1000, 1000)), 0f)
        assertEquals("no info", 0.5f, ratio(PhotoShape(1, 500, 1000), landscapeInfo.copy(widthPx = null)), 0f)
    }

    @Test
    fun `images are only marked as turned if they need it`() {
        val lying = jpeg(640, 427)
        val shape = PhotoShape(6, 427, 640)
        assertEquals(6, readJpegHeader(upright(lying, shape))!!.orientation)
        assertSame("unknown", lying, upright(lying, null))
        assertSame("landscape", lying, upright(lying, PhotoShape(1, 640, 427)))
        val standing = jpeg(427, 640)
        assertSame("already upright", standing, upright(standing, shape))
        val marked = jpeg(640, 427, 8)
        assertSame("says so itself", marked, upright(marked, shape))
        assertEquals("claims to be upright", 6, readJpegHeader(upright(jpeg(640, 427, 1), shape))!!.orientation)
    }

    @Test
    fun `the preview is only fetched where the thumbnail is not enough`() {
        val shape = PhotoShape(6, 427, 640)
        assertFalse("not measured yet", needsPreview(0, 640, shape))
        assertFalse("thumbnail first", needsPreview(720, null, shape))
        assertFalse("3 columns", needsPreview(720, 640, shape))
        assertTrue("2 columns", needsPreview(1080, 640, shape))
        assertTrue("to learn which way up it belongs", needsPreview(720, 640, null))
        assertTrue("no thumbnail", needsPreview(720, 0, shape))
        assertFalse("square cell", needsPreview(720, 160, shape, small = true))
        assertTrue("square cell, which way up is unknown", needsPreview(720, 640, null, small = true))
        assertTrue("square cell without a thumbnail", needsPreview(720, 0, shape, small = true))
    }

    @Test
    fun `shapes survive a restart, a known size and a damaged file`() = runTest {
        val file = folder.newFile()
        val photo = CameraFile(mediaInfo(size = null))
        val shape = PhotoShape(6, 1067, 1600)
        PhotoShapes(file).run {
            load()
            assertNull(find(photo))
            assertTrue(learn(photo, shape))
            assertFalse(learn(photo, shape))
        }
        file.appendText("damaged\nname|time\t77\t1\t1\n")
        val reopened = PhotoShapes(file).also { it.load() }
        assertEquals(shape, reopened.find(photo))
        assertEquals("the size became known", shape, reopened.find(CameraFile(mediaInfo(size = 5))))
        assertNull(reopened.find(CameraFile(mediaInfo("DSCF9999.JPG"))))
        assertNull("a reused name", reopened.find(CameraFile(mediaInfo(taken = 1_760_000_000_000))))
    }

    @Test
    fun `the RAW of a shot takes the orientation of its JPEG but keeps its own format`() = runTest {
        val shapes = PhotoShapes(folder.newFile()).also { it.load() }
        shapes.learn(CameraFile(mediaInfo("DSCF0001.JPG")), PhotoShape(8, 1000, 1010))
        val raw = CameraFile(mediaInfo("DSCF0001.RAF", kind = MediaKind.Raw))
        assertEquals(PhotoShape(8, 4160, 6240), shapes.find(raw))
    }

    @Test
    fun `the file info is believed once a preview agrees about a turned photo, and no longer when one does not`() {
        val unproven = InfoOrientation.Unproven
        fun info(orientation: Int?) = mediaInfo().copy(orientation = orientation)
        assertEquals(unproven, unproven.compared(info(null), JpegHeader(1600, 1067, 6)))
        assertEquals("may be all it ever says", unproven, unproven.compared(info(1), JpegHeader(1600, 1067, null)))
        assertEquals(InfoOrientation.Proven, unproven.compared(info(6), JpegHeader(1600, 1067, 6)))
        assertEquals(InfoOrientation.Wrong, unproven.compared(info(1), JpegHeader(1600, 1067, 8)))
        assertEquals(InfoOrientation.Wrong, InfoOrientation.Proven.compared(info(8), JpegHeader(1600, 1067, 6)))
        assertEquals("a preview turned beforehand", unproven, unproven.compared(info(6), JpegHeader(1067, 1600, 1)))
        assertEquals(PhotoShape(6, 4160, 6240), shapeFromInfo(info(6)))
        assertEquals(PhotoShape(1, 6240, 4160), shapeFromInfo(info(1)))
        assertNull(shapeFromInfo(info(null)))
    }
}
