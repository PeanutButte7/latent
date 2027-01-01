package dev.latent.ui.home

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

/** Selects everything between the item first pressed and the one under the finger now. */
internal class DragSelection(
    private val base: Set<Long>,
    /** Fixed for the length of the drag, so photos arriving meanwhile do not shift the range. */
    private val order: List<Long>,
    anchor: Long,
) {
    private val anchorIndex = order.indexOf(anchor)

    /** Null if [id] was not in the list when the drag began. */
    fun upTo(id: Long): Set<Long>? {
        val index = order.indexOf(id)
        if (index < 0 || anchorIndex < 0) return null
        return base + order.subList(minOf(index, anchorIndex), maxOf(index, anchorIndex) + 1)
    }
}

@Stable
internal class GridSelection {
    var ids by mutableStateOf(emptySet<Long>())
        private set
    var isDragging by mutableStateOf(false)
        private set
    private var drag: DragSelection? = null

    /** Derived, so that readers only wake when selecting starts or ends. */
    val isActive by derivedStateOf { ids.isNotEmpty() }

    fun toggle(id: Long) {
        ids = if (id in ids) ids - id else ids + id
    }

    fun startDrag(id: Long, order: List<Long>) {
        drag = DragSelection(ids, order, id)
        ids = ids + id
        isDragging = true
    }

    fun dragTo(id: Long) {
        drag?.upTo(id)?.let { if (it != ids) ids = it }
    }

    fun endDrag() {
        drag = null
        isDragging = false
    }

    fun selectAll(all: Collection<Long>) {
        ids = all.toSet()
    }

    fun clear() {
        endDrag()
        ids = emptySet()
    }

    /** Drops items that no longer exist. */
    fun retain(existing: Collection<Long>) {
        if (isActive) ids = ids intersect existing.toSet()
    }

    companion object {
        val Saver: Saver<GridSelection, LongArray> = Saver(
            save = { it.ids.toLongArray() },
            restore = { saved -> GridSelection().apply { selectAll(saved.toList()) } },
        )
    }
}
