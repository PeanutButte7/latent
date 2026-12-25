package dev.rangefinder.ui.home

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.layout.LazyLayout
import androidx.compose.foundation.lazy.layout.LazyLayoutItemProvider
import androidx.compose.foundation.lazy.layout.LazyLayoutMeasurePolicy
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState
import androidx.compose.foundation.scrollableArea
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/** Scroll position and layout of a [MasonryGrid]. Survives everything `rememberSaveable` does. */
@Stable
internal class MasonryState(restored: MasonryAnchor? = null) : ScrollableState {
    private val layout = MasonryScroll(restored)

    /** Stands for all of [layout] in the snapshot system. */
    private var version by mutableIntStateOf(0)

    /** Counts new layouts and viewports, for observers outside of it: the layout itself must not depend on this. */
    private var layouts by mutableIntStateOf(0)
    private var focus = Offset.Zero
    private var remainder = 0f
    private var forward = true

    internal val prefetch = LazyLayoutPrefetchState()
    private val prefetched = HashMap<Int, LazyLayoutPrefetchState.PrefetchHandle>()

    private val scrollable = ScrollableState { delta ->
        val wanted = delta + remainder
        val whole = wanted.roundToInt()
        val moved = layout.scrollBy(whole)
        if (moved != 0) {
            forward = moved > 0
            version++
        }
        if (moved == whole) {
            remainder = wanted - whole
            delta
        } else {
            // At the end: what is left belongs to the overscroll effect.
            remainder = 0f
            moved.toFloat()
        }
    }

    val viewportHeight: Int get() = read { viewportHeight }
    val offset: Int get() = read { scroll }
    val maxOffset: Int get() = read { maxScroll }

    override val isScrollInProgress get() = scrollable.isScrollInProgress
    override val canScrollBackward get() = offset > 0
    override val canScrollForward get() = read { scroll < maxScroll }

    override suspend fun scroll(scrollPriority: MutatePriority, block: suspend ScrollScope.() -> Unit) =
        scrollable.scroll(scrollPriority, block)

    override fun dispatchRawDelta(delta: Float) = scrollable.dispatchRawDelta(delta)

    private inline fun <T> read(block: MasonryScroll.() -> T): T {
        version
        return layout.block()
    }

    /** The photo at [position] in the viewport, or the closest one if that is a gap. */
    fun idNear(position: Offset): Long? = layout.idNear(position.x, position.y)

    /** Ids of the photos on screen. */
    fun visibleIds(): List<Long> {
        layouts
        return read { content?.let { shown -> visible().map { shown.ids[it] } }.orEmpty() }
    }

    /** Id and long edge of the photos that scrolling on in the same direction will show, nearest first. */
    fun ahead(viewports: Int): List<Pair<Long, Int>> {
        layouts
        return read {
            val plan = plan ?: return@read emptyList()
            val end = scroll + viewportHeight
            val reach = viewports * viewportHeight
            val next = if (forward) plan.between(end, end + reach) else plan.between(scroll - reach, scroll).asReversed()
            next.map { content!!.ids[it] to maxOf(plan.width(it), plan.heights[it]) }
        }
    }

    /** What is at [position] stays there if the number of columns changes next. */
    fun keepInPlace(position: Offset) {
        focus = position
    }

    /** See [MasonryScroll.correct]. */
    fun correct(busy: Boolean) {
        if (layout.correct(busy)) version++
    }

    internal fun measure(
        content: MasonryContent,
        columns: Int,
        width: Int,
        height: Int,
        gap: Int,
        bottomPadding: Int,
    ): MasonryScroll {
        version // Measures again after every change.
        val before = layout.plan
        val heightBefore = layout.viewportHeight
        layout.prepare(content, columns, width, height, gap, bottomPadding, focus.x, focus.y)
        focus = Offset.Zero
        if (layout.plan !== before || height != heightBefore) Snapshot.withoutReadObservation { layouts++ }
        return layout
    }

