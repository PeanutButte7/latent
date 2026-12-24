package dev.rangefinder.ui.remote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.OrientationEventListener
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect

/** Keeps the layout in portrait while shown, and puts back whatever was set before. */
@SuppressLint("SourceLockedOrientationActivity") // Camera apps turn their icons, not their layout.
@Composable
internal fun LockPortrait() {
    val activity = LocalActivity.current ?: return
    // Saved, because locking may itself recreate the activity with the lock already in place.
    val before = rememberSaveable { activity.requestedOrientation }
    DisposableEffect(activity) {
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose {
            if (!activity.isChangingConfigurations) activity.requestedOrientation = before
        }
    }
}

/**
 * The angle that keeps icons upright as the phone turns, in degrees. Read it while drawing, as
 * [uprightIn] does, so that turning the phone does not recompose anything.
 */
@Composable
internal fun rememberUprightAngle(reduceMotion: Boolean): () -> Float {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var target by rememberSaveable { mutableIntStateOf(0) }
    LifecycleStartEffect(context) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                target = uprightAngle(target, (orientation + activity.displayDegrees()) % 360)
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onStopOrDispose { listener.disable() }
    }
    val angle = remember { Animatable(target.toFloat()) }
    LaunchedEffect(target, reduceMotion) {
        if (reduceMotion) angle.snapTo(target.toFloat())
        else angle.animateTo(target.toFloat(), tween(250, easing = FastOutSlowInEasing))
    }
    return remember { { angle.value } }
}

/** Normally 0, but large screens may ignore the portrait lock and turn the layout themselves. */
private fun Activity?.displayDegrees(): Int = (this?.display?.rotation ?: 0) * 90

/**
 * The icon angle for a phone turned [device] degrees clockwise, given the [current] one.
 * It moves by at most half a turn, and holds still until the phone is well into a quadrant so
 * that icons do not flicker around the diagonals.
 */
internal fun uprightAngle(current: Int, device: Int): Int {
    fun shortest(degrees: Int) = Math.floorMod(degrees + 180, 360) - 180
    if (kotlin.math.abs(shortest(-device - current)) <= 60) return current
    val quadrant = (device + 45) / 90 * 90
    return current + shortest(-quadrant - current)
}

internal fun Modifier.uprightIn(angle: () -> Float): Modifier = graphicsLayer { rotationZ = angle() }
