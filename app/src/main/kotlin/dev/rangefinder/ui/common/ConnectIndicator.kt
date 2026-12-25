package dev.rangefinder.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import dev.rangefinder.LocalAppGraph
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/**
 * Shows how far along connecting is: [determinate] with what to draw, or [indeterminate] while there
 * is nothing to go by. The progress only ever grows.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectIndicator(indeterminate: @Composable () -> Unit, determinate: @Composable (progress: () -> Float) -> Unit) {
    val estimate by LocalAppGraph.current.connectProgress.estimate.collectAsState()
    val target by produceState(estimate?.fraction(), estimate) {
        do {
            value = estimate?.fraction()
            delay(TICK)
        } while (estimate != null)
    }
    val reached = target
    if (reached == null) {
        indeterminate()
        return
    }
    // Material's own spring joins the ticks, and the jump when a step ends early, into one movement.
    val moving = animateFloatAsState(reached, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "connecting")
    // A spring that is sent on its way again and again can overshoot by a hair and come back.
    val furthest = remember { floatArrayOf(0f) }
    determinate {
        furthest[0] = maxOf(furthest[0], moving.value)
        furthest[0]
    }
}

private val TICK = 200.milliseconds
