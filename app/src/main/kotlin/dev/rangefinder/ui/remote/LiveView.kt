package dev.rangefinder.ui.remote

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.rangefinder.R
import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.FocusState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/**
 * The camera's picture with grid and focus ring, turned to [orientation] and magnified by [zoom].
 * Fill it into a box of the turned frame's shape.
 *
 * [focusPoint] and [onFocus] are in the camera's terms, see [toSensor]; all else here is as on screen.
 * The picture dims for a moment each time [shots] goes up.
 */
@Composable
internal fun LiveView(
    player: LiveFramePlayer,
    zoom: PreviewZoom,
    orientation: CameraOrientation,
    focusPoint: FocusPoint?,
    shots: Int,
    showGrid: Boolean,
    onFocus: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnFocus by rememberUpdatedState(onFocus)

    val dim = remember { Animatable(0f) }
    val shotsBefore = remember { intArrayOf(shots) }
    LaunchedEffect(shots) {
        if (shots == shotsBefore[0]) return@LaunchedEffect
        shotsBefore[0] = shots
        dim.snapTo(CAPTURE_DIM)
        dim.animateTo(0f, tween(150, easing = LinearOutSlowInEasing))
    }

    // The last point stays while it fades out. A new one is there at once.
    var shownPoint by remember { mutableStateOf(focusPoint) }
    val ringAlpha = remember { Animatable(0f) }
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            shownPoint = focusPoint
            ringAlpha.snapTo(1f)
        } else {
            ringAlpha.animateTo(0f, tween(200, easing = LinearOutSlowInEasing))
            shownPoint = null
        }
    }

    val colors = MaterialTheme.colorScheme
    val ringColor = when (shownPoint?.state) {
        FocusState.Locked -> colors.primary
        FocusState.Failed -> colors.error
        else -> colors.onSurface
    }
    val description = stringResource(R.string.remote_live_view)
    val focusCentre = stringResource(R.string.remote_action_focus_centre)
    val resetZoom = stringResource(R.string.remote_action_reset_zoom)

    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .semantics {
                contentDescription = description
                onClick(focusCentre) {
                    currentOnFocus(0.5f, 0.5f)
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction(resetZoom) {
                        zoom.reset()
                        true
                    },
                )
            }
            .pointerInput(zoom, orientation) {
                liveViewGestures(zoom) { x, y ->
                    val at = orientation.toSensor(Offset(x, y))
                    currentOnFocus(at.x, at.y)
                }
            },
    ) {
        val image = player.image ?: return@Canvas
        player.onDrawn()
        val scale = zoom.scale
        val dx = zoom.offsetX
        val dy = zoom.offsetY
        withTransform({
            translate(dx, dy)
            scale(scale, scale, center)
            rotate(orientation.degrees.toFloat(), center)
        }) {
            // The size before turning, around the same centre.
            val width = if (orientation.isPortrait) size.height else size.width
            val height = if (orientation.isPortrait) size.width else size.height
            translate(center.x - width / 2f, center.y - height / 2f) {
                drawImage(
                    image,
                    dstSize = IntSize(width.roundToInt(), height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
        if (dim.value > 0f) drawRect(colors.scrim, alpha = dim.value)
        // Overlays keep their line width but belong to the photo, so they move with it.
        fun frameX(x: Float) = center.x + (x - 0.5f) * size.width * scale + dx
        fun frameY(y: Float) = center.y + (y - 0.5f) * size.height * scale + dy
        if (showGrid) {
            for (line in 1..2) {
                val x = frameX(line / 3f)
                val y = frameY(line / 3f)
                overlayLine(colors.onSurface, colors.scrim, Offset(x, 0f), Offset(x, size.height))
                overlayLine(colors.onSurface, colors.scrim, Offset(0f, y), Offset(size.width, y))
            }
        }
        shownPoint?.let {
            val at = orientation.toScreen(Offset(it.x, it.y))
            focusRing(it.state, Offset(frameX(at.x), frameY(at.y)), ringColor, colors.scrim, ringAlpha.value)
        }
    }
}

private const val CAPTURE_DIM = 0.7f

private fun DrawScope.overlayLine(color: Color, shadow: Color, from: Offset, to: Offset) {
    drawLine(shadow, from, to, 2.dp.toPx(), alpha = 0.3f)
    drawLine(color, from, to, 1.dp.toPx(), alpha = 0.6f)
}

/** The three states differ in shape as well as colour. */
private fun DrawScope.focusRing(state: FocusState, at: Offset, color: Color, shadow: Color, alpha: Float) {
    val radius = if (state == FocusState.Locked) 28.dp.toPx() else 34.dp.toPx()
    val dashes = if (state == FocusState.Failed) {
        PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
    } else {
        null
    }
    drawCircle(shadow, radius, at, alpha * 0.4f, Stroke(4.dp.toPx(), pathEffect = dashes))
    drawCircle(color, radius, at, alpha, Stroke(2.dp.toPx(), pathEffect = dashes))
    if (state == FocusState.Locked) drawCircle(color, 3.dp.toPx(), at, alpha)
}

/** Says that the magnification is the phone's, not the photo's. Tapping it resets. */
@Composable
internal fun MagnifiedLabel(zoom: PreviewZoom, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    // In tenths, so that a pinch only recomposes this label, and only when its text changes.
    val tenths by remember(zoom) { derivedStateOf { if (zoom.isMagnified) (zoom.scale * 10).roundToInt() else 0 } }
    if (tenths == 0) return
    val factor = String.format(LocalLocale.current.platformLocale, "%.1f", tenths / 10f)
    val description = stringResource(R.string.remote_magnified_description, factor)
    val action = stringResource(R.string.remote_action_reset_zoom)
    AssistChip(
        onClick = { zoom.reset() },
        label = { Text(stringResource(R.string.remote_magnified, factor)) },
        leadingIcon = {
            Icon(
                painterResource(R.drawable.ic_remote_zoom_in),
                contentDescription = null,
                modifier = Modifier.uprightIn(uprightAngle),
            )
        },
        colors = AssistChipDefaults.elevatedAssistChipColors(),
        modifier = modifier.semantics {
            contentDescription = description
            onClick(action) {
                zoom.reset()
                true
            }
        },
    )
}

/** The camera stops sending pictures while it saves a photo. Says so if that takes long enough to notice. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun SavingLabel(player: LiveFramePlayer, shots: Int, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    val shotsBefore = remember { intArrayOf(shots) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(shots) {
        saving = false
        if (shots == shotsBefore[0]) return@LaunchedEffect
        shotsBefore[0] = shots
        // A frame or two may still be on their way when the shutter fires.
        withTimeoutOrNull(3.seconds) {
            snapshotFlow { player.frameCount }.mapLatest { delay(700.milliseconds) }.first()
        } ?: return@LaunchedEffect
        val last = player.frameCount
        saving = true
        withTimeoutOrNull(10.seconds) { snapshotFlow { player.frameCount }.first { it != last } }
        saving = false
    }
    if (!saving) return
    Surface(
        modifier = modifier.uprightIn(uprightAngle).semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            stringResource(R.string.remote_saving),
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun RecordingTime(since: TimeMark, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    var seconds by remember(since) { mutableLongStateOf(since.elapsedNow().inWholeSeconds) }
    LaunchedEffect(since) {
        while (true) {
            val elapsed = since.elapsedNow()
            seconds = elapsed.inWholeSeconds
            delay(1000 - elapsed.inWholeMilliseconds % 1000)
        }
    }
    val locale = LocalLocale.current.platformLocale
    val text = if (seconds < 3600) {
        String.format(locale, "%02d:%02d", seconds / 60, seconds % 60)
    } else {
        String.format(locale, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
    val description = stringResource(R.string.remote_recording_description, text)
    Surface(
        modifier = modifier
            .uprightIn(uprightAngle)
            .semantics(mergeDescendants = true) { contentDescription = description },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), Alignment.Center) {
            Text(
                text,
                // Digits of one width, so the label does not twitch every second.
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}