    /** Composes the next photos in the direction of travel while there is time left in a frame. */
    internal fun prefetchBeyond(visible: List<Int>, constraints: (Int) -> Constraints) {
        val plan = layout.plan ?: return
        val reach = layout.viewportHeight / 3
        val end = layout.scroll + layout.viewportHeight
        val next = (if (forward) plan.between(end, end + reach) else plan.between(layout.scroll - reach, layout.scroll))
            .filter { it !in visible }.toSet()
        prefetched.keys.filter { it !in next }.forEach { prefetched.remove(it)?.cancel() }
        for (index in next) {
            if (index !in prefetched) {
                prefetched[index] = prefetch.schedulePrecompositionAndPremeasure(index, constraints(index))
            }
        }
    }

    internal fun forgetPrefetched() {
        prefetched.values.forEach { it.cancel() }
        prefetched.clear()
    }

    companion object {
        val Saver = listSaver<MasonryState, Any>(
            save = { state ->
                // From the very top, stay at the top: there may be new photos by then.
                state.layout.anchorAt().takeIf { state.layout.plan == null || state.layout.scroll > 0 }
                    ?.let { listOf(it.id, it.fraction) }.orEmpty()
            },
            restore = { saved ->
                MasonryState(if (saved.size == 2) MasonryAnchor(saved[0] as Long, saved[1] as Float) else null)
            },
        )
    }
}

@Composable
internal fun rememberMasonryState() = rememberSaveable(saver = MasonryState.Saver) { MasonryState() }

/**
 * A lazy grid whose photos keep their aspect ratio, or are all square: see [isSquareLayout].
 *
 * Not `LazyVerticalStaggeredGrid`, because the shape of a photo is often only learned after it is
 * on screen. That grid then distributes everything below over the columns again, and shifts whole
 * columns when scrolling up from a place it did not reach from the top, such as after a pinch or
 * coming back from the viewer. Here the layout of the whole list is known at all times.
 */
@Composable
internal fun MasonryGrid(
    content: MasonryContent,
    columns: () -> Int,
    state: MasonryState,
    gap: Dp,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    cell: @Composable (index: Int) -> Unit,
) {
    val currentCell by rememberUpdatedState(cell)
    val provider = remember(content) {
        object : LazyLayoutItemProvider {
            override val itemCount = content.size
            override fun getKey(index: Int): Any = content.ids[index]
            override fun getIndex(key: Any) = content.indexOf(key as Long)
            override fun getContentType(index: Int) = "photo"

            @Composable
            override fun Item(index: Int, key: Any) = currentCell(index)
        }
    }
    val density = LocalDensity.current
    val policy = remember(content, state, gap, bottomPadding, density) {
        val gapPx = with(density) { gap.roundToPx() }
        val paddingPx = with(density) { bottomPadding.roundToPx() }
        state.forgetPrefetched()
        LazyLayoutMeasurePolicy { constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val scroll = state.measure(content, columns(), width, height, gapPx, paddingPx)
            val plan = scroll.plan
            if (plan == null || plan.count == 0) return@LazyLayoutMeasurePolicy layout(width, height) {}
            fun size(index: Int) = Constraints.fixed(plan.width(index), plan.heights[index])
            val visible = scroll.visible()
            val placeables = visible.map { index -> compose(index).map { it.measure(size(index)) } }
            state.prefetchBeyond(visible, ::size)
            val top = scroll.scroll
            layout(width, height) {
                for (position in visible.indices) {
                    val index = visible[position]
                    placeables[position].forEach { it.place(plan.left(index), plan.tops[index] - top) }
                }
            }
        }
    }
    LazyLayout(
        itemProvider = { provider },
        modifier = modifier
            .semantics {
                isTraversalGroup = true
                verticalScrollAxisRange = ScrollAxisRange({ state.offset.toFloat() }, { state.maxOffset.toFloat() })
                collectionInfo = CollectionInfo(rowCount = -1, columnCount = columns())
            }
            .scrollableArea(state, Orientation.Vertical),
        prefetchState = state.prefetch,
        measurePolicy = policy,
    )
}
