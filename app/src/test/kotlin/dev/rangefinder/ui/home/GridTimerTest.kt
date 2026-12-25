package dev.rangefinder.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class GridTimerTest {
    private val time = TestTimeSource()
    private val lines = mutableListOf<String>()
    private var requests = 5
    private val timer = GridTimer({ requests }, lines::add, time)

    @Test
    fun `reports each stage once, when the last cell on screen reaches it`() {
        timer.start("3 columns")
        timer.onVisible(listOf(1, 2))
        timer.laidOut()
        timer.onContent(1, CellContent.Sharpest)
        time += 100.milliseconds
        timer.onContent(2, CellContent.Color)
        requests++
        time += 100.milliseconds
        timer.onContent(2, CellContent.Sharpest)
        timer.onContent(3, CellContent.Sharpest)
        assertEquals(
            listOf(
                "grid: 3 columns, all 2 cells have at least the colour of their photo after 100 ms and 0 camera requests",
                "grid: 3 columns, all 2 cells have a picture after 200 ms and 1 camera requests",
                "grid: 3 columns, all 2 cells have the sharpest picture they need after 200 ms and 1 camera requests",
            ),
            lines,
        )
    }

    @Test
    fun `a cell that scrolled away does not count, and neither does the layout from before`() {
        timer.onVisible(listOf(1))
        timer.onContent(1, CellContent.Sharpest)
        timer.start("2 columns")
        timer.onVisible(listOf(1, 2))
        timer.onGone(1)
        timer.onContent(2, CellContent.Sharpest)
        timer.laidOut()
        assertEquals(emptyList<String>(), lines)
    }
}
