package dev.rangefinder.ui.remote

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.media.ImportManager
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.settings.LiveViewTurn
import dev.rangefinder.ui.common.rememberReduceMotion
import dev.rangefinder.ui.nav.ViewerSource
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch

/** Remote shooting, laid out like the phone's own camera app. Already inside the forced-dark theme. */
@Composable
fun RemoteScreen(
    onBack: () -> Unit,
    onOpenViewer: (source: ViewerSource, startHandle: Long) -> Unit,
) {
    val graph = LocalAppGraph.current
    val model = viewModel { RemoteViewModel(graph) }
    val controller = model.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val gridOverlay by model.gridOverlay.collectAsStateWithLifecycle()
    val fill by model.fill.collectAsStateWithLifecycle()
    val volumeKeyShutter by model.volumeKeyShutter.collectAsStateWithLifecycle()
    val reduceMotion = rememberReduceMotion()

    LockPortrait()
    CameraSystemBars()
    KeepConnected(controller)
    VolumeKeyShutter(volumeKeyShutter, controller.press, controller::pressShutter)
    // As in the phone's camera app, back ends a recording before it leaves the screen.
    BackHandler(enabled = state.recording) { controller.toggleMovie() }

    val snackbars = remember { SnackbarHostState() }
    Events(controller, snackbars)

    val scope = rememberCoroutineScope()
    val player = remember { LiveFramePlayer(model.timing) }
    val zoom = remember { PreviewZoom(scope) }
    SideEffect { zoom.reduceMotion = reduceMotion }
    LaunchedEffect(state.live) {
        if (state.live) {
            player.play(controller.frames)
        } else {
            player.clear()
            zoom.clear()
        }
    }

    // What was magnified is somewhere else now.
    LaunchedEffect(state.orientation, fill) { zoom.clear() }

    RemoteContent(
        state = state,
        controller = controller,
        player = player,
        zoom = zoom,
        snackbars = snackbars,
        gridOverlay = gridOverlay,
        fill = fill,
        reduceMotion = reduceMotion,
        imports = LocalAppGraph.current.media.imports,
        onToggleGrid = model::setGridOverlay,
        onFill = model::setFill,
        onTurn = model::setTurn,
        onBack = { if (state.recording) controller.toggleMovie() else onBack() },
        onCancel = {
            controller.cancelConnecting()
            onBack()
        },
        onOpenLastShot = { shot ->
            shot.handle?.let {
                controller.onOpeningViewer()
                onOpenViewer(ViewerSource.Camera, it.value.toLong())
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteContent(
    state: RemoteUiState,
    controller: RemoteController,
    player: LiveFramePlayer,
    zoom: PreviewZoom,
    snackbars: SnackbarHostState,
    gridOverlay: Boolean,
    fill: Boolean,
    reduceMotion: Boolean,
    imports: ImportManager,
    onToggleGrid: (Boolean) -> Unit,
    onFill: (Boolean) -> Unit,
    onTurn: (LiveViewTurn) -> Unit,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onOpenLastShot: (LastShot) -> Unit,
) {
    val angle = rememberUprightAngle(reduceMotion)
    val arrival = rememberLastShotArrival(state.lastShot, state.live, reduceMotion)
    var sheetOpen by rememberSaveable { mutableStateOf(false) }

    // Not the image itself: that would recompose for every frame.
    val hasPicture by remember(player) { derivedStateOf { player.image != null } }
    val showsPicture = state.live && hasPicture

    // Only on large screens, which may ignore the portrait lock. The picture goes behind these, too.
    val sides = WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)

    Box(Modifier.fillMaxSize().keepScreenOn()) {
        Scaffold(
            topBar = {
                RemoteTopBar(
                    state = state,
                    gridOverlay = gridOverlay,
                    uprightAngle = angle,
                    onBack = onBack,
                    onSet = controller::set,
                    onToggleGrid = onToggleGrid,
                    onTurn = onTurn,
                    onOpenSheet = { sheetOpen = true },
                    windowInsets = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout).union(sides),
                    modifier = Modifier.keepTouches(),
                )
            },
            bottomBar = {
                Column(Modifier.keepTouches().windowInsetsPadding(WindowInsets.navigationBars)) {
                    Offered(state.showsControls) {
                        SettingsStrip(state, angle, controller::toggleDial, Modifier.padding(horizontal = 4.dp))
                    }
                    BottomControls(
                        state = state,
                        press = controller.press,
                        onPress = controller::pressShutter,
                        uprightAngle = angle,
                        reduceMotion = reduceMotion,
                        arrival = arrival,
                        onOpenLastShot = onOpenLastShot,
                        onMode = controller::setMode,
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbars) },
            // Black in every scheme: the letterbox around the picture.
            containerColor = MaterialTheme.colorScheme.scrim,
            contentColor = MaterialTheme.colorScheme.onSurface,
            // The bars see to them.
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { bars ->
            val betweenBars = Modifier.fillMaxSize().padding(bars).windowInsetsPadding(sides)
            // The dial has its own space, so opening it neither moves nor covers what is here.
            val clear = betweenBars.padding(bottom = DIAL_SPACE)

            Box(Modifier.fillMaxSize()) {
                if (showsPicture) {
                    Box(if (fill) Modifier.fillMaxSize() else clear, Alignment.Center) {
                        Picture(state, controller, player, zoom, arrival, gridOverlay, fill, reduceMotion)
                    }
                    if (fill) {
                        ControlScrim(bars.calculateTopPadding(), atTop = true, Modifier.align(Alignment.TopCenter))
                        ControlScrim(bars.calculateBottomPadding(), atTop = false, Modifier.align(Alignment.BottomCenter))
                    }
                }
                Box(clear, Alignment.Center) {
                    if (showsPicture) {
                        PictureLabels(state, player, zoom, fill, angle)
                    } else {
                        ConnectionMessage(state, angle, onReconnect = controller::connect, onCancel = onCancel)
                    }
                    // Below the top bar, which has no room left for it on a narrow phone.
                    Offered(state.showsControls, Modifier.align(Alignment.TopEnd).padding(4.dp)) { FillButton(fill, angle, onFill) }
                }
                Box(betweenBars, Alignment.BottomCenter) {
                    ImportsPaused(imports, hidden = state.openDial != null, angle)
                    Dial(state, controller, angle, reduceMotion)
                }
            }
        }
        FlyingShot(arrival, angle, Modifier.fillMaxSize())
    }

    if (sheetOpen && state.live) {
        MoreSettingsSheet(state.settings, controller::set, onDismiss = { sheetOpen = false })
    }
}

/**
 * A control that is there only while [visible]: otherwise it can neither be seen, touched nor read out. It
 * keeps its space, so that nothing else moves.
 */
@Composable
internal fun Offered(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    val alpha = animateFloatAsState(
        if (visible) 1f else 0f, if (visible) motion.defaultEffectsSpec() else motion.fastEffectsSpec(), label = "offered",
    )
    Box(
        modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                if (visible || alpha.value > 0f) placeable.placeWithLayer(0, 0) { this.alpha = alpha.value }
            }
        },
    ) { content() }
}

/** Where the dial opens, with the gap to the strip below it. */
private val DIAL_SPACE = DIAL_HEIGHT + 4.dp

/** For controls that lie on the live view: a finger that just misses one must not move the focus. */
private fun Modifier.keepTouches(): Modifier = pointerInput(Unit) {}

@Composable
private fun Picture(
    state: RemoteUiState,
    controller: RemoteController,
    player: LiveFramePlayer,
    zoom: PreviewZoom,
    arrival: LastShotArrival,
    gridOverlay: Boolean,
    fill: Boolean,
    reduceMotion: Boolean,
) {
    val shape = if (fill) Modifier.fillMaxSize() else Modifier.aspectRatio(state.orientation.shownRatio(player.aspectRatio))
    LiveView(
        player = player,
        zoom = zoom,
        orientation = state.orientation,
        focusPoint = state.focusPoint,
        exposures = state.exposures,
        showGrid = gridOverlay,
        fill = fill,
        reduceMotion = reduceMotion,
        onFocus = controller::focusAt,
        modifier = shape.onGloballyPositioned { arrival.frame = it.boundsInRoot() },
    )
}

/** On the picture, clear of the controls: within the whole frame, or between the bars if the picture fills the screen. */
@Composable
private fun PictureLabels(
    state: RemoteUiState,
    player: LiveFramePlayer,
    zoom: PreviewZoom,
    fill: Boolean,
    uprightAngle: () -> Float,
) {
    Box(if (fill) Modifier.fillMaxSize() else Modifier.aspectRatio(state.orientation.shownRatio(player.aspectRatio))) {
        SavingLabel(player, state.exposures, uprightAngle, Modifier.align(Alignment.TopCenter).padding(24.dp))
        state.countdown?.let { Countdown(it, uprightAngle, Modifier.align(Alignment.Center)) }
        MagnifiedLabel(zoom, uprightAngle, Modifier.align(Alignment.BottomCenter).padding(4.dp))
        state.recordingSince?.takeIf { state.recording }?.let {
            RecordingTime(it, uprightAngle, Modifier.align(Alignment.TopCenter).padding(24.dp))
        }
    }
}

/** Where the dial opens, which is empty otherwise. Says that photos wait for this screen to be closed. */
@Composable
private fun ImportsPaused(imports: ImportManager, hidden: Boolean, uprightAngle: () -> Float, modifier: Modifier = Modifier) {
    val phase by imports.phase.collectAsStateWithLifecycle()
    val queue by imports.queue.collectAsStateWithLifecycle()
    if (hidden || phase != ImportPhase.RemoteOpen) return
    val description = pluralStringResource(R.plurals.remote_imports_paused_description, queue.remaining, queue.remaining)
    // Small enough to stay in its place when turned for landscape.
    Box(modifier.height(DIAL_SPACE).padding(bottom = 4.dp), Alignment.Center) {
        Surface(
            Modifier.width(DIAL_HEIGHT).uprightIn(uprightAngle).clearAndSetSemantics { contentDescription = description },
            shape = MaterialTheme.shapes.large,
            color = floatingContainerColor,
        ) {
            Column(
                Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_library_download), contentDescription = null, Modifier.size(16.dp), tint = color)
                    Text("${queue.remaining}", Modifier.padding(start = 4.dp), color, style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    stringResource(R.string.remote_imports_paused),
                    color = color,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Dial(
    state: RemoteUiState,
    controller: RemoteController,
    uprightAngle: () -> Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val open = state.openDial?.let { state.settings[it] }
    // Keeps the dial's content while it leaves.
    var shown by remember { mutableStateOf(open) }
    SideEffect { if (open != null) shown = open }

    // Rises from the strip that opened it and sinks back into it, faster.
    val enterFade = fadeIn(tween(200, easing = LinearOutSlowInEasing))
    val exitFade = fadeOut(tween(120, easing = LinearOutSlowInEasing))
    AnimatedVisibility(
        visible = open != null,
        modifier = modifier,
        enter = if (reduceMotion) enterFade else {
            enterFade + slideInVertically(tween(200, easing = LinearOutSlowInEasing)) { it / 4 }
        },
        exit = if (reduceMotion) exitFade else {
            exitFade + slideOutVertically(tween(120, easing = LinearOutSlowInEasing)) { it / 4 }
        },
    ) {
        val setting = open ?: shown ?: return@AnimatedVisibility
        // Going from one setting to another swaps the ruler without animation.
        Surface(
            Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = floatingContainerColor,
        ) {
            key(setting.id) {
                SettingsDial(
                    setting = setting,
                    uprightAngle = uprightAngle,
                    reduceMotion = reduceMotion,
                    onSettle = { controller.set(setting.id, it) },
                )
            }
        }
    }
}

// -- Effects -------------------------------------------------------------------------------------

/** Opens the link while the screen is in front, asking for the Wi-Fi permission first if needed. */
@Composable
private fun KeepConnected(controller: RemoteController) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        controller.onResume(permitted = context.missingLinkPermissions().isEmpty())
    }
    // Resumed rather than started: while the viewer closes, or a back gesture only peeks at this
    // screen, the camera still belongs to the viewer.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val missing = context.missingLinkPermissions()
        if (missing.isEmpty() || asked) {
            controller.onResume(permitted = missing.isEmpty())
        } else {
            asked = true
            request.launch(missing.toTypedArray())
        }
    }
    // Closed for certain, though still on its way out. The library takes the camera back now, and nothing
    // that was under way here may answer that by opening remote mode again.
    val library = LocalAppGraph.current.media.camera
    LaunchedEffect(controller, library) {
        library.remoteOpen.dropWhile { !it }.collect { open -> if (!open) controller.onOpeningViewer() }
    }
    // Stopped rather than paused: the system's Wi-Fi dialog pauses this screen while connecting.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (activity?.isChangingConfigurations != true) controller.onStop()
    }
    // Navigation may drop this content before its lifecycle reaches ON_STOP.
    DisposableEffect(controller) {
        onDispose { if (activity?.isChangingConfigurations != true) controller.onStop() }
    }
}

private fun Context.missingLinkPermissions(): List<String> {
    val needed = LinkPermissions.bluetooth +
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(LinkPermissions.nearbyWifi) else emptyList()
    return needed.filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Camera apps hide the status bar. A swipe from the edge still shows it for a moment. The navigation bar
 * stays, without the shade Android puts behind three buttons: the picture's own scrim is there already.
 * The icons are light because the theme is dark, see `RangefinderTheme`.
 */
@Composable
private fun CameraSystemBars() {
    val window: Window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val before = controller.systemBarsBehavior
        val shaded = window.isNavigationBarContrastEnforced
        window.isNavigationBarContrastEnforced = false
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.statusBars())
            controller.systemBarsBehavior = before
            window.isNavigationBarContrastEnforced = shaded
        }
    }
}

