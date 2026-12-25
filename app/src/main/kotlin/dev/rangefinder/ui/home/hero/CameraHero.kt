package dev.rangefinder.ui.home.hero

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.rangefinder.AppGraph
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.camera.SettingId
import dev.rangefinder.link.LinkState
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.LibraryPhase
import dev.rangefinder.ui.common.rememberReduceMotion
import dev.rangefinder.ui.remote.decodeSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds

/** What the hero has to know for longer than it is on screen. */
internal class HeroMemory : ViewModel() {
    val photos = NewPhotoWatch()

    /** As the camera last said over Bluetooth. Over Wi-Fi it does not say, but it is still the same battery. */
    var battery by mutableStateOf<Int?>(null)

    /** The model as it last looked, to stand in for it until it is drawn again. */
    var picture: HeroSnapshot? = null
}

/** A picture of the model, and what it only fits. */
internal class HeroSnapshot(val bitmap: ImageBitmap, val size: IntSize, val stage: HeroStage, val dark: Boolean, val hood: Boolean)

@Composable
internal fun rememberHeroMemory(graph: AppGraph): HeroMemory {
    val memory = viewModel { HeroMemory() }
    LaunchedEffect(memory, graph) {
        graph.link.state.collect { link ->
            when {
                link is LinkState.Bluetooth && link.batteryPercent != null -> memory.battery = link.batteryPercent
                heroStage(link) == HeroStage.Away -> memory.battery = null
            }
        }
    }
    return memory
}

/**
 * Becomes true when the model may be loaded: after the photos that a start shows from last time, so
 * that it takes nothing away from them, or a moment later if there are none.
 */
@Composable
internal fun rememberMayStartHero(graph: AppGraph, photosShown: () -> Boolean): Boolean {
    var may by remember { mutableStateOf(false) }
    val shown by rememberUpdatedState(photosShown)
    LaunchedEffect(graph) {
        if (!graph.showsHero) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        withTimeoutOrNull(LONGEST_WAIT) { snapshotFlow { shown() }.first { it } }
        may = true
    }
    return may
}

