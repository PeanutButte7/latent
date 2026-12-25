package dev.rangefinder.ui.home

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

/** Where every photo of a grid goes: which column, how far down, how tall. */
internal class MasonryPlan(
    val columns: Int,
    val width: Int,
    val gap: Int,
    val lanes: IntArray,
    val tops: IntArray,
    val heights: IntArray,
) {
    val count get() = lanes.size

    /** Of the longest column. */
    val height = lanes.indices.maxOfOrNull { bottom(it) } ?: 0

    fun bottom(index: Int) = tops[index] + heights[index]

    // Spreads the pixels left over by the division, so that the columns end flush with the edge.
    fun left(index: Int) = laneStart(lanes[index])
    fun width(index: Int) = laneWidth(lanes[index])

    private fun laneStart(lane: Int) = (width + gap) * lane / columns
    private fun laneWidth(lane: Int) = laneStart(lane + 1) - gap - laneStart(lane)

    /** Indices of all photos that overlap the stretch [from] until [until], in list order. */
    fun between(from: Int, until: Int): List<Int> =
        lanes.indices.filter { tops[it] < until && bottom(it) > from }

    /** The photo at a point, or the closest one if that is a gap. -1 if there are none. */
    fun nearest(x: Float, y: Float): Int {
        fun distance(value: Float, start: Int, size: Int) =
            maxOf(start - value, value - (start + size), 0f)
        return lanes.indices.minByOrNull {
            val dx = distance(x, left(it), width(it))
            val dy = distance(y, tops[it], heights[it])
            dx * dx + dy * dy
        } ?: -1
    }

    companion object {
        /**
         * Puts each photo in the column that is shortest so far. The first [fixed] photos keep the
         * column they have in [fixedLanes], so that a photo turning out to have another shape
         * than expected never makes those on screen change columns.
         */
        fun create(
            ratios: FloatArray,
            columns: Int,
            width: Int,
            gap: Int,
            fixedLanes: IntArray? = null,
            fixed: Int = 0,
        ): MasonryPlan {
            val lanes = IntArray(ratios.size)
            val tops = IntArray(ratios.size)
            val heights = IntArray(ratios.size)
            val ends = IntArray(columns)
            // The same height in every column, whatever pixels the division left over.
            val columnWidth = (width - gap * (columns - 1)) / columns.toFloat()
            for (index in ratios.indices) {
                val lane =
                    if (fixedLanes != null && index < fixed) fixedLanes[index]
                    else ends.indices.minBy { ends[it] }
                lanes[index] = lane
                tops[index] = ends[lane]
                heights[index] = (columnWidth / ratios[index]).roundToInt().coerceAtLeast(1)
                ends[lane] += heights[index] + gap
            }
            return MasonryPlan(columns, width, gap, lanes, tops, heights)
        }
    }
}

/**
 * At the highest density every cell is a square and photos are cropped to it. All cells being the
 * same height, the shortest column is always the next one, so the masonry becomes a regular grid.
 */
internal fun isSquareLayout(columns: Int) = columns == MAX_COLUMNS

/** What a grid shows, independent of how it is laid out. */
@Immutable
internal class MasonryContent(val ids: LongArray, val ratio: (index: Int) -> Float) {
    private val indexById = HashMap<Long, Int>(ids.size * 2).also { map -> ids.forEachIndexed { i, id -> map[id] = i } }
    val size get() = ids.size
    fun indexOf(id: Long) = indexById[id] ?: -1
    fun ratios(columns: Int) = if (isSquareLayout(columns)) FloatArray(size) { 1f } else FloatArray(size, ratio)

    /** How much of the photo's height its cell shows; the rest is cropped equally above and below. */
    fun shownHeight(index: Int, columns: Int) = if (isSquareLayout(columns)) ratio(index).coerceAtMost(1f) else 1f
}

/**
 * The arithmetic of a scrolling masonry grid, without any Compose in it.
 *
 * Photos are laid out by the shape they are expected to have, and some turn out different. Then
 * this decides what may move: see [correct].
 */
internal class MasonryScroll(private var restored: MasonryAnchor? = null) {
    var content: MasonryContent? = null
        private set
    var plan: MasonryPlan? = null
        private set
    var scroll = 0
        private set
    var viewportHeight = 0
        private set
    private var bottomPadding = 0
    private var ratios = FloatArray(0)

    /**
     * The place at the top edge that the last change of layout kept, until the user scrolls. That photo
     * may end up in another column, or the list too short to scroll that far; picking a new one from
     * what is at the top then would drift by a row with every change. Not for a pinch: there it is what
     * is under the fingers at the moment that stays.
     */
    private var held: MasonryAnchor? = null

    val maxScroll get() = ((plan?.height ?: 0) + bottomPadding - viewportHeight).coerceAtLeast(0)

    fun visible(margin: Int = 0): List<Int> =
        plan?.between(scroll - margin, scroll + viewportHeight + margin).orEmpty()

    /** Returns how much of [delta] was possible. */
    fun scrollBy(delta: Int): Int {
        val before = scroll
        scroll = (scroll + delta).coerceIn(0, maxScroll)
        if (scroll != before) held = null
        return scroll - before
    }

