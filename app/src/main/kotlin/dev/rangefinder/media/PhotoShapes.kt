package dev.rangefinder.media

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers which way up every photo belongs and its average colour, in a text file that grows by a
 * line for each, so the grid is laid out and coloured in from the first frame on the next visit.
 *
 * Keyed by name and time only. The size in [MediaKey] can change once the camera has sent the file.
 */
class PhotoShapes(private val file: File, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Mutex()
    private var loaded = false
    private val byFile = ConcurrentHashMap<String, PhotoShape>()

    /** The RAW and the JPEG of one shot have different file names, but the same orientation. */
    private val byShot = ConcurrentHashMap<String, PhotoShape>()

    /** Of the thumbnail, as 0xRRGGBB. */
    private val colors = ConcurrentHashMap<String, Int>()

    suspend fun load() = withContext(dispatcher) {
        lock.withLock {
            if (loaded) return@withLock
            loaded = true
            try {
                if (file.exists()) file.forEachLine(action = ::readLine)
            } catch (_: IOException) {
                // Learned again as images arrive.
            }
        }
    }

    /** What is known about [photo], or about the other half of a RAW and JPEG pair. */
    fun find(photo: CameraFile): PhotoShape? = byFile[photo.nameAndTime]
        ?: byShot[photo.shot]?.let { other ->
            // The other half may be cropped to another format: only take which way round it is.
            val (width, height) = turnedLike(other, photo.info) ?: return other
            PhotoShape(other.orientation, width, height)
        }

    /** False if this was known already. */
    suspend fun learn(photo: CameraFile, shape: PhotoShape): Boolean {
        if (byFile.put(photo.nameAndTime, shape) == shape) return false
        byShot[photo.shot] = shape
        append("${photo.nameAndTime}\t${shape.orientation}\t${shape.width}\t${shape.height}\n")
        return true
    }

    fun findColor(photo: CameraFile): Int? = colors[photo.nameAndTime]

    suspend fun learnColor(photo: CameraFile, color: Int) {
        if (colors.put(photo.nameAndTime, color) != color) append("${photo.nameAndTime}\t$color\n")
    }

    private suspend fun append(line: String) {
        withContext(dispatcher) {
            lock.withLock {
                try {
                    file.appendText(line)
                } catch (_: IOException) {
                    // Only costs a worse first layout next time.
                }
            }
        }
    }

    private fun readLine(line: String) {
        val parts = line.split('\t')
        if (parts.size == 2) parts[1].toIntOrNull()?.let { colors[parts[0]] = it }
        if (parts.size != 4) return
        val orientation = parts[1].toIntOrNull()?.takeIf { it in 1..8 } ?: return
        val width = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return
        val height = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return
        val shape = PhotoShape(orientation, width, height)
        byFile[parts[0]] = shape
        byShot[shotOf(parts[0].substringBeforeLast('|'), parts[0].substringAfterLast('|'))] = shape
    }
}
