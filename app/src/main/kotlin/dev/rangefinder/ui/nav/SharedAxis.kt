package dev.rangefinder.ui.nav

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntOffset

/** Material's shared axis: both screens move the same short way while one fades into the other. 1 is towards the end. */
internal class SharedAxis(private val move: FiniteAnimationSpec<IntOffset>, private val fade: FiniteAnimationSpec<Float>) {
    fun enter(side: Int) = slideInHorizontally(move) { side * it / 8 } + fadeIn(fade)
    fun exit(side: Int) = slideOutHorizontally(move) { side * it / 8 } + fadeOut(fade)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberSharedAxis(): SharedAxis {
    val scheme = MaterialTheme.motionScheme
    return remember(scheme) { SharedAxis(scheme.defaultSpatialSpec(), scheme.defaultEffectsSpec()) }
}
