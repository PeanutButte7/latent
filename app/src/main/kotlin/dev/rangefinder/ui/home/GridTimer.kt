package dev.rangefinder.ui.home

import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Tells the diagnostics log how long a screen full of photos takes: until every cell on screen shows
 * a picture, and until every one is as sharp as it gets. Starts over with every change of columns.
 *
 * All calls come from the main thread.
 *
 * @param requests how many requests the camera has answered so far.
 */
internal class GridTimer(
    private val requests: () -> Int,
    private val log: (String) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val pictures = HashSet<Long>()
    private val sharp = HashSet<Long>()
    private var visible: List<Long> = emptyList()
    private var what = ""
    private var started: TimeMark? = null
    private var requestsBefore = 0
    private var hasPictures = false
    private var isLaidOut = false

    /** [what] is asked for from now on. Call [laidOut] once the cells on screen are those of the new layout. */
    fun start(what: String) {
        this.what = what
        started = timeSource.markNow()
        requestsBefore = requests()
        hasPictures = false
        isLaidOut = false
    }

    fun laidOut() {
        isLaidOut = true
        check()
    }

    fun onVisible(ids: List<Long>) {
        visible = ids
        check()
    }

    /** The cell of photo [id] shows its thumbnail, or its preview if [isSharp]. */
    fun onPicture(id: Long, isSharp: Boolean) {
        pictures += id
        if (isSharp) sharp += id else sharp -= id
        check()
    }

    fun onGone(id: Long) {
        pictures -= id
        sharp -= id
    }

    private fun check() {
        val since = started ?: return
        if (!isLaidOut || visible.isEmpty()) return
        if (!hasPictures && pictures.containsAll(visible)) {
            hasPictures = true
            report("a picture", since)
        }
        if (hasPictures && sharp.containsAll(visible)) {
            started = null
            report("its sharpest picture", since)
        }
    }

    private fun report(state: String, since: TimeMark) = log(
        "grid: $what, all ${visible.size} cells have $state after ${since.elapsedNow().inWholeMilliseconds} ms " +
            "and ${requests() - requestsBefore} camera requests",
    )
}
