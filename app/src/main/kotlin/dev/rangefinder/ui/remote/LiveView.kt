package dev.rangefinder.ui.remote

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/**
 * The camera's picture with grid and focus ring, turned to [orientation] and magnified by [zoom].
 * It covers its box: with [fill], one of any shape, which crops it; otherwise give it one of the turned
 * frame's shape. The scaling happens while drawing and costs nothing extra per frame.
 *
 * [focusPoint] and [onFocus] are in the camera's terms, see [toSensor]; all else here is as on screen.
 * The picture dims for a moment each time [exposures] goes up, and again for as long as the camera then
 * sends no new one, so that what stands still does not pass for live.
 */
@Composable
internal fun LiveView(
    player: LiveFramePlayer,
    zoom: PreviewZoom,
    orientation: CameraOrientation,
    focusPoint: FocusPoint?,
    exposures: Int,
    showGrid: Boolean,
    fill: Boolean,
    reduceMotion: Boolean,
    onFocus: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnFocus by rememberUpdatedState(onFocus)

    val dim = remember { Animatable(0f) }
    val exposuresBefore = remember { intArrayOf(exposures) }
    LaunchedEffect(exposures) {
        if (exposures == exposuresBefore[0]) return@LaunchedEffect
        exposuresBefore[0] = exposures
        dim.snapTo(CAPTURE_DIM)
        dim.animateTo(0f, tween(150, easing = LinearOutSlowInEasing))
        player.duringPause(HOLD_AFTER) { dim.animateTo(HOLD_DIM, tween(150, easing = LinearOutSlowInEasing)) }
        dim.animateTo(0f, tween(100, easing = LinearOutSlowInEasing))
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

    val pictureIn = { window: Size -> coverSize(window, orientation.shownRatio(player.aspectRatio)) }
    val turning = Modifier.turningTo(orientation, reduceMotion) { pictureIn(it).maxDimension }

    Canvas(
        modifier
            .fillMaxSize()
            // On its way to another orientation, a cropped picture turns behind the edges of the screen and
            // brings along what they hide. One shown whole may reach past its new shape until it is there.
            .then(if (fill) Modifier.clipToBounds().then(turning) else turning.clipToBounds())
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
                liveViewGestures(zoom, pictureIn) { shown ->
                    val at = orientation.toSensor(shown)
                    currentOnFocus(at.x, at.y)
                }
            },
    ) {
        val image = player.image ?: return@Canvas
        player.onDrawn()
        val scale = zoom.scale
        val dx = zoom.offsetX
        val dy = zoom.offsetY
        val picture = pictureIn(size)
        val placement = PicturePlacement(size, picture, scale, Offset(dx, dy))
        withTransform({
            translate(dx, dy)
            scale(scale, scale, center)
            rotate(orientation.degrees.toFloat(), center)
        }) {
            // The size before turning, around the same centre.
            val width = if (orientation.isPortrait) picture.height else picture.width
            val height = if (orientation.isPortrait) picture.width else picture.height
            translate(center.x - width / 2f, center.y - height / 2f) {
                drawImage(
                    image,
                    dstSize = IntSize(width.roundToInt(), height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
        val topLeft = placement.toWindow(Offset.Zero)
        val bottomRight = placement.toWindow(Offset(1f, 1f))
        if (dim.value > 0f) drawRect(colors.scrim, topLeft, Rect(topLeft, bottomRight).size, alpha = dim.value)
        // Overlays keep their line width but belong to the photo, so they move with it.
        if (showGrid) {
            for (line in 1..2) {
                val (x, y) = placement.toWindow(Offset(line / 3f, line / 3f))
                overlayLine(colors.onSurface, colors.scrim, Offset(x, topLeft.y), Offset(x, bottomRight.y))
                overlayLine(colors.onSurface, colors.scrim, Offset(topLeft.x, y), Offset(bottomRight.x, y))
            }
        }
        shownPoint?.let {
            val at = orientation.toScreen(Offset(it.x, it.y))
            focusRing(it.state, placement.toWindow(at), ringColor, colors.scrim, ringAlpha.value)
        }
    }
}

private const val CAPTURE_DIM = 0.7f

/** The last frame counts as held once no other has come for so long. */
private val HOLD_AFTER = 200.milliseconds
private const val HOLD_DIM = 0.4f

/**
 * An X100V has the photo ready 850 ms after taking it. Below that the label would blink with every photo.
 * UNVERIFIED: that frames are back by then; "live view: no frame for" in the trace says how long it was.
 */
private val SAVING_AFTER = 1.seconds

/** Seconds until the self-timer takes the photo. */
@Composable
internal fun Countdown(seconds: Int, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.remote_countdown_description, seconds, seconds)
    Surface(
        modifier = modifier.size(144.dp).uprightIn(uprightAngle).clearAndSetSemantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        shape = CircleShape,
        // See-through, since the picture matters most while someone runs to get into it.
        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(seconds.toString(), style = MaterialTheme.typography.displayLarge)
        }
    }
}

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
@Composable
internal fun SavingLabel(player: LiveFramePlayer, exposures: Int, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    val exposuresBefore = remember { intArrayOf(exposures) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(exposures) {
        saving = false
        if (exposures == exposuresBefore[0]) return@LaunchedEffect
        exposuresBefore[0] = exposures
        player.duringPause(SAVING_AFTER) { saving = true }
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
