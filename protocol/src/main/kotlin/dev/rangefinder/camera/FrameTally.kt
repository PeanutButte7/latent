package dev.rangefinder.camera

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Counts live-view frames and sums them up every [period], to tell a slow camera from a slow screen. */
class FrameTally(private val period: Duration = 5.seconds, private val time: TimeSource = TimeSource.Monotonic) {
    private var since = time.markNow()
    private var frames = 0
    private var longest = Duration.ZERO

    /** Adds a frame that came [gap] after the one before; returns a summary when one is due. */
    fun add(gap: Duration): String? {
        frames++
        longest = maxOf(longest, gap)
        val elapsed = since.elapsedNow()
        if (elapsed < period) return null
        val summary = "$frames frames in ${elapsed.inWholeMilliseconds} ms, longest gap ${longest.inWholeMilliseconds} ms"
        since = time.markNow()
        frames = 0
        longest = Duration.ZERO
        return summary
    }
}