/** Haptics and short messages. */
@Composable
private fun Events(controller: RemoteController, snackbars: SnackbarHostState) {
    val haptics = LocalHapticFeedback.current
    val resources = LocalResources.current
    LaunchedEffect(controller, haptics, resources) {
        controller.events.collect { event ->
            when (event) {
                RemoteEvent.ShutterFired -> haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                RemoteEvent.TimerTick -> haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                RemoteEvent.FocusLocked -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                else -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
            }
            val message = when (event) {
                RemoteEvent.ShutterFired, RemoteEvent.TimerTick, RemoteEvent.FocusLocked, RemoteEvent.FocusFailed -> null
                is RemoteEvent.SettingRefused -> resources.getString(
                    R.string.remote_message_refused,
                    resources.getString(event.id.nameRes),
                    event.label,
                )
                RemoteEvent.CaptureFailed -> resources.getString(R.string.remote_message_capture_failed)
                RemoteEvent.BluetoothShutterFailed ->
                    resources.getString(R.string.remote_message_bluetooth_shutter_failed)
                RemoteEvent.MovieFailed -> resources.getString(R.string.remote_message_movie_failed)
                RemoteEvent.MovieUnsupported -> resources.getString(R.string.remote_message_movie_unsupported)
            }
            if (message != null) {
                // The newest message replaces the one on screen instead of queueing behind it.
                snackbars.currentSnackbarData?.dismiss()
                launch { snackbars.showSnackbar(message) }
            }
        }
    }
}