/**
 * The camera itself, to turn around, and to touch. What it shows comes from the link, the library, the
 * imports and the settings Remote saw last; see docs/DESIGN.md.
 *
 * @param mayStart false while there is something more urgent to load than a 3D engine.
 * @param top how far the view goes on above and [bottom] below the space that is meant for the model.
 * @param onScroll takes a vertical drag, which is for the page.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CameraHero(
    name: String,
    memory: HeroMemory,
    collapse: HeroCollapse,
    mayStart: Boolean,
    top: Int,
    bottom: Int,
    /** What a tap on the body does, for TalkBack; null if nothing. */
    bodyAction: String?,
    onPart: (HeroPart) -> Unit,
    onScroll: (Float) -> Unit,
    onScrollEnd: (velocity: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val scheme = MaterialTheme.motionScheme
    val specs = remember(scheme) { HeroSpecs.from(scheme.slowSpatialSpec(), scheme.slowEffectsSpec(), scheme.fastEffectsSpec()) }
    val link by graph.link.state.collectAsStateWithLifecycle()
    val stage = heroStage(link)
    val motion = rememberSaveable(saver = HeroMotion.Saver) { HeroMotion(stage) }
    motion.attach(scope, specs, reduceMotion)

    var renderer by remember { mutableStateOf<HeroRenderer?>(null) }
    var surface by remember { mutableStateOf<TextureView?>(null) }
    var bare by remember { mutableStateOf<HeroModel?>(null) }
    var hooded by remember { mutableStateOf<HeroModel?>(null) }
    // Null for the first few milliseconds, and until then there is no model: it would change before one's eyes.
    val hood by remember(graph) { graph.settings.squareHood }.collectAsStateWithLifecycle(null)
    val model = hood?.let { if (it) hooded ?: bare else bare }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val framing = remember(model, size, top, bottom) {
        model?.takeIf { size.width > 0 }?.let {
            // Narrower than the screen, so that it floats with air on both sides.
            val side = size.width * 0.08f
            val region = Rect(side, top.toFloat(), size.width - side, (size.height - bottom).toFloat())
            HeroFraming(size.width.toFloat(), size.height.toFloat(), region, it)
        }
    }
    val appearance = remember { Animatable(0f) }
    var isShown by remember { mutableStateOf(false) }

    // The engine needs up to a second for its first frame, every time Home comes back. Until then the
    // model is seen as it was left.
    val dark = isSystemInDarkTheme()
    val standIn = remember(size, dark, hood) {
        memory.picture?.takeIf { it.size == size && it.dark == dark && it.stage == stage && (hood == null || it.hood == hood) }?.bitmap
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        val view = surface
        if (view != null && isShown && size.width > 0 && size.height > 0) {
            view.getBitmap(size.width, size.height)?.let { memory.picture = HeroSnapshot(it.asImageBitmap(), size, stage, dark, hood == true) }
        }
    }
    if (isShown) LaunchedEffect(appearance) { appearance.animateTo(1f, specs.light) }

    val imports by graph.media.imports.phase.collectAsStateWithLifecycle()
    val transferring = imports == ImportPhase.Running
    LaunchedEffect(motion, stage) { motion.enter(stage) }
    FollowConnecting(graph, motion, stage)
    FollowCamera(graph, motion, memory, stage, transferring, reduceMotion) { isShown }

    val current = renderer
    if (current != null) {
        LaunchedEffect(current, framing) { framing?.let(current::frame) }
        LaunchedEffect(current, model) { if (model != null) showPictures(graph, motion, current) }
    }

    val status = stringResource(
        when (stage) {
            HeroStage.Away -> R.string.hero_away
            HeroStage.Nearby -> R.string.hero_nearby
            HeroStage.Connecting -> R.string.hero_connecting
            HeroStage.Connected -> R.string.hero_connected
        },
        name,
    )
    val description = listOfNotNull(
        status,
        memory.battery?.let { stringResource(if (it <= LOW_BATTERY) R.string.hero_battery_low else R.string.hero_battery, it) },
        if (transferring) stringResource(R.string.hero_transferring) else null,
    ).joinToString()
    val openRemote = stringResource(R.string.library_open_remote)
    val openNewest = stringResource(R.string.hero_open_newest)
    val faceFront = stringResource(R.string.hero_face_front)
    val currentOnPart by rememberUpdatedState(onPart)
    val currentOnScroll by rememberUpdatedState(onScroll)
    val currentOnScrollEnd by rememberUpdatedState(onScrollEnd)
    val currentFraming by rememberUpdatedState(framing)
    val currentModel by rememberUpdatedState(model)
    val reach = with(LocalDensity.current) { 24.dp.toPx() }

    Box(
        modifier
            .onSizeChanged { size = it }
            // Outside of the layer: that moves along with the finger, which would then seem to stand still.
            .pointerInput(motion) {
                awaitEachGesture {
                    touch(
                        motion,
                        degreesPerPixel = { currentFraming?.degreesPerPixel(motion.pose.zoom) ?: 0f },
                        partAt = { position ->
                            val frame = currentFraming
                            val shape = currentModel
                            if (frame == null || shape == null) null else partAt(position, shape, frame, motion.pose, reach)
                        },
                        onPart = { currentOnPart(it) },
                        onScroll = { currentOnScroll(it) },
                        onScrollEnd = { currentOnScrollEnd(it) },
                    )
                }
            }
            .graphicsLayer {
                // Leaves upwards behind the bar, getting smaller, as far as the photos have come.
                val gone = collapse.fraction.takeIf { collapse.range > 0 } ?: 0f
                translationY = -collapse.offset * 0.5f
                scaleX = 1 - 0.35f * gone
                scaleY = scaleX
                transformOrigin = TransformOrigin(0.5f, top / this.size.height.coerceAtLeast(1f))
                alpha = (if (standIn != null) 1f else appearance.value) * (1 - gone * 1.15f).coerceAtLeast(0f)
            }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (bodyAction != null) {
                    role = Role.Button
                    onClick(bodyAction) { currentOnPart(HeroPart.Body); true }
                }
                customActions = listOf(
                    CustomAccessibilityAction(openRemote) { currentOnPart(HeroPart.Lens); true },
                    CustomAccessibilityAction(openNewest) { currentOnPart(HeroPart.RearScreen); true },
                    CustomAccessibilityAction(faceFront) { motion.returnToRest(); true },
                )
            },
    ) {
        if (standIn != null && !isShown) {
            val warmth = HeroLight.at(motion.light).warmth
            Image(standIn, null, Modifier.fillMaxSize(), colorFilter = ColorFilter.colorMatrix(warmthMatrix(warmth)))
        }
        if (mayStart || standIn != null || renderer != null) {
            val assets = LocalContext.current.assets
            AndroidView(
                factory = { context ->
                    val new = HeroRenderer(
                        assets,
                        onModel = { without, with ->
                            bare = without
                            hooded = with
                        },
                        onFirstFrame = { isShown = true },
                        timing = { graph.diagnostics.log("timing", it) },
                    )
                    renderer = new
                    TextureView(context).apply {
                        isOpaque = false
                        surfaceTextureListener = new
                        tag = new
                        surface = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { (it.tag as HeroRenderer).release() },
            )
            if (current != null) DrawWhileVisible(current, motion, collapse)
            surface?.let { view -> LaunchedEffect(view) { snapshotFlow { HeroLight.at(motion.light).warmth }.collect(view::tint) } }
        }
    }
}

/** Hands on each frame in which something moves, and none while Home is not in front or the model is out of sight. */
@Composable
private fun DrawWhileVisible(renderer: HeroRenderer, motion: HeroMotion, collapse: HeroCollapse) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(renderer, motion, lifecycle) {
        // Not only when resumed: Home is not, while it slides back in.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { if (collapse.range > 0 && collapse.isGone) null else motion.frame }.filterNotNull().collect(renderer::submit)
        }
    }
}