    /**
     * Lays everything out anew if there are other photos, columns or dimensions than before. The
     * photo at ([focusX], [focusY]) in the viewport, by default the top left one, stays there.
     */
    fun prepare(
        content: MasonryContent,
        columns: Int,
        width: Int,
        height: Int,
        gap: Int,
        bottomPadding: Int,
        focusX: Float = 0f,
        focusY: Float = 0f,
    ) {
        val old = plan
        viewportHeight = height
        this.bottomPadding = bottomPadding
        if (old != null && this.content === content && old.columns == columns && old.width == width && old.gap == gap) {
            scroll = scroll.coerceIn(0, maxScroll)
            return
        }
        // At the very top it stays at the top, so that new photos show.
        val atTopEdge = focusX == 0f && focusY == 0f
        val showsNew = scroll == 0 && this.content !== content
        val anchor = when {
            old == null -> restored
            atTopEdge && !showsNew && held.isIn(content) -> held
            atTopEdge && scroll == 0 -> null
            else -> anchorAt(focusX, focusY, content)
        }
        held = anchor.takeIf { atTopEdge }
        restored = null
        this.content = content
        ratios = content.ratios(columns)
        val new = MasonryPlan.create(ratios, columns, width, gap)
        plan = new
        val index = anchor?.let { content.indexOf(it.id) } ?: -1
        val target = if (index < 0) 0f else {
            var fraction = anchor!!.fraction
            // Under a finger it is the same spot of the photo that stays, whatever part is cropped.
            if (old != null && focusY != 0f) {
                val magnified = content.shownHeight(index, old.columns) / content.shownHeight(index, columns)
                fraction = (0.5f + (fraction - 0.5f) * magnified).coerceIn(0f, 1f)
            }
            new.tops[index] + fraction * new.heights[index] - focusY
        }
        scroll = target.roundToInt().coerceIn(0, maxScroll)
    }

    private fun MasonryAnchor?.isIn(content: MasonryContent) = this != null && content.indexOf(id) >= 0

    /** The photo at a point of the viewport and how far down it that point is, for finding it again. */
    fun anchorAt(x: Float = 0f, y: Float = 0f, among: MasonryContent? = null): MasonryAnchor? {
        val plan = plan ?: return restored
        val content = content ?: return null
        val nearest = plan.nearest(x, scroll + y)
        if (nearest < 0) return null
        val index = if (among == null || among.indexOf(content.ids[nearest]) >= 0) nearest
        else visible().firstOrNull { among.indexOf(content.ids[it]) >= 0 } ?: return null
        val fraction = (scroll + y - plan.tops[index]) / plan.heights[index]
        return MasonryAnchor(content.ids[index], fraction.coerceIn(0f, 1f))
    }

    /** Id of the photo at a point of the viewport, or the closest one on screen. */
    fun idNear(x: Float, y: Float): Long? {
        val index = plan?.nearest(x, (scroll + y).coerceIn(scroll.toFloat(), (scroll + viewportHeight).toFloat())) ?: -1
        return content?.ids?.getOrNull(index)
    }

    /**
     * Gives photos the shape they turned out to have, and returns whether anything changed.
     *
     * - Below the screen that is free: nobody sees it.
     * - On screen it waits while the user is touching or scrolling ([busy]); until then the photo
     *   is shown whole inside the cell it has. No photo on screen changes columns, and the
     *   scroll position makes up for the movement that most of them have in common.
     * - Above the screen it would push one column against the others. With several columns such
     *   photos wait until they come into view or everything is laid out anew.
     *
     * Square cells do not depend on the shape of their photo, so there nothing ever changes.
     */
    fun correct(busy: Boolean): Boolean {
        val old = plan ?: return false
        val content = content ?: return false
        if (isSquareLayout(old.columns)) return false
        val top = scroll
        val end = scroll + viewportHeight
        var changed = false
        for (index in ratios.indices) {
            val ratio = content.ratio(index)
            if (ratio == ratios[index]) continue
            val below = old.tops[index] >= end
            val above = old.bottom(index) <= top
            if (below || (!busy && (!above || old.columns == 1))) {
                ratios[index] = ratio
                changed = true
            }
        }
        if (!changed) return false
        val seen = old.between(top, end)
        val new = MasonryPlan.create(ratios, old.columns, old.width, old.gap, old.lanes, (seen.lastOrNull() ?: -1) + 1)
        plan = new
        if (scroll > 0 && seen.isNotEmpty()) {
            // Of a photo cut off at the top it is the lower edge that is on screen.
            val moves = seen.map {
                if (old.tops[it] < top) new.bottom(it) - old.bottom(it) else new.tops[it] - old.tops[it]
            }.sorted()
            scroll = (scroll + moves[moves.size / 2]).coerceIn(0, maxScroll)
        } else {
            scroll = scroll.coerceIn(0, maxScroll)
        }
        return true
    }
}

/** A place in the list that survives another layout: [fraction] of the way down the cell of photo [id]. */
internal data class MasonryAnchor(val id: Long, val fraction: Float)
