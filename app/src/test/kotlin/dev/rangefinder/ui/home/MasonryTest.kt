package dev.rangefinder.ui.home

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MasonryTest {
    private val portrait = 2 / 3f
    private val landscape = 1.5f

    private class Card(val ratios: FloatArray, firstId: Long = 0) {
        val content = MasonryContent(LongArray(ratios.size) { firstId + it }) { ratios[it] }
    }

    private fun card(count: Int = 1631) = Card(FloatArray(count) { if (it % 3 == 1) landscape else portrait })

    private fun MasonryScroll.show(card: Card, columns: Int, focusX: Float = 0f, focusY: Float = 0f) =
        prepare(card.content, columns, 1080, 1800, 4, 300, focusX, focusY)

    /** Where a photo is on screen. */
    private fun MasonryScroll.y(id: Long) = plan!!.tops[content!!.indexOf(id)] - scroll

    @Test
    fun `columns fill the width, nothing overlaps and the shortest column is next`() {
        for (columns in 1..3) {
            val ratios = FloatArray(50) { if (it % 3 == 1) landscape else portrait }
            val plan = MasonryPlan.create(ratios, columns, 1081, 4)
            for (index in ratios.indices) {
                assertEquals(ratios[index], plan.width(index) / plan.heights[index].toFloat(), 0.01f)
                val inLane = (0 until index).filter { plan.lanes[it] == plan.lanes[index] }
                assertEquals(inLane.maxOfOrNull { plan.bottom(it) + 4 } ?: 0, plan.tops[index])
                assertTrue((0 until index).all { plan.tops[it] <= plan.tops[index] })
            }
            assertEquals(0, plan.lanes.indices.minOf { plan.left(it) })
            assertEquals(1081, plan.lanes.indices.maxOf { plan.left(it) + plan.width(it) })
        }
    }

    @Test
    fun `scrolling stops at the ends`() {
        val scroll = MasonryScroll().apply { show(card(), 3) }
        assertEquals(0, scroll.scrollBy(-50))
        assertEquals(70, scroll.scrollBy(70))
        scroll.scrollBy(Int.MAX_VALUE / 2)
        assertEquals(scroll.plan!!.height + 300 - 1800, scroll.scroll)
        assertEquals(0, scroll.scrollBy(1))
    }

    @Test
    fun `the photo under the fingers stays there when the columns change`() {
        val scroll = MasonryScroll()
        val card = card()
        scroll.show(card, 3)
        scroll.scrollBy(40_000)
        for (columns in listOf(2, 1, 2, 3, 1)) {
            val anchor = scroll.anchorAt(700f, 900f)!!
            scroll.show(card, columns, 700f, 900f)
            val index = scroll.content!!.indexOf(anchor.id)
            val top = scroll.y(anchor.id)
            assertTrue("$columns columns", 900f in top - 1f..top + scroll.plan!!.heights[index] + 1f)
        }
    }

    @Test
    fun `the same spot of a cropped photo stays under the fingers`() {
        val card = Card(FloatArray(300) { portrait })
        val scroll = MasonryScroll().apply { show(card, 2); scrollBy(20_000) }
        // Two thirds down a photo, which is shown in the square as well.
        val index = scroll.visible().first { scroll.y(it.toLong()) in 0..1000 }
        val plan = scroll.plan!!
        val y = scroll.y(index.toLong()) + plan.heights[index] * 2 / 3f
        val x = plan.left(index) + 10f
        scroll.show(card, 3, x, y)
        // 2:3 cropped to a square loses a sixth at the top and at the bottom.
        val square = scroll.plan!!.heights[index]
        assertEquals(y, scroll.y(index.toLong()) + (2 / 3f - 1 / 6f) * 1.5f * square, 1f)
        scroll.show(card, 2, scroll.plan!!.left(index) + 10f, y)
        assertEquals(y, scroll.y(index.toLong()) + scroll.plan!!.heights[index] * 2 / 3f, 1f)
    }

    @Test
    fun `three columns are a regular grid of squares`() {
        val card = card(100)
        val scroll = MasonryScroll().apply { show(card, 3) }
        val plan = scroll.plan!!
        for (index in 0 until 100) {
            assertEquals(index % 3, plan.lanes[index])
            assertEquals(plan.tops[index - index % 3], plan.tops[index])
            assertTrue(abs(plan.width(index) - plan.heights[index]) <= 1)
        }
    }

    @Test
    fun `learning a shape moves nothing in the square grid, and counts when leaving it`() {
        val card = card()
        val scroll = MasonryScroll().apply { show(card, 3); scrollBy(20_000) }
        val seen = scroll.visible()
        val before = scroll.plan
        card.ratios[seen[4]] = 1.2f
        assertFalse(scroll.correct(busy = false))
        assertTrue(before === scroll.plan)
        scroll.show(card, 2)
        val plan = scroll.plan!!
        assertEquals(1.2f, plan.width(seen[4]) / plan.heights[seen[4]].toFloat(), 0.01f)
    }

    @Test
    fun `cycling through the columns comes back to the same row`() {
        val card = card()
        val scroll = MasonryScroll().apply { show(card, 3); scrollBy(20_000) }
        val before = scroll.scroll
        for (columns in listOf(2, 1, 3)) scroll.show(card, columns)
        assertTrue("from $before to ${scroll.scroll}", abs(before - scroll.scroll) <= 1080 / 3)
    }

    @Test
    fun `cycling through the columns comes back to the exact same place`() {
        val card = card()
        for (start in 5_000..200_000 step 1_237) {
            val scroll = MasonryScroll().apply { show(card, 3); scrollBy(start) }
            val before = scroll.scroll
            repeat(2) { for (columns in listOf(2, 1, 3)) scroll.show(card, columns) }
            assertTrue("from $before to ${scroll.scroll}", abs(before - scroll.scroll) <= 1)
        }
    }

    @Test
    fun `cycling at the very end comes back to the end`() {
        val card = card(100)
        val scroll = MasonryScroll().apply { show(card, 3); scrollBy(1_000_000) }
        val before = scroll.scroll
        for (columns in listOf(2, 1, 3)) scroll.show(card, columns)
        assertTrue("from $before to ${scroll.scroll}", abs(before - scroll.scroll) <= 1)
    }

    @Test
    fun `learning shapes while cycling does not lose the place`() {
        val card = card()
        val scroll = MasonryScroll().apply { show(card, 3); scrollBy(40_000) }
        val before = scroll.scroll
        scroll.show(card, 2)
        for (index in scroll.visible().filter { it % 2 == 0 }) card.ratios[index] = landscape
        assertTrue(scroll.correct(busy = false))
        for (columns in listOf(1, 3)) scroll.show(card, columns)
        assertTrue("from $before to ${scroll.scroll}", abs(before - scroll.scroll) <= 1)
    }

    @Test
    fun `after scrolling, the next change of columns keeps the new place`() {
        val card = card()
        val scroll = MasonryScroll().apply { show(card, 3); scrollBy(40_000); show(card, 2) }
        scroll.scrollBy(5_000)
        val seen = scroll.anchorAt()!!.id
        scroll.show(card, 1)
        assertEquals(seen, scroll.anchorAt()!!.id)
    }

    @Test
    fun `comes back to the same place after being recreated`() {
        val card = card()
        val before = MasonryScroll().apply { show(card, 3); scrollBy(31_234) }
        val after = MasonryScroll(before.anchorAt()).apply { show(card, 3) }
        assertTrue(abs(before.scroll - after.scroll) <= 1)
        assertArrayEquals(before.plan!!.lanes, after.plan!!.lanes)
    }

    @Test
    fun `new photos show at the top, and do not disturb someone further down`() {
        val card = card(100)
        val more = Card(floatArrayOf(portrait, landscape) + card.ratios, firstId = -2)
        val top = MasonryScroll().apply { show(card, 2); show(more, 2) }
        assertEquals(0, top.scroll)
        val further = MasonryScroll().apply { show(card, 2); scrollBy(9_000) }
        val seen = further.anchorAt()!!.id
        val y = further.y(seen)
        further.show(more, 2)
        assertTrue(abs(y - further.y(seen)) <= 1)
    }

    @Test
    fun `correcting a photo on screen waits for the finger and changes no columns`() {
        val card = card()
        val scroll = MasonryScroll().apply { show(card, 2); scrollBy(20_000) }
        val seen = scroll.visible()
        val lanes = seen.map { scroll.plan!!.lanes[it] }
        val changed = seen[seen.size / 2]
        card.ratios[changed] = if (card.ratios[changed] == portrait) landscape else portrait
        assertFalse(scroll.correct(busy = true))
        val others = seen.filter { scroll.plan!!.lanes[it] != scroll.plan!!.lanes[changed] }
        val before = others.map { scroll.y(it.toLong()) }
        assertTrue(scroll.correct(busy = false))
        assertEquals(lanes, seen.map { scroll.plan!!.lanes[it] })
        assertEquals("the other columns do not move", before, others.map { scroll.y(it.toLong()) })
        assertFalse(scroll.correct(busy = false))
    }

    @Test
    fun `corrections off screen move nothing on screen`() {
        for (columns in 1..3) {
            val card = card()
            val scroll = MasonryScroll().apply { show(card, columns); scrollBy(30_000) }
            val seen = scroll.visible()
            val before = seen.map { scroll.y(it.toLong()) }
            for (index in card.ratios.indices) if (index !in seen) card.ratios[index] = landscape
            scroll.correct(busy = false)
            assertEquals(before, seen.map { scroll.y(it.toLong()) })
        }
    }

    @Test
    fun `in one column a photo cut off at the top shrinks upwards`() {
        val card = Card(FloatArray(20) { portrait })
        val scroll = MasonryScroll().apply { show(card, 1); scrollBy(1_000) }
        val next = scroll.y(1)
        card.ratios[0] = landscape
        scroll.correct(busy = false)
        assertEquals(next, scroll.y(1))
    }

    @Test
    fun `finds the photo at a point, also in a gap and outside`() {
        val scroll = MasonryScroll().apply { show(card(30), 3) }
        assertEquals(0L, scroll.idNear(5f, 5f))
        assertEquals(1L, scroll.idNear(500f, 5f))
        assertEquals(0L, scroll.idNear(-40f, -90f))
        assertNull(MasonryScroll().idNear(5f, 5f))
    }
}
