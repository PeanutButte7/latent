package dev.rangefinder.media

import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PhotoMatchingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val taken = 1_750_000_000_000
    private val file = CameraFile(mediaInfo(size = null, taken = taken))

    private fun index(vararg items: ImportedItem, history: ImportHistory = ImportHistory()) = ImportedIndex(items.toList(), history)
    private fun isFoundAt(shift: Duration) = index(foreignItem(taken = taken + shift.inWholeMilliseconds)).find(file) != null

    @Test
    fun `a reduced copy with the same name and time is the photo`() {
        val index = index(foreignItem())
        assertEquals(1000L, index.find(file)?.id)
        assertFalse(index.isNew(file))
        // The camera only tells the size of what it has sent, and then it is another one.
        assertFalse(index.isNew(CameraFile(mediaInfo(size = 14_000_000, taken = taken))))
    }

    @Test
    fun `the time may be read in another time zone`() {
        for (shift in listOf(999.milliseconds, 2.hours, -(5.hours + 30.minutes), 5.hours + 45.minutes, 24.hours + 9.hours, 1.hours + 2.seconds)) {
            assertTrue("$shift", isFoundAt(shift))
        }
        for (shift in listOf(3.seconds, 7.minutes, 1.hours + 5.seconds, 39.hours, 365.days, -(365.days))) {
            assertFalse("$shift", isFoundAt(shift))
        }
    }

    @Test
    fun `a name alone is not enough`() {
        assertTrue(index(foreignItem(taken = taken - 365.days.inWholeMilliseconds)).isNew(file))
        assertTrue(index(foreignItem(taken = null)).isNew(file))
        assertTrue(index(foreignItem(name = "DSCF4128.JPG")).isNew(file))
        assertTrue("the RAW of the same shot", index(foreignItem(name = "DSCF4127.RAF")).isNew(file))
    }

    @Test
    fun `without a time the exact size counts, and only then`() {
        val sized = CameraFile(mediaInfo(size = 500, taken = null))
        assertNotNull(index(foreignItem(size = 500)).find(sized))
        assertNotNull(index(foreignItem(size = 500, taken = null)).find(CameraFile(mediaInfo(size = 500))))
        assertNull(index(foreignItem(size = 501, taken = null)).find(sized))
        assertNull(index(foreignItem(size = 500, taken = taken + 365.days.inWholeMilliseconds)).find(CameraFile(mediaInfo(size = 500))))
    }

    @Test
    fun `finds a renamed duplicate in any case, and prefers our own, then the largest`() {
        val duplicate = foreignItem(1, "dscf4127 (1).jpg", size = 5)
        assertEquals(1L, index(duplicate).find(file)?.id)
        assertEquals(2L, index(duplicate, foreignItem(2, size = 6)).find(file)?.id)
        assertEquals(3L, index(duplicate, foreignItem(2), foreignItem(3, size = 1, folder = ImportedLibrary.ALBUM_PATH)).find(file)?.id)
    }

    @Test
    fun `a photo whose date is still to be read is neither here nor new`() {
        val index = ImportedIndex(PhoneIndex(listOf(foreignItem(taken = null)), unread = setOf(1000)), ImportHistory())
        assertNull(index.find(file))
        assertFalse(index.isNew(file))
        assertTrue(index.isNew(CameraFile(mediaInfo("DSCF0001.JPG"))))
    }

    @Test
    fun `records only what other apps brought and the ledger does not know`() {
        val ours = foreignItem(7, "DSCF0001.JPG", folder = ImportedLibrary.ALBUM_PATH)
        val files = listOf(file, CameraFile(mediaInfo("DSCF0001.JPG")), CameraFile(mediaInfo("DSCF0002.JPG")))
        assertEquals(mapOf(file.key to 1000L), index(foreignItem(), ours).unrecorded(files))
        assertEquals(emptyMap<MediaKey, Long>(), index(foreignItem(), ours, history = ImportHistory(seen = mapOf(file.key to 1000L))).unrecorded(files))
    }

    @Test
    fun `the list has our album, the camera's kind of name, and what was once recognised`() {
        val ours = foreignItem(1, "anything.jpg", folder = ImportedLibrary.ALBUM_PATH)
        val named = foreignItem(2)
        val custom = foreignItem(3, "ADAM0001.JPG")
        val phone = foreignItem(4, "IMG_0001.JPG")
        val all = listOf(ours, named, custom, phone)
        assertEquals("without access there is only our own", listOf(ours), fromCamera(listOf(ours), ImportHistory()))
        assertEquals(listOf(ours, named), fromCamera(all, ImportHistory()))
        val key = CameraFile(mediaInfo("ADAM0001.JPG")).key
        assertEquals(listOf(ours, named, custom), fromCamera(all, ImportHistory(seen = mapOf(key to 3L))))
        assertEquals("the id is another photo's by now", listOf(ours, named), fromCamera(all, ImportHistory(seen = mapOf(key to 4L))))
    }

    @Test
    fun `knows the names a camera gives`() {
        for (name in listOf("DSCF0001.JPG", "_DSF1234.RAF", "dscf0001 (2).jpg", "DSCF0001.MOV", "DSCF0001.HIF")) {
            assertTrue(name, CameraFileNames.isDefault(name))
        }
        for (name in listOf("DSCF001.JPG", "DSCF00012.JPG", "DSC_0001.JPG", "XDSCF0001.JPG", "DSCF0001.PNG", "DSCF0001-edit.JPG")) {
            assertFalse(name, CameraFileNames.isDefault(name))
        }
        assertTrue(CameraFileNames.isPossible("ADAM0001.JPG"))
        assertFalse(CameraFileNames.isPossible("Screenshot.png"))
    }

    @Test
    fun `reads each file once, whatever the time zone is later`() = runTest {
        val store = folder.newFile()
        val item = foreignItem(taken = null).copy(widthPx = null, modifiedAtSeconds = 5)
        val movie = foreignItem(2, taken = null).copy(kind = MediaKind.Movie)
        val local = parseExifDate("2026:07:01 12:30:15")!!
        val cache = PhotoFactsCache(store)
        cache.load()
        assertTrue(cache.isMissing(item))
        assertFalse(cache.isMissing(movie))
        assertFalse(cache.isMissing(foreignItem()))
        cache.learn(mapOf(item to PhotoFacts(local, 2048, 1365), foreignItem(3, taken = null) to null))
        assertFalse("could not be opened, not asked again for now", cache.isMissing(foreignItem(3, taken = null)))

        val reopened = PhotoFactsCache(store)
        reopened.load()
        assertFalse(reopened.isMissing(item))
        assertTrue(reopened.isMissing(foreignItem(3, taken = null)))
        assertTrue("changed since", reopened.isMissing(item.copy(modifiedAtSeconds = 6)))
        val tokyo = ZoneId.of("Asia/Tokyo")
        val complete = reopened.complete(item, tokyo)
        assertEquals(LocalDateTime.of(2026, 7, 1, 12, 30, 15).atZone(tokyo).toInstant().toEpochMilli(), complete.takenAtMillis)
        assertEquals(2048, complete.widthPx)
        assertNull(parseExifDate("0000:00:00 00:00:00"))
        assertNull(parseExifDate(null))
    }
}
