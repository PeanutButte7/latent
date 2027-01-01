package dev.latent.ui.home.hero

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.latent.AppGraph
import dev.latent.LocalAppGraph
import dev.latent.R
import dev.latent.camera.SettingId
import dev.latent.link.LinkState
import dev.latent.media.ImportPhase
import dev.latent.media.LibraryPhase
import dev.latent.settings.CameraLook
import dev.latent.ui.common.RosterCamera
import dev.latent.ui.common.rememberReduceMotion
import dev.latent.ui.common.rosterMatch
import dev.latent.ui.remote.decodeSettings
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

/**
 * What the hero has to know for longer than it is on screen.
 *
 * @param picture of the model as the last step of pairing left it, for Home to carry on from.
 */
internal class HeroMemory(picture: HeroSnapshot? = null) : ViewModel() {
    val photos = NewPhotoWatch()

    /** As the camera last said over Bluetooth. Over Wi-Fi it does not say, but it is still the same battery. */
    var battery by mutableStateOf<Int?>(null)

    /** The model as it last looked, to stand in for it until it is drawn again. */
    var picture = picture

    /** Until the model itself has taken the place of the picture that was handed over. */
    var isHandedOver = picture != null
}

/** Takes the look of the model from the last step of pairing to Home. Whoever takes it leaves nothing behind. */
internal object HeroHandover {
    private var picture: HeroSnapshot? = null

    fun leave(picture: HeroSnapshot) {
        this.picture = picture
    }

    fun take(): HeroSnapshot? = picture.also { picture = null }
}

/** A picture of the model, and what it only fits. */
internal class HeroSnapshot(val bitmap: ImageBitmap, val size: IntSize, val stage: HeroStage, val look: CameraLook, val camera: RosterCamera)

@Composable
internal fun rememberHeroMemory(graph: AppGraph): HeroMemory {
    val memory = viewModel { HeroMemory(HeroHandover.take()) }
    LaunchedEffect(memory, graph) { graph.battery.collect { memory.battery = it } }
    return memory
}

/**
 * Becomes true when the model may be loaded: after the first frames of the screen, so that it
 * takes nothing away from them.
 */
@Composable
internal fun rememberMayStartHero(graph: AppGraph): Boolean {
    var may by remember { mutableStateOf(false) }
    LaunchedEffect(graph) {
        if (!graph.showsHero) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        may = true
    }
    return may
}

