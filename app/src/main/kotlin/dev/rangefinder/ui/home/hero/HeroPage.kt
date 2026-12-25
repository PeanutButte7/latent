package dev.rangefinder.ui.home.hero

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.ui.common.rememberReduceMotion

/** Where [CameraHero] goes, in pixels. */
internal class HeroSpace(val top: Int, val bottom: Int)

/**
 * The layout of Home: the model with the [caption] under it in the top half, then the [tabs] and the
 * [page] with the photos. Scrolling the photos up first closes the space of the model, until only the
 * caption and the tabs are left under the top bar.
 *
 * The page always has the size it has in the end, and only its place changes on the way. So a scroll
 * measures nothing again.
 *
 * @param top what the top bar covers. The model may reach behind it while somebody zooms in.
 * @param onScrollRest takes what is left of a drag beside the photos once the model is out of the way.
 */
@Composable
internal fun HeroPage(
    top: Dp,
    collapse: HeroCollapse,
    onScrollRest: (Float) -> Unit,
    hero: @Composable (HeroSpace, onScroll: (Float) -> Unit, onScrollEnd: (Float) -> Unit) -> Unit,
    caption: @Composable () -> Unit,
    tabs: @Composable () -> Unit,
    page: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion by rememberUpdatedState(rememberReduceMotion())
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val window = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val room = heroRoom(window, top)
    val surface = MaterialTheme.colorScheme.background
    val scrollRest by rememberUpdatedState(onScrollRest)
    val scroll = { delta: Float ->
        val rest = delta - collapse.dragBy(delta)
        if (rest != 0f) scrollRest(rest)
    }
    val end = { velocity: Float -> collapse.settle(scope, velocity, reduceMotion) }
    val dragState = rememberDraggableState(scroll)
    val drag = Modifier.draggable(dragState, Orientation.Vertical, onDragStopped = { end(it) })

    Layout(
        contents = listOf(
            {
                if (room > 0.dp) {
                    hero(with(density) { HeroSpace((top + ABOVE_MODEL).roundToPx(), (CAPTION_ROOM + BELOW_MODEL).roundToPx()) }, scroll, end)
                }
            },
            {
                // Clear of any background as long as the model is there, whose shadow falls behind it.
                Box(
                    drag.fillMaxWidth().drawBehind {
                        val gone = if (collapse.range == 0) 0f else collapse.fraction
                        drawRect(surface, alpha = (gone * 6).coerceAtMost(1f))
                    },
                ) { caption() }
            },
            { Box(drag.fillMaxWidth()) { tabs() } },
            { Box(Modifier.drawBehind { drawRect(surface) }) { page() } },
        ),
        modifier = modifier
            .clipToBounds()
            .nestedScroll(rememberCollapseConnection(collapse) { reduceMotion }),
    ) { (heroes, captions, tabRows, pages), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val topPx = top.roundToPx()
        val range = room.roundToPx()
        val loose = Constraints(maxWidth = width)
        val tabBox = tabRows.first().measure(loose)
        val captionBox = captions.first().measure(loose.copy(maxHeight = (height - topPx - tabBox.height).coerceAtLeast(0)))
        val heroBox = heroes.firstOrNull()?.measure(Constraints.fixed(width, topPx + range + CAPTION_ROOM.roundToPx()))
        val fixed = topPx + captionBox.height + tabBox.height
        val pageBox = pages.first().measure(Constraints.fixed(width, (height - fixed).coerceAtLeast(0)))
        collapse.updateRange(range)
        layout(width, height) {
            heroBox?.place(0, 0)
            val shown = range - collapse.offset.toInt()
            captionBox.place(0, topPx + shown)
            tabBox.place(0, topPx + shown + captionBox.height)
            pageBox.place(0, fixed + shown)
        }
    }
}

/**
 * How high the model may be in a [window]: with everything around it, it takes the top half. Nothing if
 * that leaves too little to be worth it, as on a phone held sideways.
 */
internal fun heroRoom(window: Dp, top: Dp): Dp =
    (window * TOP_HALF - top - CAPTION_ROOM - TABS_ROOM).takeIf { it >= SMALLEST_MODEL }?.coerceAtMost(LARGEST_MODEL) ?: 0.dp

/** In place of the photos of a camera that cannot be reached: what to do about it, and the button for it. */
@Composable
internal fun HeroMessage(title: String, hint: String?, action: String?, onAction: () -> Unit) {
    Column(
        // Only scrolls if large text leaves no room even without the model.
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 32.dp, top = 4.dp, end = 32.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) Button(onAction, Modifier.padding(top = 4.dp)) { Text(action) }
    }
}

/** The camera's battery, for the top bar. */
@Composable
internal fun BatteryLevel(percent: Int) {
    val low = percent <= LOW_BATTERY
    val color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val description = stringResource(R.string.remote_battery_description, percent)
    Row(
        Modifier.padding(horizontal = 8.dp).clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (low) R.drawable.ic_remote_battery_alert else R.drawable.ic_remote_battery_full),
            contentDescription = null, Modifier.size(20.dp), color,
        )
        Text(stringResource(R.string.remote_battery_value, percent), color = color, style = MaterialTheme.typography.labelLarge)
    }
}

private const val TOP_HALF = 0.6f

/** Air around the model, for it to float well clear of the bar and of the words under it. */
private val ABOVE_MODEL = 48.dp
private val BELOW_MODEL = 16.dp

/** One line of status, and the tabs, at the usual size of text. With larger text they reach below the middle. */
private val CAPTION_ROOM = 48.dp
private val TABS_ROOM = 72.dp
private val SMALLEST_MODEL = 140.dp

/** On a tablet. */
private val LARGEST_MODEL = 420.dp
