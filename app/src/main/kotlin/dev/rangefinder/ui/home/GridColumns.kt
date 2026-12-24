package dev.rangefinder.ui.home

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import dev.rangefinder.ui.common.rubberBandZoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val MAX_COLUMNS = 3

internal data class PinchStep(val columns: Int, val scale: Float)

/**
 * One pinch movement. [scale] is relative to the current layout. When the photos come closer to
 * the size of the neighbouring column count, that layout takes over, and the scale is converted
 * so that the photos stay the size the fingers made them.
 */
internal fun pinchStep(columns: Int, scale: Float, zoom: Float): PinchStep {
    val next = rubberBandZoom(
        scale, zoom,
        min = if (columns == MAX_COLUMNS) 1f else 0.01f,
        max = if (columns == 1) 1f else 100f,
    )
    if (next > 1 && columns > 1) {
        val ratio = columns / (columns - 1f)
        if (next > sqrt(ratio) * HYSTERESIS) return PinchStep(columns - 1, next / ratio)
    }
    if (next < 1 && columns < MAX_COLUMNS) {
        val ratio = (columns + 1f) / columns
        if (next < 1 / (sqrt(ratio) * HYSTERESIS)) return PinchStep(columns + 1, next * ratio)
    }
    return PinchStep(columns, next)
}

/** Keeps the layout from flickering when the fingers rest right on the boundary. */
private const val HYSTERESIS = 1.05f

/** Column count, and the momentary scale of the grid while it is being pinched. */
@Stable
internal class GridColumnsState(
    initial: Int,
    private val scope: CoroutineScope,
    private val onChosen: (Int) -> Unit,
) {
    var columns by mutableIntStateOf(initial)
        private set

    /** 1 at rest. Read it in the draw phase only. */
    var scale by mutableFloatStateOf(1f)
        private set

    /** The point of the grid that stays in place while [scale] changes. */
    var pivot by mutableStateOf(Offset.Zero)
        private set

    private var settling: Job? = null

    fun cycle(grid: LazyGridState) {
        settling?.cancel()
        scale = 1f
        val top = grid.firstVisibleItemIndex
        columns = if (columns == 1) MAX_COLUMNS else columns - 1
        grid.requestScrollToItem(top)
        onChosen(columns)
    }

    fun startPinch(centroid: Offset) {
        settling?.cancel()
        // Mid-animation the old pivot stays: moving it would make the grid jump.
        if (abs(scale - 1f) < 0.001f) pivot = centroid
    }

    /** [aspectRatio] of the item at an index, for the one-column layout. */
    fun pinch(zoom: Float, grid: LazyGridState, aspectRatio: (Int) -> Float) {
        val step = pinchStep(columns, scale, zoom)
        if (step.columns != columns) {
            keepInPlace(grid, step.columns, aspectRatio)
            columns = step.columns
        }
        scale = step.scale
    }

    /** [zoomVelocity] is the relative change per second at the moment the fingers lifted. */
    fun endPinch(zoomVelocity: Float, reduceMotion: Boolean) {
        onChosen(columns)
        settling?.cancel()
        if (reduceMotion) {
            scale = 1f
            return
        }
        settling = scope.launch {
            animate(
                initialValue = scale,
                targetValue = 1f,
                initialVelocity = (zoomVelocity * scale).coerceIn(-8f, 8f),
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 700f, visibilityThreshold = 0.001f),
            ) { value, _ -> scale = value }
        }
    }

    /** Scrolls so that the photo under the fingers is still under them in the new layout. */
    private fun keepInPlace(grid: LazyGridState, newColumns: Int, aspectRatio: (Int) -> Float) {
        val layout = grid.layoutInfo
        val item = grid.itemNear(pivot) ?: return
        val y = pivot.y - layout.beforeContentPadding
        val fraction = ((y - item.offset.y) / item.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        val newWidth = layout.viewportSize.width.toFloat() / newColumns
        val newHeight = if (newColumns == 1) newWidth / aspectRatio(item.index) else newWidth
        grid.requestScrollToItem(item.index, (fraction * newHeight - y).roundToInt())
    }
}

/** The item at [position], or the closest one if that is a gap. Position is relative to the grid. */
internal fun LazyGridState.itemNear(position: Offset): LazyGridItemInfo? {
    val x = position.x
    val y = position.y - layoutInfo.beforeContentPadding
    fun distance(value: Float, start: Int, size: Int) =
        maxOf(start - value, value - (start + size), 0f)
    return layoutInfo.visibleItemsInfo.minByOrNull {
        val dx = distance(x, it.offset.x, it.size.width)
        val dy = distance(y, it.offset.y, it.size.height)
        dx * dx + dy * dy
    }
}
