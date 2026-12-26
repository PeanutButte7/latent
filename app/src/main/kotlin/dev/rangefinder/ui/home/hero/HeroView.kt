package dev.rangefinder.ui.home.hero

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.settings.CameraLook
import kotlinx.coroutines.flow.filterNotNull

/** The view of the model and what draws into it, for whoever puts it on a page: Home, and the steps of pairing. */
@Stable
internal class HeroViewState {
    var renderer by mutableStateOf<HeroRenderer?>(null)
    var surface by mutableStateOf<TextureView?>(null)
    var kit by mutableStateOf<HeroKit?>(null)

    /** Null for the first few milliseconds, and until then there is no model: it would change before one's eyes. */
    var look by mutableStateOf<CameraLook?>(null)
    var size by mutableStateOf(IntSize.Zero)

    /** How far the view goes on above and below the space that is meant for the model. */
    var top by mutableIntStateOf(0)
    var bottom by mutableIntStateOf(0)

    /** The model has been drawn. */
    var isShown by mutableStateOf(false)

    val model by derivedStateOf { look?.let { kit?.model(it) } }

    val framing by derivedStateOf {
        model?.takeIf { size.width > 0 }?.let {
            // Narrower than the screen, so that it floats with air on both sides, and its shadow has room.
            val side = size.width * 0.1f
            val region = Rect(side, top.toFloat(), size.width - side, (size.height - bottom).toFloat())
            HeroFraming(size.width.toFloat(), size.height.toFloat(), region, it)
        }
    }

    fun degreesPerPixel(motion: HeroMotion): Float = framing?.degreesPerPixel(motion.pose.zoom) ?: 0f

    /** What the view shows, if the model is there, which stands as [stage] has it. */
    fun picture(stage: HeroStage): HeroSnapshot? {
        val view = surface
        if (view == null || !isShown || size.width <= 0 || size.height <= 0) return null
        return view.getBitmap(size.width, size.height)?.let { HeroSnapshot(it.asImageBitmap(), size, stage, look ?: CameraLook()) }
    }
}

/** @param top how far the view goes on above and [bottom] below the space that is meant for the model, in pixels. */
@Composable
internal fun rememberHeroViewState(top: Int, bottom: Int): HeroViewState {
    val graph = LocalAppGraph.current
    val view = remember { HeroViewState() }
    SideEffect {
        view.top = top
        view.bottom = bottom
    }
    LaunchedEffect(view, graph) { graph.settings.cameraLook.collect { view.look = it } }
    return view
}

/**
 * The model on the page behind it. It fades in when it is there, which takes up to a second.
 *
 * @param mayStart false while there is something more urgent to load than a 3D engine.
 * @param standIn a picture to show until then.
 * @param isInSight false while the page is scrolled so far that nothing of it shows.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HeroView(
    view: HeroViewState,
    motion: HeroMotion,
    mayStart: Boolean,
    standIn: ImageBitmap?,
    isInSight: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val graph = LocalAppGraph.current
    val appearance = remember { Animatable(0f) }
    val fade = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    if (view.isShown) LaunchedEffect(appearance) { appearance.animateTo(1f, fade) }

    val current = view.renderer
    if (current != null) LaunchedEffect(current, view.framing) { view.framing?.let(current::frame) }

    // The layer is inside of what takes the touches: it moves along with the finger, which would then seem to stand still.
    Box(modifier.onSizeChanged { view.size = it }.graphicsLayer { alpha = if (standIn != null) 1f else appearance.value }) {
        if (standIn != null && !view.isShown) {
            val warmth = HeroLight.at(motion.light).warmth
            Image(standIn, null, Modifier.fillMaxSize(), colorFilter = ColorFilter.colorMatrix(warmthMatrix(warmth)))
        }
        if (current != null || ((mayStart || standIn != null) && HeroRenderer.running == 0)) {
            val assets = LocalContext.current.assets
            AndroidView(
                factory = { context ->
                    val new = HeroRenderer(
                        assets,
                        onModel = { view.kit = it },
                        onFirstFrame = { view.isShown = true },
                        timing = { graph.diagnostics.log("timing", it) },
                    )
                    view.renderer = new
                    TextureView(context).apply {
                        isOpaque = false
                        surfaceTextureListener = new
                        tag = new
                        view.surface = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { (it.tag as HeroRenderer).release() },
            )
            if (current != null) DrawWhileVisible(current, motion, isInSight)
            view.surface?.let { surface -> LaunchedEffect(surface) { snapshotFlow { HeroLight.at(motion.light).warmth }.collect(surface::tint) } }
        }
    }
}

/** Hands on each frame in which something moves, and none while its screen is not in front or the model is out of sight. */
@Composable
private fun DrawWhileVisible(renderer: HeroRenderer, motion: HeroMotion, isInSight: () -> Boolean) {
    val inSight by rememberUpdatedState(isInSight)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(renderer, motion, lifecycle) {
        // Not only when resumed: Home is not, while it slides back in.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { if (inSight()) motion.frame else null }.filterNotNull().collect(renderer::submit)
        }
    }
}

/** Colours the finished picture: see [HeroLight.warmth]. */
private fun TextureView.tint(warmth: Float) {
    val matrix = ColorMatrix(warmthMatrix(warmth).values)
    setLayerPaint(Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
}

private fun warmthMatrix(warmth: Float) = androidx.compose.ui.graphics.ColorMatrix().apply {
    setToScale(warmth, (1 + 2 * warmth) / 3, 1f, 1f)
}