/**
 * The camera itself, to turn around, and to touch. What it shows comes from the link, the library, the
 * imports and the settings Remote saw last; see docs/DESIGN.md.
 *
 * An upright drag is left to the page around it.
 *
 * @param mayStart false while there is something more urgent to load than a 3D engine.
 * @param top how far the view goes on above and [bottom] below the space that is meant for the model, in pixels.
 * @param isInSight false while the page is scrolled so far that nothing of it shows.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CameraHero(
    name: String,
    memory: HeroMemory,
    mayStart: Boolean,
    top: Int,
    bottom: Int,
    /** What a tap on the body does, for TalkBack; null if nothing. */
    bodyAction: String?,
    /** Whether the other parts do something of their own. */
    canUseCamera: Boolean,
    /** Whether those include the ones for Remote. */
    canOpenRemote: Boolean,
    onPart: (HeroPart) -> Unit,
    isInSight: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val scheme = MaterialTheme.motionScheme
    val specs = remember(scheme) { HeroSpecs.from(scheme.slowSpatialSpec(), scheme.slowEffectsSpec(), scheme.fastEffectsSpec()) }
    val link by graph.link.state.collectAsStateWithLifecycle()
    val linkStage = heroStage(link)
    // Handed over by pairing it looks connected, and only leaves for where the link has it once it can be seen to move.
    var isArriving by remember { mutableStateOf(memory.isHandedOver) }
    val stage = if (isArriving) HeroStage.Connected else linkStage
    val motion = rememberSaveable(saver = HeroMotion.Saver) { HeroMotion(stage) }
    motion.attach(scope, specs, reduceMotion)

    val view = rememberHeroViewState(top, bottom)
    if (isArriving && (view.isShown || HeroRenderer.isUnavailable)) {
        LaunchedEffect(memory) {
            memory.isHandedOver = false
            isArriving = false
        }
    }

    // The last one it knew: none is paired for a moment while forgetting it leads away from here.
    var match by remember(graph) { mutableStateOf(graph.link.paired.value?.rosterMatch()) }
    LaunchedEffect(graph) { graph.link.paired.filterNotNull().collect { match = it.rosterMatch() } }
    val models by graph.heroCameras.collectAsStateWithLifecycle()
    val camera = match?.camera?.orNearest(models.orEmpty())
    SideEffect { view.match = match }
    val changes = remember(motion, view) { HeroChanges(motion, view) }
    if (view.isShown && camera != null) LaunchedEffect(changes, camera) { changes.to(camera) }

    // The engine needs up to a second for its first frame, every time Home comes back. Until then the
    // model is seen as it was left.
    val standIn = remember(view.size, view.wornLook, camera) {
        memory.picture?.takeIf {
            it.size == view.size && it.stage == stage && it.camera == camera && (view.wornLook == null || it.look == view.wornLook)
        }?.bitmap
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { view.picture(stage)?.let { memory.picture = it } }

    val imports by graph.media.imports.phase.collectAsStateWithLifecycle()
    val transferring = imports == ImportPhase.Running
    LaunchedEffect(motion, stage) { motion.enter(stage) }
    FollowConnecting(graph, motion, stage)
    FollowCamera(graph, motion, memory, stage, transferring, reduceMotion) { view.isShown }

    val current = view.renderer
    if (current != null) {
        LaunchedEffect(current, view.model) { if (view.model != null) showPictures(graph, motion, current) }
    }

    val status = stringResource(
        when (linkStage) {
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
    // What does nothing does not give way under the finger either.
    val doesSomething by rememberUpdatedState { part: HeroPart ->
        when {
            !canUseCamera || part == HeroPart.Body -> bodyAction != null
            part == HeroPart.RearScreen -> true
            else -> canOpenRemote
        }
    }
    val reach = with(LocalDensity.current) { 24.dp.toPx() }

    HeroView(
        view, motion, camera, mayStart, standIn.takeUnless { HeroRenderer.isUnavailable }, isInSight,
        modifier
            .pointerInput(motion, view) {
                awaitEachGesture {
                    touch(
                        motion,
                        degreesPerPixel = { view.degreesPerPixel(motion) },
                        partAt = { position ->
                            val frame = view.framing
                            val shape = view.model
                            if (frame == null || shape == null) null else partAt(position, shape, frame, motion.pose, reach)?.takeIf(doesSomething)
                        },
                        onPart = { currentOnPart(it) },
                    )
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (bodyAction != null) {
                    role = Role.Button
                    onClick(bodyAction) { currentOnPart(HeroPart.Body); true }
                }
                customActions = listOfNotNull(
                    CustomAccessibilityAction(openRemote) { currentOnPart(HeroPart.Lens); true }.takeIf { canOpenRemote },
                    CustomAccessibilityAction(openNewest) { currentOnPart(HeroPart.RearScreen); true }.takeIf { canUseCamera },
                    CustomAccessibilityAction(faceFront) { motion.returnToRest(); true },
                )
            },
    )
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
    LaunchedEffect(motion, stage) { motion.pulse(stage == HeroStage.Connecting) }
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

/** For a model that is only to be turned: what [touch] does without anything to press. */
internal fun Modifier.turnsHero(motion: HeroMotion, view: HeroViewState): Modifier = pointerInput(motion, view) {
    awaitEachGesture { touch(motion, { view.degreesPerPixel(motion) }, partAt = { null }, onPart = {}) }
}

/**
 * One gesture, from the first finger down to the last one up. A sideways drag turns the model. An upright one
 * is left alone, for the page to scroll; which of them it is is decided once. A second finger zooms instead.
 */
private suspend fun AwaitPointerEventScope.touch(
    motion: HeroMotion,
    degreesPerPixel: () -> Float,
    partAt: (Offset) -> HeroPart?,
    onPart: (HeroPart) -> Unit,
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
                    // Not consumed: the page takes over from here.
                    if (kind == Touch.Scroll) break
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
                if (kind == Touch.Spin) degreesPerPixel().let { motion.spinBy(way.x * it, way.y * it) }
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
private val BLINK = 400.milliseconds
