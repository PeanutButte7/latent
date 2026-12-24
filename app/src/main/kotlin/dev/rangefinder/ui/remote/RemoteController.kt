package dev.rangefinder.ui.remote

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.CameraRemote
import dev.rangefinder.camera.FocusState
import dev.rangefinder.camera.LiveFrame
import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.RemoteStatus
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption
import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.ShutterAction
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * State and actions of the remote screen, with no Android or UI types.
 *
 * Call it from one thread; both scopes must dispatch to that thread.
 *
 * @param scope lives as long as the screen's state.
 * @param commandScope outlives the screen, so that a photo being taken or a half-press being
 * released is not cut short when the user leaves.
 */
internal class RemoteController(
    private val link: CameraLink,
    private val scope: CoroutineScope,
    private val commandScope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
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

    /** A camera that failed without reporting a disconnect. Never use it again. */
    private var brokenCamera: Camera? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val frames: Flow<LiveFrame> = attached.flatMapLatest { current ->
        current?.remote?.liveView?.catch { cause ->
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
        if (started && !takenAway) return
        started = true
        if (permitted) connect() else endSession(Phase.Blocked(BlockReason.MissingPermission))
    }

    /** The viewer is about to open and take the camera: stop fighting for it. */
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
        endSession(Phase.Connecting)
        session = scope.launch { runSession() }
    }

    private suspend fun runSession() {
        var camera: Camera? = null
        try {
            link.state.first {
                it is LinkState.Bluetooth || it is LinkState.WifiStarting || it is LinkState.Wifi
            }
            (link.state.value as? LinkState.Wifi)?.camera?.let {
                if (it === brokenCamera || it.disconnected.value != null) link.closeWifi()
            }
            camera = link.openWifi()
            serve(camera)
            endSession(Phase.Lost)
        } catch (e: LinkException) {
            // A cancelled attempt may fail late; it must not end the session that replaced it.
            currentCoroutineContext().ensureActive()
            endSession(Phase.Failed(e.error))
        } catch (_: CameraException) {
            currentCoroutineContext().ensureActive()
            brokenCamera = camera
            endSession(Phase.Lost)
        }
    }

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
                cameraSettings = it
                publishSettings()
            }
        }
        launch { remote.status.collect(::onStatus) }
    }

    private suspend fun attach(camera: Camera, stale: Attached?): Attached = attaching.withLock {
        attached.value?.let { if (it !== stale && it.camera === camera) return it }
        val fresh = Attached(camera, camera.openRemote())
        if (started && session?.isActive == true) {
            attached.value = fresh
            _state.update { it.copy(phase = Phase.Live) }
        }
        fresh
    }

    private fun endSession(phase: Phase) {
        attached.value = null
        pending.clear()
        _state.update {
            it.copy(phase = phase, status = RemoteStatus(), focusPoint = null, openDial = null)
        }
        session?.cancel()
        session = null
    }

    private fun connectionBroke(current: Attached) {
        if (attached.value !== current) return
        brokenCamera = current.camera
        endSession(Phase.Lost)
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
                if (e is CameraException.Io) connectionBroke(current)
                throw e
            }
            block(attach(current.camera, stale = current).remote)
        }
    }

    // -- Status ----------------------------------------------------------------------------------

    private fun onStatus(status: RemoteStatus) {
        val before = _state.value
        _state.update {
            it.copy(
                status = status,
                batteryPercent = status.batteryPercent ?: it.batteryPercent,
                recordingSince = if (status.recordingMovie) it.recordingSince ?: timeSource.markNow() else null,
                mode = if (status.recordingMovie) ShootingMode.Video else it.mode,
            )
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

    // -- Settings --------------------------------------------------------------------------------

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
        val changeable = state.settings[id]?.options?.isNotEmpty() == true
        state.copy(openDial = if (changeable && id != state.openDial) id else null)
    }

    fun closeDial() = _state.update { it.copy(openDial = null) }

    fun set(id: SettingId, option: SettingOption) {
        if (!_state.value.live) return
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
            remote.set(id, option)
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
    fun pressShutter(): Boolean =
        _state.value.canShoot && press.down(canHalfPress = _state.value.mode == ShootingMode.Photo)

    fun setMode(mode: ShootingMode) {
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
        if (_state.value.capturing) return releaseHalfPress()
        _state.update { it.copy(capturing = true) }
        emit(RemoteEvent.ShutterFired)
        commandScope.launch {
            shutter.withLock {
                val via = held ?: route()
                try {
                    when (via) {
                        Via.Wifi -> captureOverWifi()
                        Via.Bluetooth -> captureOverBluetooth()
                    }
                } catch (_: CameraException) {
                    if (_state.value.live) emit(RemoteEvent.CaptureFailed)
                } catch (_: LinkException) {
                    emit(RemoteEvent.BluetoothShutterFailed)
                } finally {
                    held = null
                    _state.update { it.copy(capturing = false) }
                }
            }
        }
    }

    private suspend fun captureOverWifi() {
        val handle = onRemote { it.capture() }.handle
        commandScope.launch {
            val preview = try {
                attached.value?.remote?.lastCapturePreview()
            } catch (_: CameraException) {
                null
            }
            _state.update { it.copy(lastShot = LastShot(handle, preview)) }
        }
    }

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
    }
}
