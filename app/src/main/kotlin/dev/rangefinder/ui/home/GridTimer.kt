package dev.rangefinder.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How much of its photo a cell shows, least first. */
internal enum class CellContent(val inWords: String) {
    Color("at least the colour of their photo"),
    Picture("a picture"),
    Sharpest("the sharpest picture they need"),
}

/**
 * Tells the diagnostics log how long a screen full of photos takes, until every cell on screen has
 * reached each stage of [CellContent]. Starts over with every change of columns.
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
    private val cells = HashMap<Long, CellContent>()
    private var visible: List<Long> = emptyList()
    private var what = ""
    private var started: TimeMark? = null
    private var requestsBefore = 0
    private var reported = 0
    private var isLaidOut = false

    /** Every photo on screen has had a picture at least once. */
    var hasPictures by mutableStateOf(false)
        private set

    /** [what] is asked for from now on. Call [laidOut] once the cells on screen are those of the new layout. */
    fun start(what: String) {
        this.what = what
        started = timeSource.markNow()
        requestsBefore = requests()
        reported = 0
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

    /** What the cell of photo [id] shows now. */
    fun onContent(id: Long, content: CellContent) {
        // The colour may be learned from the very picture that is on screen by then.
        if (content != CellContent.Color || id !in cells) cells[id] = content
        check()
    }

    fun onGone(id: Long) {
        cells -= id
    }

    private fun check() {
        val since = started ?: return
        if (!isLaidOut || visible.isEmpty()) return
        while (reported < CellContent.entries.size) {
            val next = CellContent.entries[reported]
            if (!visible.all { id -> cells[id]?.let { it >= next } == true }) return
            reported++
            if (next == CellContent.Picture) hasPictures = true
            log(
                "grid: $what, all ${visible.size} cells have ${next.inWords} after " +
                    "${since.elapsedNow().inWholeMilliseconds} ms and ${requests() - requestsBefore} camera requests",
            )
        }
        started = null
    }
}
