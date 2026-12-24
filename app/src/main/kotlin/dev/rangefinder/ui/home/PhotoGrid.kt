package dev.rangefinder.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.ui.common.rememberReduceMotion
import kotlin.math.ln

private val GAP = 2.dp

/** What both libraries' grids share: columns, pinching, selecting. [cell] draws one photo. */
@Composable
internal fun <T : Any> PhotoGrid(
    items: List<T>,
    id: (T) -> Long,
    aspectRatio: (T) -> Float,
    grid: LazyGridState,
    columns: GridColumnsState,
    selection: GridSelection,
    contentPadding: PaddingValues,
    onOpen: (T) -> Unit,
    modifier: Modifier = Modifier,
    cell: @Composable BoxScope.(item: T, square: Boolean) -> Unit,
) {
    val currentItems by rememberUpdatedState(items)
    val currentAspectRatio by rememberUpdatedState(aspectRatio)
    val reduceMotion by rememberUpdatedState(rememberReduceMotion())
    val finger = remember { FingerPosition() }

    ShowNewItemsAtTop(items.firstOrNull()?.let(id), grid)
    LaunchedEffect(items) { selection.retain(items.map(id)) }
    AutoScrollWhileDragging(grid, selection, finger)

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            // Outside the scaled layer, so that positions are not affected by the scale.
            .pointerInput(grid, columns, selection) {
                awaitEachGesture {
                    // The initial pass sees two fingers before the grid starts scrolling with one.
                    val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    finger.isDown = true
                    var pinching = false
                    var scrolling = false
                    var zoomed = 0f
                    val velocity = VelocityTracker()
                    var lastMove = 0L
                    fun endPinch(time: Long) {
                        pinching = false
                        // Fingers that rested before lifting throw nothing.
                        val speed = if (time - lastMove > 40) 0f else velocity.calculateVelocity().x
                        columns.endPinch(speed / VELOCITY_SCALE, reduceMotion)
                    }
                    var pinched = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.count { it.pressed }
                            when {
                                selection.isDragging -> {
                                    event.changes.find { it.id == first.id }?.let { change ->
                                        finger.position = change.position
                                        grid.itemNear(change.position)?.let { selection.dragTo(it.key as Long) }
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                                pinching && pressed >= 2 -> {
                                    val zoom = event.calculateZoom()
                                    zoomed += ln(zoom)
                                    if (zoom != 1f) lastMove = event.changes[0].uptimeMillis
                                    velocity.addPosition(
                                        event.changes[0].uptimeMillis,
                                        Offset(zoomed * VELOCITY_SCALE, 0f),
                                    )
                                    columns.pinch(zoom, grid) { index ->
                                        currentItems.getOrNull(index)?.let(currentAspectRatio) ?: 1.5f
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                                pinching -> {
                                    endPinch(event.changes[0].uptimeMillis)
                                    event.changes.forEach { it.consume() }
                                }
                                // The finger that is left over must not scroll or tap.
                                pinched -> event.changes.forEach { it.consume() }
                                !scrolling && pressed == 2 -> {
                                    pinching = true
                                    pinched = true
                                    columns.startPinch(event.calculateCentroid(useCurrent = true))
                                    event.changes.forEach { it.consume() }
                                }
                                !scrolling -> {
                                    val moved = event.changes.find { it.id == first.id }
                                        ?.let { (it.position - first.position).getDistance() } ?: 0f
                                    if (moved > viewConfiguration.touchSlop) scrolling = true
                                }
                            }
                            if (pressed == 0) break
                        }
                    } finally {
                        finger.isDown = false
                        if (pinching) endPinch(Long.MAX_VALUE)
                        selection.endDrag()
                    }
                }
            },
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns.columns),
            state = grid,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(GAP),
            verticalArrangement = Arrangement.spacedBy(GAP),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = columns.scale
                    scaleY = columns.scale
                    transformOrigin = TransformOrigin(
                        columns.pivot.x / size.width.coerceAtLeast(1f),
                        columns.pivot.y / size.height.coerceAtLeast(1f),
                    )
                },
        ) {
            items(items, key = { id(it) }, contentType = { "photo" }) { item ->
                val square = columns.columns > 1
                SelectableCell(
                    id = id(item),
                    selection = selection,
                    onOpen = { onOpen(item) },
                    onLongPress = {
                        // Accessibility services long-press without a finger that could drag on.
                        if (finger.isDown) selection.startDrag(id(item), currentItems.map(id))
                        else selection.toggle(id(item))
                    },
                ) {
                    cell(item, square)
                }
            }
        }
    }
}

/** Written per pointer event and read once per frame, so deliberately not snapshot state. */
private class FingerPosition {
    var position = Offset.Zero
    var isDown = false
}

@Composable
private fun SelectableCell(
    id: Long,
    selection: GridSelection,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    // Derived, so that selecting one photo recomposes one cell.
    val selecting = selection.isActive
    val selected by remember(selection, id) { derivedStateOf { id in selection.ids } }
    Box(
        Modifier
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.library_select),
                onLongClick = onLongPress,
                onClick = { if (selecting) selection.toggle(id) else onOpen() },
            )
            .semantics { if (selecting) this.selected = selected },
    ) {
        Box(
            if (selected) Modifier.padding(12.dp).clip(MaterialTheme.shapes.medium) else Modifier,
            content = content,
        )
        if (selecting) {
            Icon(
                painterResource(if (selected) R.drawable.ic_library_imported else R.drawable.ic_library_unselected),
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(24.dp),
            )
        }
    }
}

/** A lazy grid holds on to the first visible item, which would leave new photos above the edge. */
@Composable
private fun ShowNewItemsAtTop(firstId: Long?, grid: LazyGridState) {
    val seen = remember(grid) { arrayOf(firstId) }
    SideEffect {
        if (seen[0] != firstId) {
            seen[0] = firstId
            if (!grid.canScrollBackward) grid.requestScrollToItem(0)
        }
    }
}

/** Scrolls while the selecting finger is near the top or bottom edge, faster the closer it is. */
@Composable
private fun AutoScrollWhileDragging(grid: LazyGridState, selection: GridSelection, finger: FingerPosition) {
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    LaunchedEffect(selection.isDragging, edge) {
        if (!selection.isDragging) return@LaunchedEffect
        // Until the finger moves its position is unknown.
        finger.position = Offset.Unspecified
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val seconds = (now - last) / 1e9f
            last = now
            val position = finger.position
            if (position == Offset.Unspecified) continue
            val height = grid.layoutInfo.viewportSize.height
            val push = when {
                position.y < edge -> (position.y - edge) / edge
                position.y > height - edge -> (position.y - (height - edge)) / edge
                else -> continue
            }.coerceIn(-1f, 1f)
            if (grid.scrollBy(push * MAX_EDGES_PER_SECOND * edge * seconds) != 0f) {
                grid.itemNear(position)?.let { selection.dragTo(it.key as Long) }
            }
        }
    }
}

private const val MAX_EDGES_PER_SECOND = 14f

/** The velocity tracker expects pixels; a zoom's logarithm is too small a number for it. */
private const val VELOCITY_SCALE = 1000f
