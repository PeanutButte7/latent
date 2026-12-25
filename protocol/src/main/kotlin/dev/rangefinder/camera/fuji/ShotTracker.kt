package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.MediaHandle
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One press of the shutter and what the camera has said about it so far.
 * [exposure] is how long it takes by itself, self-timer included.
 * [latest] is when it was pressed or, from then on, when the camera was done taking it.
 */
internal class Shot(var latest: TimeMark, val shotsBefore: Long?, val exposure: Duration) {
    /** Completes with the sign that showed the photo was taken. */
    val taken = CompletableDeferred<String>()

    /** Completes with the size in bytes when the preview is ready to be fetched; 0 if the camera gave none. */
    val previewSize = CompletableDeferred<Int>()

    /** The new file; null if the camera says there is one, but not which. */
    val handle = CompletableDeferred<MediaHandle?>()

    /** What the camera itself calls the new file, once it has announced one. */
    @Volatile
    var objectId: Int? = null
}

/**
 * Tells which photo an event belongs to. Events do not say, and those of one photo can arrive after
 * the next has been asked for, where they must not pass for a sign of the new one.
 */
internal class ShotTracker(
    /** The handle for the file an event announces, if known. Called exactly once for every new file. */
    private val nameFile: (CameraEvent) -> MediaHandle?,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    private var previous: Shot? = null

    @get:Synchronized
    var last: Shot? = null
        private set

    /** Whether the last shot follows closely on another. */
    @get:Synchronized
    val isBurst get() = recentPrevious() != null

    /** How long ago the photo before the last one was done, unless that was a while ago. */
    @get:Synchronized
    val sincePrevious: Duration? get() = recentPrevious()?.latest?.elapsedNow()

    @Synchronized
    fun begin(shotsRemaining: Long?, exposure: Duration = Duration.ZERO): Shot {
        val before = last?.takeIf { it.latest.elapsedNow() < RECENT }
        // The counter may still have to come down for the previous photo.
        val counter = before?.shotsBefore?.let { minOf(it - 1, shotsRemaining ?: it) } ?: shotsRemaining
        previous = last
        return Shot(time.markNow(), counter, exposure).also { last = it }
    }

    @Synchronized
    fun finish(shot: Shot) {
        shot.latest = time.markNow()
    }

    /** The camera refused to take [shot]. */
    @Synchronized
    fun discard(shot: Shot) {
        shot.handle.complete(null)
        if (last === shot) {
            last = previous
            previous = null
        }
    }

    @Synchronized
    fun onCounter(shotsRemaining: Long?) {
        val shot = last ?: return
        if (shotsRemaining != null && shot.shotsBefore != null && shotsRemaining < shot.shotsBefore) {
            shot.taken.complete("shots remaining")
        }
    }

    @Synchronized
    fun onEvent(event: CameraEvent) {
        val isFile = event.code == Ev.OBJECT_ADDED || event.code == Ev.FUJI_OBJECT_ADDED
        // Also for a photo taken on the camera itself.
        val handle = if (isFile) nameFile(event) else null
        val shot = last ?: return
        val before = recentPrevious()
        when (event.code) {
            Ev.FUJI_PREVIEW_AVAILABLE -> {
                // On an X100V: object, object again, size, zero.
                val size = event.params.getOrNull(2) ?: 0
                if (before?.previewSize?.complete(size) != true) {
                    shot.previewSize.complete(size)
                    shot.taken.complete("preview available")
                }
            }

            Ev.OBJECT_ADDED, Ev.FUJI_OBJECT_ADDED -> {
                val owner = before?.takeIf { !it.handle.isCompleted } ?: shot
                if (owner.objectId == null) owner.objectId = event.params.firstOrNull()?.takeIf { it != 0 }
                if (before?.handle?.complete(handle) == true) return
                shot.handle.complete(handle)
                // Raw and JPEG are two files. On a camera that announces previews, the second file
                // of the previous photo must not count as this one.
                if (before == null || !before.previewSize.isCompleted) shot.taken.complete("file added")
            }

            Ev.CAPTURE_COMPLETE -> if (before == null) shot.taken.complete("capture complete")
        }
    }

    private fun recentPrevious() = previous?.takeIf { it.latest.elapsedNow() < RECENT }

    private companion object {
        /** Longer than a camera takes to write a photo and tell us. */
        val RECENT = 5.seconds
    }
}
