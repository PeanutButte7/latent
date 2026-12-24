package dev.rangefinder.camera.fake

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.flow.MutableSharedFlow
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

internal class FakeFile(val info: MediaInfo, val scene: Scene)

/** The memory card. Outlives a connection, so photos taken in one session are there in the next. */
internal class FakeCard(itemCount: Int, private val clock: () -> Long) {
    private val files = LinkedHashMap<MediaHandle, FakeFile>()
    private var nextHandle = 1
    private var nextFileNumber = 4127
    private val random = Random(100)

    val added = MutableSharedFlow<MediaHandle>(extraBufferCapacity = 64)

    init {
        captureTimes(itemCount).forEachIndexed { index, time ->
            // Every 11th item is the RAW half of the JPEG shot just before it.
            val pairedJpeg = files.values.lastOrNull()?.info
                ?.takeIf { index % 11 == 10 && it.kind == MediaKind.Jpeg }
            when {
                pairedJpeg != null -> store(
                    MediaKind.Raw,
                    files.getValue(pairedJpeg.handle).scene,
                    pairedJpeg.capturedAtMillis ?: time,
                    portrait = pairedJpeg.isPortrait(),
                    baseName = pairedJpeg.fileName.substringBefore('.'),
                )
                index % 40 == 25 -> store(MediaKind.Movie, Scene(nextHandle), time)
                else -> store(MediaKind.Jpeg, Scene(nextHandle), time, portrait = random.nextInt(4) == 0)
            }
        }
    }

    @Synchronized
    fun handlesNewestFirst(): List<MediaHandle> = files.keys.reversed()

    @Synchronized
    fun file(handle: MediaHandle): FakeFile = files[handle]
        ?: throw CameraException.Rejected(PtpCode.INVALID_OBJECT_HANDLE, "No file with handle ${handle.value}")

    /** Records a new shot and announces it on [added]. */
    fun addCapture(kind: MediaKind, scene: Scene): MediaHandle =
        store(kind, scene, clock()).also { added.tryEmit(it) }

    @Synchronized
    private fun store(
        kind: MediaKind,
        scene: Scene,
        capturedAt: Long,
        portrait: Boolean = false,
        baseName: String = "DSCF%04d".format(nextFileNumber++),
    ): MediaHandle {
        val handle = MediaHandle(nextHandle++)
        val (extension, size) = when (kind) {
            MediaKind.Raw -> "RAF" to random.nextLong(47_000_000, 56_000_000)
            MediaKind.Movie -> "MOV" to random.nextLong(90_000_000, 900_000_000)
            else -> "JPG" to random.nextLong(5_000_000, 8_500_000)
        }
        val (long, short) = if (kind == MediaKind.Movie) 3840 to 2160 else 6240 to 4160
        val info = MediaInfo(
            handle = handle,
            fileName = "$baseName.$extension",
            kind = kind,
            sizeBytes = size,
            widthPx = if (portrait) short else long,
            heightPx = if (portrait) long else short,
            capturedAtMillis = capturedAt,
        )
        files[handle] = FakeFile(info, scene)
        return handle
    }

    /** [count] ascending daytime timestamps spread over the [DAYS] days before today. */
    private fun captureTimes(count: Int): List<Long> {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
        return (0 until count).groupBy { it * DAYS / count }.flatMap { (day, shots) ->
            val morning = today.minusDays((DAYS - day).toLong()).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
            val slot = DAYLIGHT_MILLIS / shots.size
            shots.indices.map { morning + it * slot + random.nextLong(slot) }
        }
    }

    private companion object {
        const val DAYS = 23
        const val DAYLIGHT_MILLIS = 10 * 60 * 60 * 1000L
    }
}

internal fun MediaInfo.isPortrait() = (heightPx ?: 0) > (widthPx ?: 0)

internal object PtpCode {
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val ACCESS_DENIED = 0x200F
    const val DEVICE_BUSY = 0x2019
    const val INVALID_DEVICE_PROP_VALUE = 0x201C
}
