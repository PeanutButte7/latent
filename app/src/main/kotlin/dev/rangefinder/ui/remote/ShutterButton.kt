package dev.rangefinder.ui.remote

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.rangefinder.R
import dev.rangefinder.camera.FocusState

private val BUTTON_SIZE = 80.dp

/** How far a finger may slide off the button before the press is cancelled. */
private val SLIDE_OFF = 24.dp

/**
 * Tap to shoot; hold to half-press and let go to shoot; slide off to cancel. The rules live in
 * [ShutterPress], which volume keys share.
 */
@Composable
internal fun ShutterButton(
    state: RemoteUiState,
    press: ShutterPress,
    onPress: () -> Boolean,
    uprightAngle: () -> Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val currentOnPress by rememberUpdatedState(onPress)
    val pressed = press.phase != ShutterPress.Phase.Idle
    val pressAmount = animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) 120 else 100, easing = LinearOutSlowInEasing),
        label = "shutter press",
    )
    val video = state.mode == ShootingMode.Video
    // 0 is the large photo disc, 1 the smaller record disc, 2 the square stop mark.
    val shape = animateFloatAsState(
        targetValue = if (state.recording) 2f else if (video) 1f else 0f,
        animationSpec = tween(200, easing = LinearOutSlowInEasing),
        label = "shutter shape",
    )

    val colors = MaterialTheme.colorScheme
    val discColor = if (video) colors.error else colors.onSurface
    val held = press.phase == ShutterPress.Phase.Held
    val ringColor = when {
        held && state.status.focus == FocusState.Locked -> colors.primary
        held && state.status.focus == FocusState.Failed -> colors.error
        else -> colors.onSurface
    }
    val description = stringResource(
        when {
            state.recording -> R.string.remote_stop_recording
            video -> R.string.remote_start_recording
            else -> R.string.remote_take_photo
        },
    )
    val condition = when {
        state.busy -> stringResource(R.string.remote_state_busy)
        state.blind && !video -> stringResource(R.string.remote_state_bluetooth)
        else -> null
    }
    val enabled = state.canShoot || state.canQueue
    // A button that is only busy keeps its full strength; the ring shows why it does not respond.
    val alpha = if (state.canShoot || state.busy) 1f else 0.38f

    Box(
        modifier
            .size(BUTTON_SIZE)
            .graphicsLayer {
                val scale = if (reduceMotion) 1f else lerp(1f, 0.92f, pressAmount.value)
                scaleX = scale
                scaleY = scale
                this.alpha = if (reduceMotion) alpha * lerp(1f, 0.7f, pressAmount.value) else alpha
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
                condition?.let { stateDescription = it }
                if (!enabled) disabled()
                onClick {
                    currentOnPress().also { if (it) press.up() }
                }
            }
            .pointerInput(press) {
                val slack = SLIDE_OFF.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (!currentOnPress()) return@awaitEachGesture
                    var released = false
                    try {
                        while (true) {
                            // Only the finger that pressed counts.
                            val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                            val at = change.position
                            val off = at.x < -slack || at.y < -slack ||
                                at.x > size.width + slack || at.y > size.height + slack
                            if (off || (change.isConsumed && !change.pressed)) break
                            change.consume()
                            if (!change.pressed) {
                                released = true
                                break
                            }
                        }
                    } finally {
                        if (released) press.up() else press.cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val ring = 4.dp.toPx()
            if (!state.busy) {
                drawCircle(ringColor, radius = (size.minDimension - ring) / 2f, style = Stroke(ring))
            }
            val s = shape.value
            val discs = size.minDimension
            val side = if (s <= 1f) lerp(discs * 0.8f, discs * 0.45f, s) else lerp(discs * 0.45f, discs * 0.36f, s - 1f)
            val corner = if (s <= 1f) side / 2f else lerp(side / 2f, side * 0.18f, s - 1f)
            drawRoundRect(
                color = discColor,
                topLeft = Offset((size.width - side) / 2f, (size.height - side) / 2f),
                size = Size(side, side),
                cornerRadius = CornerRadius(corner),
                // The scale takes a frame to get going. This is there in the frame that follows the touch.
                alpha = if (press.phase != ShutterPress.Phase.Idle || state.capturing) 0.6f else 1f,
            )
        }
        if (state.busy) CircularProgressIndicator(Modifier.fillMaxSize())
        if (state.blind && !video) {
            Icon(
                painterResource(R.drawable.ic_remote_bluetooth),
                contentDescription = null,
                modifier = Modifier.uprightIn(uprightAngle),
                tint = colors.surface,
            )
        }
    }
}
