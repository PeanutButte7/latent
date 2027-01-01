package dev.latent.ui.remote

import dev.latent.camera.Camera
import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.CameraOrientation
import dev.latent.camera.CameraRemote
import dev.latent.camera.FocusState
import dev.latent.camera.LiveFrame
import dev.latent.camera.RemoteSetting
import dev.latent.camera.RemoteStatus
import dev.latent.camera.SettingId
import dev.latent.camera.SettingOption
import dev.latent.camera.cameraOrientation
import dev.latent.camera.exifOrientation
import dev.latent.link.BlockReason
import dev.latent.link.CameraLink
import dev.latent.link.LinkException
import dev.latent.link.LinkState
import dev.latent.link.ShutterAction
import dev.latent.settings.LiveViewTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * State and actions of the remote screen, with no Android or UI types.
 *
 * Call it from one thread; both scopes must dispatch to that thread.
 *
 * @param scope lives as long as the screen's state.
 * @param commandScope outlives the screen, so that a photo being taken or a half-press being
 * released is not cut short when the user leaves.
 * @param onHeld is told how the camera is held whenever that is learned anew, to [startFrom] next time.
 * @param timing gets a line for each thing the user had to wait for.
 */
internal class RemoteController(
    private val link: CameraLink,
    private val scope: CoroutineScope,
    private val commandScope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val onHeld: (CameraOrientation) -> Unit = {},
    private val timing: (String) -> Unit = {},
) {
    /** A new instance each time remote mode is opened, even if the camera reuses its object. */
    private class Attached(val camera: Camera, val remote: CameraRemote)

    private enum class Via { Bluetooth, Wifi }

    private val _state = MutableStateFlow(RemoteUiState(link = link.state.value))
    val state: StateFlow<RemoteUiState> = _state.asStateFlow()

    private val _events = Channel<RemoteEvent>(Channel.BUFFERED)
    val events: Flow<RemoteEvent> = _events.receiveAsFlow()

    private val attached = MutableStateFlow<Attached?>(null)
    private val attaching = Mutex()

    /** True between [onResume] and [onStop]. */
    private var started = false
    private var session: Job? = null

    /** A lost connection is brought back once without asking, and again after it has held for a while. */
    private var secondChance = false
    private var liveSince: TimeMark? = null

    /** A camera that failed without reporting a disconnect. Never use it again. */
    private var brokenCamera: Camera? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val frames: Flow<LiveFrame> = attached.flatMapLatest { current ->
        val opened = timeSource.markNow()
        var first = true
        current?.remote?.liveView?.onEach {
            if (first) timing("remote: first frame ${opened.elapsedNow().inWholeMilliseconds} ms after opening")
            first = false
        }?.catch { cause ->
            if (cause !is CameraException) throw cause
            if (!isStale(current)) connectionBroke(current)
        } ?: emptyFlow()
    }

    val press = ShutterPress(
        scope = scope,
        onHalfPress = ::halfPress,
        onShoot = ::shoot,
        onRelease = ::releaseHalfPress,
    )

    init {
        scope.launch {
            link.state.collect { linkState ->
                _state.update {
                    it.copy(
                        link = linkState,
                        batteryPercent = (linkState as? LinkState.Bluetooth)?.batteryPercent ?: it.batteryPercent,
                    )
                }
            }
        }
    }

    // -- Lifecycle -------------------------------------------------------------------------------

    /**
     * The screen is in front. Safe to call repeatedly: a system dialog, such as the one for
     * joining the camera's Wi-Fi, pauses and resumes the screen in the middle of connecting.
     */
    fun onResume(permitted: Boolean) {
        val takenAway = attached.value?.camera?.mode?.value.let { it == CameraMode.Gallery || it == CameraMode.Idle }
        // Allowed without leaving the screen, as with the system's settings next to the app.
        val unblocked = permitted && _state.value.phase is Phase.Blocked
        if (started && !takenAway && !unblocked) return
        started = true
        if (permitted) connect() else endSession(Phase.Blocked(BlockReason.MissingPermission))
    }

    /** The viewer is about to open, or this screen to close, and the library takes the camera: stop fighting for it. */
    fun onOpeningViewer() {
        started = false
    }

    /** The screen is gone or covered. The Wi-Fi link stays up for the library to use. */
    fun onStop() {
        press.cancel()
        started = false
        endSession(Phase.Connecting)
    }

    /** Reconnect, or resume live view after something else took the camera. */
    fun connect() {
        secondChance = true
        begin()
    }

    /** The user has had enough of waiting. Also ends an attempt that was started elsewhere. */
    fun cancelConnecting() {
        onStop()
        commandScope.launch { link.closeWifi() }
    }

    private fun begin(reconnecting: Boolean = false) {
        endSession(Phase.Connecting, reconnecting)
        session = scope.launch { runSession() }
    }

    /** Live view worked and then stopped. */
    private fun lost() {
        val held = liveSince?.elapsedNow() ?: Duration.ZERO
        if (held >= STABLE_AFTER) secondChance = true
        timing("remote: lost after ${held.inWholeMilliseconds} ms, ${if (secondChance) "reconnecting" else "giving up"}")
        if (!secondChance) return endSession(Phase.Lost)
        secondChance = false
        begin(reconnecting = true)
    }

    private suspend fun runSession() {
        var camera: Camera? = null
        try {
            // With the camera out of reach this returns, and the search goes on for as long as it takes.
            if (!link.state.value.reachable) {
                link.search()
                link.recoverWifi(mayAsk = true)
            }
            link.state.first { it.reachable }
            // One that says it has disconnected needs no help: the link replaces it.
            (link.state.value as? LinkState.Wifi)?.camera?.let {
                if (it === brokenCamera && it.disconnected.value == null) link.closeWifi()
            }
            camera = link.openWifi()
            if (!camera.info.supportsRemote) return endSession(Phase.Unsupported)
            serve(camera)
            lost()
        } catch (e: LinkException) {
            // A cancelled attempt may fail late; it must not end the session that replaced it.
            currentCoroutineContext().ensureActive()
            endSession(Phase.Failed(e.error))
        } catch (_: CameraException) {
            currentCoroutineContext().ensureActive()
            brokenCamera = camera
            lost()
        }
    }

    private val LinkState.reachable
        get() = this is LinkState.Bluetooth || this is LinkState.WifiStarting || this is LinkState.Wifi

    /** Runs live view until the camera disconnects. */
    private suspend fun serve(camera: Camera) = coroutineScope {
        val work = launch {
            attach(camera, stale = null)
            launch {
                camera.mode.collectLatest { mode ->
                    if (mode == CameraMode.Gallery || mode == CameraMode.Idle) {
                        // Opening the viewer does this too, moments before this screen stops.
                        delay(1.seconds)
                        if (started) endSession(Phase.Paused)
                    }
                }
            }
            attached.collectLatest { current -> current?.let { mirror(it.remote) } }
        }
        camera.disconnected.first { it != null }
        work.cancel()
    }

    private suspend fun mirror(remote: CameraRemote): Unit = coroutineScope {
        launch {
            remote.settings.collect {
                // Until it has listed any, the last known ones will do.
                if (it.isEmpty()) return@collect
                cameraSettings = it
                publishSettings()
            }
        }
        launch { remote.status.collect(::onStatus) }
    }

    private suspend fun attach(camera: Camera, stale: Attached?): Attached = attaching.withLock {
        attached.value?.let { if (it !== stale && it.camera === camera) return it }
        val fresh = Attached(camera, openRemote(camera))
        if (started && session?.isActive == true) {
            attached.value = fresh
            liveSince = timeSource.markNow()
            _state.update { it.copy(phase = Phase.Live, reconnecting = false) }
        }
        fresh
    }

    /** One refusal does not mean the connection is bad. */
    private suspend fun openRemote(camera: Camera): CameraRemote = try {
        camera.openRemote()
    } catch (e: CameraException) {
        if (!e.leavesSessionUsable || camera.disconnected.value != null) throw e
        delay(REOPEN_PAUSE)
        camera.openRemote()
    }

    private fun endSession(phase: Phase, reconnecting: Boolean = false) {
        attached.value = null
        liveSince = null
        pending.clear()
        queued = false
        countDown(null)
        _state.update {
            it.copy(phase = phase, reconnecting = reconnecting, status = RemoteStatus(), focusPoint = null, openDial = null)
        }
        session?.cancel()
        session = null
    }

    private fun connectionBroke(current: Attached) {
        if (attached.value !== current) return
        brokenCamera = current.camera
        lost()
    }

    /** True when the remote stopped working only because the camera changed mode behind it. */
    private fun isStale(current: Attached): Boolean {
        val mode = current.camera.mode.value
        val replaced = attached.value.let { it != null && it !== current }
        return started && (replaced || mode == CameraMode.Gallery || mode == CameraMode.Idle)
    }

    /** Runs [block], opening remote mode again first if the camera has left it. */
    private suspend fun <T> onRemote(block: suspend (CameraRemote) -> T): T {
        val current = attached.value ?: throw CameraException.Io("Remote mode is not open")
        return try {
            block(current.remote)
        } catch (e: CameraException) {
            if (!isStale(current)) {
                if (!e.leavesSessionUsable) connectionBroke(current)
                throw e
            }
            block(attach(current.camera, stale = current).remote)
        }
    }

    // -- Status ----------------------------------------------------------------------------------

    private fun onStatus(status: RemoteStatus) {
        val before = _state.value
        status.orientation?.let(::hold)
        _state.update {
            it.copy(
                status = status,
                batteryPercent = status.batteryPercent ?: it.batteryPercent,
                recordingSince = if (status.recordingMovie) it.recordingSince ?: timeSource.markNow() else null,
                mode = if (status.recordingMovie) ShootingMode.Video else it.mode,
            )
        }
        if (status.selfTimer != before.status.selfTimer) {
            // The camera and we get to the end at about the same time, and either may be first.
            if (status.selfTimer == null && status.busy && counting?.isActive == true) timerRanOut()
            countDown(status.selfTimer)
        }
        // While a photo is being taken the shutter haptic has already said enough.
        if (status.focus != before.status.focus && !before.capturing) {
            if (status.focus == FocusState.Locked) emit(RemoteEvent.FocusLocked)
            if (status.focus == FocusState.Failed) emit(RemoteEvent.FocusFailed)
        }
    }

    private fun emit(event: RemoteEvent) {
        _events.trySend(event)
    }

    /** How to show the live view, whatever the camera says about it. */
    fun showTurned(turn: LiveViewTurn) = _state.update { it.copy(turn = turn) }

    /** How the camera was held last time, until it is known how it is held now. */
    fun startFrom(orientation: CameraOrientation) = _state.update { it.copy(held = it.held ?: orientation) }

    private fun hold(orientation: CameraOrientation) {
        if (_state.value.held == orientation) return
        _state.update { it.copy(held = orientation) }
        onHeld(orientation)
    }

    /** Learned from a photo, so late by one. A camera that says it all the time knows better. */
    private fun holdAsIn(shot: RemoteUiState, orientation: CameraOrientation?) {
        if (orientation == null || shot.shots < newestHeld || _state.value.status.orientation != null) return
        newestHeld = shot.shots
        hold(orientation)
    }

    /** Photos may tell in another order than they were taken. */
    private var newestHeld = 0

    // -- Settings --------------------------------------------------------------------------------

    /** Fills the screen with what the camera said last time, until it speaks for itself. */
    fun startFrom(settings: Map<SettingId, RemoteSetting>) =
        _state.update { if (it.settings.isEmpty()) it.copy(settings = settings) else it }

    private var cameraSettings: Map<SettingId, RemoteSetting> = emptyMap()

    /** Values on their way to the camera. Only the newest per setting matters. */
    private val pending = mutableMapOf<SettingId, SettingOption>()
    private val senders = mutableMapOf<SettingId, Job>()

    private fun publishSettings() {
        val shown = if (pending.isEmpty()) cameraSettings else cameraSettings.mapValues { (id, setting) ->
            pending[id]?.let { setting.copy(current = it) } ?: setting
        }
        _state.update { state ->
            state.copy(
                settings = shown,
                // A physical dial may have just taken the open setting over.
                openDial = state.openDial?.takeIf { shown[it]?.options?.isNotEmpty() == true },
            )
        }
    }

    /** Opens the dial for [id], or closes it if it is already open. */
    fun toggleDial(id: SettingId) = _state.update { state ->
        val changeable = state.live && state.settings[id]?.options?.isNotEmpty() == true
        state.copy(openDial = if (changeable && id != state.openDial) id else null)
    }

    fun set(id: SettingId, option: SettingOption) {
        // Until the camera has listed its settings, those on the screen are from last time.
        if (!_state.value.live || cameraSettings.isEmpty()) return
        pending[id] = option
        publishSettings()
        if (senders[id]?.isActive == true) return
        senders[id] = scope.launch {
            while (true) {
                val target = pending[id] ?: break
                val refused = !send(id, target)
                if (pending[id] === target) {
                    pending.remove(id)
                    publishSettings()
                    if (refused && _state.value.live) emit(RemoteEvent.SettingRefused(id, target.label))
                }
            }
        }
    }

    /** Returns false if the camera refused. */
    private suspend fun send(id: SettingId, option: SettingOption): Boolean = try {
        onRemote { remote ->
            val asked = timeSource.markNow()
            remote.set(id, option)
            timing("setting $id: taken after ${asked.elapsedNow().inWholeMilliseconds} ms")
            // Keep showing the new value until the camera's own report of it arrives.
            withTimeoutOrNull(1.seconds) {
                remote.settings.first { it[id]?.current?.raw == option.raw || pending[id] !== option }
            }
        }
        true
    } catch (_: CameraException) {
        false
    }

    // -- Focus -----------------------------------------------------------------------------------

    private var focusRequest: FocusPoint? = null
    private var focusWorker: Job? = null
    private var focusCount = 0

    /** Focuses at a point of the frame, 0..1. The newest tap wins if the camera is still busy. */
    fun focusAt(x: Float, y: Float) {
        if (!_state.value.live || _state.value.capturing) return
        val point = FocusPoint(x, y, FocusState.Focusing, ++focusCount)
        focusRequest = point
        _state.update { it.copy(focusPoint = point) }
        if (focusWorker?.isActive == true) return
        focusWorker = scope.launch {
            while (true) {
                val request = focusRequest ?: break
                val result = focus(request)
                showFocus(request.copy(state = result))
                // Shows the result for a moment, or until the next tap.
                withTimeoutOrNull(FOCUS_RESULT_SHOWN) { _state.first { it.focusPoint?.id != request.id } }
                if (focusRequest === request) {
                    focusRequest = null
                    _state.update { if (it.focusPoint?.id == request.id) it.copy(focusPoint = null) else it }
                }
            }
        }
    }

    private suspend fun focus(request: FocusPoint): FocusState = try {
        onRemote { remote ->
            remote.focusAt(request.x, request.y)
            withTimeoutOrNull(3.seconds) { remote.status.first { it.focus != FocusState.Focusing } }?.focus
                ?: FocusState.Failed
        }
    } catch (_: CameraException) {
        FocusState.Failed
    }

    private fun showFocus(point: FocusPoint) = _state.update {
        if (it.focusPoint?.id == point.id) it.copy(focusPoint = point) else it
    }

    // -- Shutter ---------------------------------------------------------------------------------

    /** Keeps half-press, shot and release in the order the finger made them. */
    private val shutter = Mutex()

    /** The link that holds the current half-press; the shot must go the same way. */
    private var held: Via? = null

    /** The remote behind a Wi-Fi [held], still needed for the release after the screen has gone. */
    private var heldRemote: CameraRemote? = null

    /** Returns true if the press was accepted and [press] now expects an up or cancel. */
    fun pressShutter(): Boolean {
        val state = _state.value
        // While a photo is being taken there is nothing to focus for.
        return (state.canShoot || state.canQueue) &&
            press.down(canHalfPress = state.mode == ShootingMode.Photo && !state.capturing)
    }

    /** A press that came while a photo was being taken. More than one would go on after the finger has stopped. */
    private var queued = false

    fun setMode(mode: ShootingMode) {
        // A press ends in the mode it began in, or its half-press would never be let go.
        if (press.phase != ShutterPress.Phase.Idle) return
        if (!_state.value.recording && !_state.value.busy) _state.update { it.copy(mode = mode) }
    }

    private fun route(): Via = if (attached.value != null) Via.Wifi else Via.Bluetooth

    private fun halfPress() {
        commandScope.launch {
            shutter.withLock {
                val via = route()
                held = via
                try {
                    when (via) {
                        Via.Wifi -> onRemote {
                            heldRemote = it
                            it.halfPress()
                        }
                        Via.Bluetooth -> link.bluetoothShutter(ShutterAction.HalfPress)
                    }
                } catch (_: CameraException) {
                    held = null
                } catch (_: LinkException) {
                    held = null
                }
            }
        }
    }

    private fun releaseHalfPress() {
        commandScope.launch {
            shutter.withLock {
                val via = held ?: return@withLock
                held = null
                try {
                    when (via) {
                        Via.Wifi -> heldRemote?.releaseHalfPress()
                        Via.Bluetooth -> link.bluetoothShutter(ShutterAction.Release)
                    }
                } catch (_: CameraException) {
                    // The camera has let go already: it left remote mode or the link is gone.
                } catch (_: LinkException) {
                }
            }
        }
    }

    private fun shoot() {
        if (_state.value.mode == ShootingMode.Video) return toggleMovie()
        if (_state.value.canQueue) {
            queued = true
            return emit(RemoteEvent.ShutterFired)
        }
        if (_state.value.capturing) return releaseHalfPress()
        emit(RemoteEvent.ShutterFired)
        takePhoto()
    }

    private fun takePhoto() {
        val pressed = timeSource.markNow()
        exposureDue = true
        val shot = _state.updateAndGet { it.copy(capturing = true, shots = it.shots + 1) }
        // With the self-timer the photo is taken later, and only the camera knows when.
        if (!shot.hasSelfTimer) showExposure()
        commandScope.launch {
            shutter.withLock {
                val via = held ?: route()
                try {
                    when (via) {
                        Via.Wifi -> captureOverWifi(shot, pressed)
                        Via.Bluetooth -> captureOverBluetooth()
                    }
                } catch (_: CameraException) {
                    if (_state.value.live) emit(RemoteEvent.CaptureFailed)
                } catch (_: LinkException) {
                    emit(RemoteEvent.BluetoothShutterFailed)
                } finally {
                    held = null
                    exposureDue = false
                    _state.update { it.copy(capturing = false) }
                    timing("capture: ready again ${pressed.elapsedNow().inWholeMilliseconds} ms after the press, over $via")
                }
            }
            if (queued) {
                queued = false
                if (_state.value.live && _state.value.mode == ShootingMode.Photo) takePhoto()
            }
        }
    }

    // -- Self-timer ------------------------------------------------------------------------------

    /** The photo being taken has not been shown to be. */
    private var exposureDue = false

    private fun showExposure() {
        if (!exposureDue) return
        exposureDue = false
        _state.update { it.copy(exposures = it.exposures + 1) }
    }

    private var counting: Job? = null

    /** Counts along with the camera, which has just begun to wait for [timer]; null if it no longer waits. */
    private fun countDown(timer: Duration?) {
        counting?.cancel()
        counting = null
        _state.update { it.copy(countdown = null) }
        if (timer == null) return
        val started = timeSource.markNow()
        counting = scope.launch {
            for (left in timer.inWholeSeconds.toInt() downTo 1) {
                _state.update { it.copy(countdown = left) }
                // The press itself could be felt already.
                if (left.seconds < timer) emit(RemoteEvent.TimerTick)
                delay(timer - (left - 1).seconds - started.elapsedNow())
            }
            _state.update { it.copy(countdown = null) }
            timerRanOut()
        }
    }

    private fun timerRanOut() {
        showExposure()
        emit(RemoteEvent.ShutterFired)
    }

    private suspend fun captureOverWifi(shot: RemoteUiState, pressed: TimeMark) {
        timing("capture: asked for ${pressed.elapsedNow().inWholeMilliseconds} ms after the press")
        val (remote, taken) = onRemote { it to it.capture() }
        showExposure()
        // The next photo does not wait for any of this.
        commandScope.launch {
            val preview = unlessRefused { remote.lastCapturePreview() }
            val exif = preview?.let(::exifOrientation)
            val told = cameraOrientation(exif)
            // By hand the live view is turned for a camera that does not put it in its photos.
            val orientation = told?.takeIf { shot.turn == LiveViewTurn.Auto } ?: shot.orientation
            holdAsIn(shot, told)
            if (preview != null) {
                timing("capture: preview ${pressed.elapsedNow().inWholeMilliseconds} ms after the press")
                showShot(shot, LastShot(taken.handle, preview, orientation))
            }
            if (taken.handle == null || preview == null) {
                val handle = taken.handle ?: unlessRefused { remote.lastCaptureHandle() }
                showShot(shot, LastShot(handle, preview, orientation))
            }
            if (exif == null && _state.value.status.orientation == null) {
                holdAsIn(shot, unlessRefused { remote.lastCaptureOrientation() })
            }
        }
    }

    private suspend fun <T> unlessRefused(block: suspend () -> T?): T? = try {
        block()
    } catch (_: CameraException) {
        null
    }

    /** Until then the button goes on showing, and opening, the shot before. */
    private fun showShot(taken: RemoteUiState, details: LastShot) {
        if (taken.shots < newestShown) return
        newestShown = taken.shots
        _state.update { it.copy(lastShot = details) }
    }

    /** Details of an earlier photo may arrive after those of a later one. */
    private var newestShown = 0

    private suspend fun captureOverBluetooth() {
        try {
            link.bluetoothShutter(ShutterAction.FullPress)
        } finally {
            withContext(NonCancellable) { link.bluetoothShutter(ShutterAction.Release) }
        }
        // Bluetooth does not say when the camera is done. Keep the button from machine-gunning.
        delay(300.milliseconds)
    }

    fun toggleMovie() {
        val state = _state.value
        if (!state.live || state.busy) return
        _state.update { it.copy(switchingMovie = true) }
        emit(RemoteEvent.ShutterFired)
        commandScope.launch {
            try {
                onRemote { if (state.recording) it.stopMovie() else it.startMovie() }
            } catch (_: CameraException.Unsupported) {
                emit(RemoteEvent.MovieUnsupported)
            } catch (_: CameraException) {
                if (_state.value.live) emit(RemoteEvent.MovieFailed)
            } finally {
                _state.update { it.copy(switchingMovie = false) }
            }
        }
    }

    private companion object {
        val FOCUS_RESULT_SHOWN = 1200.milliseconds
        val REOPEN_PAUSE = 300.milliseconds
        val STABLE_AFTER = 15.seconds

        val CameraException.leavesSessionUsable: Boolean
            get() = this is CameraException.Rejected || this is CameraException.Unsupported
    }
}
