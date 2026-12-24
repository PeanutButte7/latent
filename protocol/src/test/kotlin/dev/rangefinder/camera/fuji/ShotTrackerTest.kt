package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.MediaHandle
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShotTrackerTest {
    private val time = TestTimeSource()
    private val shots = ShotTracker({ MediaHandle(it.params[0]) }, time)

    private fun preview() = shots.onEvent(CameraEvent(Ev.FUJI_PREVIEW_AVAILABLE, listOf(0)))
    private fun file(id: Int) = shots.onEvent(CameraEvent(Ev.OBJECT_ADDED, listOf(id)))

    @Test
    fun `late events of one photo are no sign of the next`() {
        val first = shots.begin(100)
        shots.onCounter(99)
        assertTrue(first.taken.isCompleted)
        val second = shots.begin(100) // the counter as last read before the first photo
        preview()
        file(1)
        shots.onCounter(99)
        assertTrue(first.previewSize.isCompleted)
        assertEquals(MediaHandle(1), first.handle.getCompleted())
        assertFalse(second.taken.isCompleted)
        shots.onCounter(98)
        assertTrue(second.taken.isCompleted)
        preview()
        file(2)
        assertEquals(MediaHandle(2), second.handle.getCompleted())
    }

    @Test
    fun `the second file of a photo is no sign of the next`() {
        shots.begin(null)
        preview()
        file(1)
        val second = shots.begin(null)
        file(2)
        assertFalse(second.taken.isCompleted)
        preview()
        assertTrue(second.taken.isCompleted)
    }

    @Test
    fun `an old photo claims nothing`() {
        val first = shots.begin(100)
        time += 6.seconds
        val second = shots.begin(100)
        file(5)
        assertFalse(first.handle.isCompleted)
        assertTrue(second.taken.isCompleted)
    }

    @Test
    fun `a refused photo leaves the one before it as the last`() {
        val first = shots.begin(100)
        val second = shots.begin(100)
        shots.discard(second)
        assertEquals(first, shots.last)
    }
}
