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
 * Remembers which way up every photo belongs, in a text file that grows by a line per photo, so the
 * grid is laid out correctly from the first frame on the next visit.
 *
 * Keyed by name and time only. The size in [MediaKey] can change once the camera has sent the file.
 */
class PhotoShapes(private val file: File, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val lock = Mutex()
    private var loaded = false
    private val byFile = ConcurrentHashMap<String, PhotoShape>()

    /** The RAW and the JPEG of one shot have different file names, but the same orientation. */
    private val byShot = ConcurrentHashMap<String, PhotoShape>()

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
        withContext(dispatcher) {
            lock.withLock {
                try {
                    file.appendText("${photo.nameAndTime}\t${shape.orientation}\t${shape.width}\t${shape.height}\n")
                } catch (_: IOException) {
                    // Only costs a worse first layout next time.
                }
            }
        }
        return true
    }

    private fun readLine(line: String) {
        val parts = line.split('\t')
        if (parts.size != 4) return
        val orientation = parts[1].toIntOrNull()?.takeIf { it in 1..8 } ?: return
        val width = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return
        val height = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return
        val shape = PhotoShape(orientation, width, height)
        byFile[parts[0]] = shape
        byShot[shotOf(parts[0].substringBeforeLast('|'), parts[0].substringAfterLast('|'))] = shape
    }
}
