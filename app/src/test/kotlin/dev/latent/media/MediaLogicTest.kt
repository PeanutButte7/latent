package dev.latent.media

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ScaleFactor
import dev.latent.camera.MediaKind
import dev.latent.ui.common.PhotoScale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId

class MediaLogicTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the key ignores handle and time zone but not name, time or size`() {
        val taken = LocalDateTime.of(2026, 7, 1, 12, 30, 15)
        val budapest = ZoneId.of("Europe/Budapest")
        val tokyo = ZoneId.of("Asia/Tokyo")
        fun millis(zone: ZoneId) = taken.atZone(zone).toInstant().toEpochMilli()
        val key = mediaKey(mediaInfo(taken = millis(budapest)), budapest)
        assertEquals(key, mediaKey(mediaInfo(taken = millis(tokyo), handle = 99), tokyo))
        assertNotEquals(key, mediaKey(mediaInfo(taken = millis(budapest) + 1_000), budapest))
        assertNotEquals(key, mediaKey(mediaInfo(name = "DSCF4128.JPG", taken = millis(budapest)), budapest))
        assertNotEquals(key, mediaKey(mediaInfo(size = 1, taken = millis(budapest)), budapest))
        assertNotEquals(mediaKey(mediaInfo(size = null)), mediaKey(mediaInfo(taken = null)))
    }

    @Test
    fun `the disk cache survives being opened again`() = runTest {
        val directory = folder.newFolder()
        val key = mediaKey(mediaInfo())
        DiskRenditionCache(directory, 1_000_000).put(key, byteArrayOf(1, 2, 3))
        val reopened = DiskRenditionCache(directory, 1_000_000)
        assertTrue(reopened.contains(key))
        assertArrayEquals(byteArrayOf(1, 2, 3), reopened.get(key))
        assertNull(reopened.get(mediaKey(mediaInfo(name = "other"))))
    }

    @Test
    fun `a snapshot only answers for its own camera, and a broken one is empty`() = runTest {
        val file = folder.newFile()
        val snapshots = FileCameraSnapshots(file)
        assertEquals(emptyList<Any>(), snapshots.load("camera"))
        val files = listOf(mediaInfo(), mediaInfo("DSCF4128.RAF", null, null, MediaKind.Raw, 2))
        snapshots.save("camera", files)
        assertEquals(files, snapshots.load("camera"))
        assertEquals(emptyList<Any>(), snapshots.load("another"))
        file.writeText("{")
        assertEquals(emptyList<Any>(), snapshots.load("camera"))
    }

    private fun item(id: Long, name: String) = ImportedItem(id, name, "image/jpeg", MediaKind.Jpeg, 500, null, null)

    @Test
    fun `finds what the ledger knows, as long as it is on the phone`() {
        val file = CameraFile(mediaInfo("DSCF0001.JPG", size = 500))
        val imported = mapOf(file.key to 7L)
        val renamed = item(7, "DSCF0001 (1).JPG")
        assertEquals(renamed, ImportedIndex(listOf(renamed), imported).find(file))
        val third = item(7, "DSCF0001 (1) (1).JPG")
        assertEquals(third, ImportedIndex(listOf(third), imported).find(file))
        assertNull("deleted from the phone", ImportedIndex(emptyList(), imported).find(file))
        assertNull("not in the ledger", ImportedIndex(listOf(renamed), emptyMap()).find(file))
        assertNull("the id is another photo's by now", ImportedIndex(listOf(item(7, "DSCF9999.JPG")), imported).find(file))
    }

    @Test
    fun `finds an import whose size the camera has only told since, or not yet`() {
        val before = CameraFile(mediaInfo(size = null))
        val after = CameraFile(mediaInfo(size = 500))
        val copy = item(7, "DSCF4127.JPG")
        assertEquals(copy, ImportedIndex(listOf(copy), mapOf(before.key to 7L)).find(after))
        assertEquals(copy, ImportedIndex(listOf(copy), mapOf(after.key to 7L)).find(before))
        val later = CameraFile(mediaInfo(size = null, taken = 1_750_000_001_000))
        assertNull("another photo of the same name", ImportedIndex(listOf(copy), mapOf(before.key to 7L)).find(later))
        val timeless = CameraFile(mediaInfo(size = 400, taken = null))
        val other = CameraFile(mediaInfo(size = 500, taken = null))
        assertNull("the name alone", ImportedIndex(listOf(copy), mapOf(timeless.key to 7L)).find(other))
    }

    @Test
    fun `reads a ledger with broken lines, and adds to it`() = runTest {
        val file = folder.newFile()
        val key = mediaKey(mediaInfo())
        file.writeText("\nI\nI\tC.JPG|-|-\nI\tD.JPG|-|-\tx\nI\t${key.value}\t7\nI\tF.JP")
        val ledger = ImportLedger(file)
        ledger.load()
        assertEquals(mapOf(key to 7L), ledger.imported.value)
        val another = mediaKey(mediaInfo("E.JPG"))
        ledger.recordImported(another, 8)
        assertEquals(mapOf(key to 7L, another to 8L), ImportLedger(file).also { it.load() }.imported.value)
    }

    @Test
    fun `the type of a movie fits its name`() {
        fun type(name: String) = mediaInfo(name, kind = MediaKind.Movie).mimeType()
        assertEquals("video/quicktime", type("DSCF0001.MOV"))
        assertEquals("video/mp4", type("DSCF0001.MP4"))
        assertEquals("video/avi", type("DSCF0001.AVI"))
    }

    @Test
    fun `letterboxed thumbnails are cut to the shape of the photo`() {
        assertEquals(160 to 107, croppedSize(160, 120, 6240, 4160))
        assertEquals(80 to 120, croppedSize(90, 120, 4160, 6240))
        assertEquals(160 to 107, croppedSize(160, 107, 6240, 4160))
        assertEquals("lying on its side", 160 to 120, croppedSize(160, 120, 4160, 6240))
        assertEquals("unknown", 160 to 120, croppedSize(160, 120, 0, 0))
    }

    @Test
    fun `a region of a turned photo maps to the stored pixels`() {
        val box = PixelBox(10, 20, 30, 60)
        assertEquals(box, box.toStored(600, 400, 0))
        assertEquals(PixelBox(20, 370, 60, 390), box.toStored(600, 400, 90))
        assertEquals(PixelBox(570, 340, 590, 380), box.toStored(600, 400, 180))
        assertEquals(PixelBox(540, 10, 580, 30), box.toStored(600, 400, 270))
    }

    @Test
    fun `exposure values read as on a camera`() {
        assertEquals("1/250 s", formatShutterSpeed(0.004))
        assertEquals("1/4 s", formatShutterSpeed(0.25))
        assertEquals("2 s", formatShutterSpeed(2.0))
        assertNull(formatShutterSpeed(0.0))
        assertEquals("0 EV", formatCompensation(0.0))
        assertTrue(formatCompensation(-1.0).startsWith("\u2212"))
    }

    @Test
    fun `averages a colour channel by channel`() {
        assertEquals(0x804020, averageColor(intArrayOf(0xFFFF8040.toInt(), 0xFF010000.toInt())))
        assertEquals(null, averageColor(IntArray(0)))
    }

    @Test
    fun `leaves the bars of a thumbnail outside the cell`() {
        val padded = Size(640f, 480f)
        assertEquals(ScaleFactor(1.5f, 1.5f), PhotoScale(6240 to 4160).computeScaleFactor(padded, Size(960f, 640f)))
        val square = PhotoScale(6240 to 4160, square = true).computeScaleFactor(padded, Size(427f, 427f))
        assertEquals("the photo fills the cell without its bars", 1f, square.scaleX, 0.01f)
        assertEquals(ScaleFactor(1f, 1f), PhotoScale(null).computeScaleFactor(Size(100f, 200f), Size(300f, 200f)))
    }
}