/** Colours the finished picture: see [HeroLight.warmth]. */
private fun TextureView.tint(warmth: Float) {
    val matrix = ColorMatrix(warmthMatrix(warmth).values)
    setLayerPaint(Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
}

@Composable
private fun FollowConnecting(graph: AppGraph, motion: HeroMotion, stage: HeroStage) {
    if (stage != HeroStage.Connecting) return
    LaunchedEffect(graph, motion) {
        // An estimate may be given up in the middle. The model does not turn away again for that.
        var furthest = 0f
        combine(graph.connectProgress.estimate, graph.link.state, ::Pair).collectLatest { (estimate, link) ->
            val step = (link as? LinkState.WifiStarting)?.step ?: return@collectLatest
            while (true) {
                val known = estimate?.fraction()
                furthest = max(furthest, known ?: stepProgress(step))
                motion.connecting(furthest)
                if (known == null) break
                delay(PROGRESS_TICK)
            }
        }
    }
}

@Composable
private fun FollowCamera(
    graph: AppGraph,
    motion: HeroMotion,
    memory: HeroMemory,
    stage: HeroStage,
    transferring: Boolean,
    reduceMotion: Boolean,
    isShown: () -> Boolean,
) {
    LaunchedEffect(motion, graph) {
        graph.link.state.collect { if (it is LinkState.Failed) motion.refuse() }
    }
    LaunchedEffect(motion, stage, memory.battery, transferring, reduceMotion) {
        var blink = true
        motion.lamp = heroLamp(stage, memory.battery, transferring, blink)
        if (!transferring || reduceMotion) return@LaunchedEffect
        // Only when some more of the file has arrived: a transfer that hangs does not blink.
        graph.media.imports.progress.filterNotNull().collect {
            blink = !blink
            motion.lamp = heroLamp(stage, memory.battery, transferring, blink)
            delay(BLINK)
        }
    }
    LaunchedEffect(motion, graph) {
        graph.media.camera.state.collect { library ->
            val camera = (graph.link.state.value as? LinkState.Wifi)?.camera
            if (camera == null || library.phase != LibraryPhase.Live) return@collect
            if (memory.photos.onList(camera, library.items.firstOrNull()?.id)) {
                // Back from Remote the model has to be there first.
                snapshotFlow { isShown() }.first { it }
                motion.capture()
            }
        }
    }
}

/** The dials with their ISO window, and the newest photo on the rear screen. Runs until cancelled. */
private suspend fun showPictures(graph: AppGraph, motion: HeroMotion, renderer: HeroRenderer) {
    var iso: String? = null
    var hasPicture = false
    val dials = graph.settings.remoteSettings.map(::decodeSettings).distinctUntilChanged().map { settings ->
        {
            val new = heroDials(settings)
            if (settings.isNotEmpty()) {
                fun label(id: SettingId) = settings[id]?.current?.label
                graph.diagnostics.log(
                    "hero",
                    "dials: shutter ${label(SettingId.ShutterSpeed)}, exposure ${label(SettingId.ExposureCompensation)}, ISO ${label(SettingId.Iso)}",
                )
            }
            motion.dials(new)
            if (new.iso != iso) renderer.show(HeroPicture.Iso, isoPicture(new.iso))
            iso = new.iso
        }
    }
    val photo = newestPicture(graph.media.camera).map { bitmap ->
        {
            renderer.show(HeroPicture.RearScreen, bitmap)
            hasPicture = true
            motion.screen(graph.link.state.value is LinkState.Wifi)
        }
    }
    val link = graph.link.state.map { it is LinkState.Wifi }.distinctUntilChanged().map { on ->
        { motion.screen(on && hasPicture) }
    }
    merge(dials, photo, link).collect { it() }
}

private enum class Touch { Undecided, Spin, Scroll, Zoom, Over }

/**
 * One gesture, from the first finger down to the last one up. A sideways drag turns the model and an
 * upright one scrolls the page; which of them is decided once. A second finger zooms instead.
 */
private suspend fun AwaitPointerEventScope.touch(
    motion: HeroMotion,
    degreesPerPixel: () -> Float,
    partAt: (Offset) -> HeroPart?,
    onPart: (HeroPart) -> Unit,
    onScroll: (Float) -> Unit,
    onScrollEnd: (velocity: Float) -> Unit,
) {
    val down = awaitFirstDown()
    val caught = motion.isSpinning
    motion.catchSpin()
    val part = if (caught) null else partAt(down.position)
    part?.let(motion::press)
    var kind = Touch.Undecided
    val velocity = VelocityTracker()
    velocity.addPosition(down.uptimeMillis, down.position)
    var finished = false
    try {
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            val finger = event.changes.find { it.id == down.id }
            if (pressed >= 2 && (kind == Touch.Undecided || kind == Touch.Spin)) {
                kind = Touch.Zoom
                motion.release()
            }
            if (kind == Touch.Undecided && finger != null) {
                val way = finger.position - down.position
                if (way.getDistance() > viewConfiguration.touchSlop) {
                    kind = if (abs(way.x) >= abs(way.y)) Touch.Spin else Touch.Scroll
                    motion.release()
                }
            } else if (kind == Touch.Zoom) {
                if (pressed >= 2) {
                    motion.zoomBy(event.calculateZoom())
                } else {
                    // The finger that is left over neither turns nor presses anything.
                    kind = Touch.Over
                    motion.endZoom()
                }
            } else if (finger != null && finger.pressed) {
                val way = finger.positionChange()
                when (kind) {
                    Touch.Spin -> degreesPerPixel().let { motion.spinBy(way.x * it, way.y * it) }
                    Touch.Scroll -> onScroll(way.y)
                    else -> Unit
                }
            }
            if (finger != null) velocity.addPosition(finger.uptimeMillis, finger.position)
            if (kind != Touch.Undecided) event.changes.forEach { it.consume() }
            if (pressed == 0) break
        }
        finished = true
    } finally {
        motion.release()
        val speed = if (finished) velocity.calculateVelocity() else Velocity.Zero
        when (kind) {
            Touch.Spin -> degreesPerPixel().let { motion.letGo(speed.x * it, speed.y * it) }
            Touch.Scroll -> onScrollEnd(speed.y)
            Touch.Zoom -> motion.endZoom()
            else -> Unit
        }
    }
    if (kind != Touch.Undecided || caught) return
    // Only a model that was turned has something to go back to: otherwise no tap waits for a second one.
    if (motion.isDisplaced) {
        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
        if (second != null) {
            motion.returnToRest()
            do {
                val event = awaitPointerEvent()
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            return
        }
    }
    part?.let(onPart)
}

private val PROGRESS_TICK = 200.milliseconds
private val LONGEST_WAIT = 1200.milliseconds
private val BLINK = 400.milliseconds

private fun warmthMatrix(warmth: Float) = androidx.compose.ui.graphics.ColorMatrix().apply {
    setToScale(warmth, (1 + 2 * warmth) / 3, 1f, 1f)
}
