package dev.latent.ui.remote

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.latent.R
import dev.latent.camera.RemoteSetting
import dev.latent.camera.SettingOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

internal val DIAL_HEIGHT = 96.dp

/**
 * Horizontal ruler of a setting's options. The option under the centre mark goes to [onSettle]
 * once the dial comes to rest. While untouched it follows the camera's own value.
 */
@Composable
internal fun SettingsDial(
    setting: RemoteSetting,
    uprightAngle: () -> Float,
    reduceMotion: Boolean,
    onSettle: (SettingOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = setting.options
    if (options.isEmpty()) return
    val currentIndex = options.indexOfFirst { it.raw == setting.current?.raw }

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val motion = remember(setting.id, options) {
        DialMotion(scope, lastIndex = options.lastIndex, start = currentIndex.coerceAtLeast(0))
    }
    val commit = { index: Int -> if (index != currentIndex) onSettle(options[index]) }
    SideEffect {
        motion.reduceMotion = reduceMotion
        motion.onTick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
        motion.onSettle = commit
    }
    LaunchedEffect(motion, currentIndex) { if (currentIndex >= 0) motion.follow(currentIndex) }
    // Closing the dial mid-fling keeps the choice the finger already made.
    DisposableEffect(motion) { onDispose { motion.finish() } }

    // Measured up front, so that dragging only moves finished text around.
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val labelStyle = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center)
    val labels = remember(options, labelStyle, density) {
        val constraints = Constraints(maxWidth = with(density) { LABEL_WIDTH.roundToPx() })
        options.map {
            measurer.measure(it.shortLabel, labelStyle, TextOverflow.Ellipsis, maxLines = 2, constraints = constraints)
        }
    }
    val spacing = remember(labels) {
        with(density) { max(labels.maxOf { it.size.width } + LABEL_GAP.toPx(), MIN_SPACING.toPx()) }
    }

    val name = stringResource(setting.id.nameRes)
    val value = setting.current?.label ?: stringResource(R.string.remote_value_unknown_description)
    val markColor = MaterialTheme.colorScheme.primary
    val currentColor = MaterialTheme.colorScheme.onSurface
    val otherColor = MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(
        modifier
            .fillMaxWidth()
            .height(DIAL_HEIGHT)
            // The ruler runs to both screen edges, where a drag would otherwise mean "back".
            .systemGestureExclusion()
            .semantics {
                contentDescription = name
                stateDescription = value
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = currentIndex.coerceAtLeast(0).toFloat(),
                    range = 0f..max(1, options.lastIndex).toFloat(),
                    steps = max(0, options.size - 2),
                )
                setProgress { target ->
                    commit(target.roundToInt().coerceIn(0, options.lastIndex))
                    true
                }
            }
            .pointerInput(motion, spacing) {
                val tracker = VelocityTracker()
                val slop = viewConfiguration.touchSlop
                val fastest = viewConfiguration.maximumFlingVelocity
                awaitEachGesture {
                    val down = awaitFirstDown()
                    tracker.resetTracking()
                    tracker.addPointerInputChange(down)
                    // A moving dial stops under the finger. A resting one waits for a clear drag.
                    var dragging = motion.isMoving
                    if (dragging) motion.grab()
                    var velocity = 0f
                    try {
                        while (true) {
                            // Only the first finger counts.
                            val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                            tracker.addPointerInputChange(change)
                            if (!change.pressed) {
                                if (dragging) {
                                    velocity = tracker.calculateVelocity(Velocity(fastest, fastest)).x
                                } else {
                                    motion.goTo(((change.position.x - size.width / 2f) / spacing + motion.position).roundToInt())
                                }
                                change.consume()
                                break
                            }
                            if (dragging) {
                                motion.dragBy(-change.positionChange().x / spacing)
                                change.consume()
                            } else {
                                val moved = change.position.x - down.position.x
                                if (abs(moved) > slop) {
                                    dragging = true
                                    motion.grab()
                                    motion.dragBy(-(moved - moved.sign * slop) / spacing)
                                    change.consume()
                                }
                            }
                        }
                    } finally {
                        if (dragging) motion.release(-velocity / spacing)
                    }
                }
            },
    ) {
        val position = motion.position
        val centre = size.width / 2f
        val reach = centre / spacing + 1f
        val first = max(0, floor(position - reach).toInt())
        val last = min(labels.lastIndex, ceil(position + reach).toInt())
        val nearest = DialMath.nearest(position, labels.lastIndex)
        val tickTop = 12.dp.toPx()
        val tickBottom = tickTop + 12.dp.toPx()
        val labelCentre = (tickBottom + size.height) / 2f
        val angle = uprightAngle()
        for (index in first..last) {
            val x = centre + (index - position) * spacing
            val away = (abs(x - centre) / centre).coerceIn(0f, 1f)
            val alpha = 1f - away * away
            val color = if (index == nearest) currentColor else otherColor
            drawLine(color, Offset(x, tickTop), Offset(x, tickBottom), 2.dp.toPx(), StrokeCap.Round, alpha = alpha)
            val label = labels[index]
            rotate(angle, Offset(x, labelCentre)) {
                drawText(
                    label,
                    color,
                    Offset(x - label.size.width / 2f, labelCentre - label.size.height / 2f),
                    alpha,
                )
            }
        }
        drawLine(markColor, Offset(centre, 4.dp.toPx()), Offset(centre, tickBottom + 4.dp.toPx()), 4.dp.toPx(), StrokeCap.Round)
    }
}

private val LABEL_WIDTH = 76.dp
private val LABEL_GAP = 16.dp
private val MIN_SPACING = 48.dp

/**
 * Where the dial is and what moves it. Two phases: [grab] and [dragBy] write the position
 * directly, [release] hands it to physics. Every motion starts from the current position, and a
 * finger can take over at any moment.
 *
 * Plain state and a [Job] rather than an `Animatable`, whose `snapTo` would need a coroutine for
 * every pointer event.
 */
internal class DialMotion(
    private val scope: CoroutineScope,
    private val lastIndex: Int,
    start: Int,
) {
    /** In options: 2.5 is halfway between the third and fourth. Read it only while drawing. */
    var position by mutableFloatStateOf(start.toFloat())
        private set

    var reduceMotion = false
    var onTick: () -> Unit = {}
    var onSettle: (Int) -> Unit = {}

    private val end = lastIndex.toFloat()
    private var job: Job? = null
    private var dragging = false

    /** Finger position without the rubber band. */
    private var raw = 0f
    private var ticked = start

    /** The option the user let go on, until the dial gets there. */
    private var settlingOn: Int? = null

    val isMoving: Boolean get() = job?.isActive == true

    fun grab() {
        job?.cancel()
        settlingOn = null
        dragging = true
        raw = unRubberBand(position, 0f, end)
    }

    fun dragBy(delta: Float) {
        raw += delta
        moveTo(rubberBand(raw, 0f, end))
    }

    /** Finger up, at [velocity] options per second. */
    fun release(velocity: Float) {
        dragging = false
        if (reduceMotion) return settleOn(DialMath.nearest(position, lastIndex)) { moveTo(it) }
        val target = DialMath.settleTarget(position, velocity, lastIndex)
        val settle = DialMath.settle(position, velocity, lastIndex)
        settleOn(target) { goal ->
            when (settle) {
                DialMath.Settle.Spring -> springTo(goal, velocity, AFTER_DRAG)
                DialMath.Settle.Fling -> flingFrom(DialMath.velocityToReach(position, goal))
                DialMath.Settle.FlingToEnd -> springTo(goal, flingFrom(velocity), AFTER_DRAG)
            }
            moveTo(goal)
        }
    }

    /** The user tapped an option. */
    fun goTo(index: Int) {
        settleOn(index.coerceIn(0, lastIndex)) { goal ->
            if (!reduceMotion) springTo(goal, 0f, Spring.DampingRatioNoBouncy)
            moveTo(goal)
        }
    }

    /** The camera's value changed. The user's own hand on the dial wins. */
    fun follow(index: Int) {
        if (dragging || settlingOn != null) return
        job?.cancel()
        ticked = index
        if (position == index.toFloat()) return
        job = scope.launch {
            if (!reduceMotion) springTo(index.toFloat(), 0f, Spring.DampingRatioNoBouncy, ticks = false)
            position = index.toFloat()
        }
    }

    /** The dial is going away. */
    fun finish() {
        // The scope may live on, when only the options have changed.
        job?.cancel()
        settlingOn?.let(onSettle)
        settlingOn = null
    }

    private fun settleOn(target: Int, move: suspend (Float) -> Unit) {
        job?.cancel()
        settlingOn = target
        job = scope.launch {
            move(target.toFloat())
            settlingOn = null
            onSettle(target)
        }
    }

    private suspend fun springTo(goal: Float, velocity: Float, damping: Float, ticks: Boolean = true) {
        AnimationState(position, velocity).animateTo(goal, spring(damping, STIFFNESS, 0.005f)) {
            val shown = value.coerceIn(-MAX_OVERSHOOT, end + MAX_OVERSHOOT)
            if (ticks) moveTo(shown) else position = shown
        }
    }

    /** Returns the velocity left when it stopped, which is not zero if it ran into an end. */
    private suspend fun flingFrom(velocity: Float): Float {
        var left = 0f
        AnimationState(position, velocity).animateDecay(DECAY) {
            moveTo(value.coerceIn(0f, end))
            if (value !in 0f..end) {
                left = this.velocity
                cancelAnimation()
            }
        }
        return left
    }

    private fun moveTo(value: Float) {
        position = value
        val nearest = DialMath.nearest(value, lastIndex)
        if (nearest != ticked) {
            ticked = nearest
            onTick()
        }
    }

    private companion object {
        const val AFTER_DRAG = 0.85f
        const val STIFFNESS = 700f
        const val MAX_OVERSHOOT = 0.5f
        val DECAY = exponentialDecay<Float>(DialMath.FRICTION, DialMath.STOP_VELOCITY)
    }
}
