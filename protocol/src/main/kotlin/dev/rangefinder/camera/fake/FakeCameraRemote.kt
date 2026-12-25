package dev.rangefinder.camera.fake

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.CameraRemote
import dev.rangefinder.camera.CaptureResult
import dev.rangefinder.camera.FocusState
import dev.rangefinder.camera.LiveFrame
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.RemoteStatus
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption
import dev.rangefinder.camera.withOrientation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlin.math.log2
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeMark

class FakeCameraRemote internal constructor(
    private val camera: FakeCamera,
    private val focusFailureRate: Float,
    private val turnEvery: Duration? = null,
    private val reportsTurns: Boolean = true,
    private val view: FakeLiveView = FakeLiveView(),
) : CameraRemote {
    private val _settings = MutableStateFlow(X100VSettings.initial)
    override val settings: StateFlow<Map<SettingId, RemoteSetting>> = _settings.asStateFlow()

    private val _status = MutableStateFlow(RemoteStatus(batteryPercent = 78, shotsRemaining = 412, orientation = CameraOrientation.Landscape.takeIf { reportsTurns }))
    override val status: StateFlow<RemoteStatus> = _status.asStateFlow()

    private val sceneStart = camera.timeSource.markNow()
    private var halfPressHeld = false
    private var lastCapture: MediaHandle? = null

    @Volatile
    private var taken: TimeMark? = null

    @Volatile
    private var held = CameraOrientation.Landscape

    /** Runs beside the command connection, as on the real camera, so commands never stall it. */
    override val liveView: Flow<LiveFrame> = flow {
        while (true) {
            camera.mode.first { it == CameraMode.Remote }
            taken?.let { it.delayUntil(view.pauseAfterPhoto) }
            val started = camera.timeSource.markNow()
            turnEvery?.let {
                val turns = (sceneStart.elapsedNow() / it).toInt()
                turn(TURNS[turns % TURNS.size])
            }
            emit(LiveFrame(nextFrame(), System.nanoTime()))
            started.delayUntil(view.every)
        }
    }.conflate().shareIn(
        camera.scope,
        SharingStarted.WhileSubscribed(),
        // No replay: a returning collector must not be shown a stale frame.
        replay = 0,
    )

    private val looped = ArrayList<ByteArray>()
    private var loopedAs: Any? = null
    private var framesSent = 0

    /** From the loop if there is one, so that drawing the scene does not limit the frame rate. */
    private fun nextFrame(): ByteArray {
        if (view.loop == 0) return liveFrame()
        val look = grade(_settings.value) to held
        if (look != loopedAs) looped.clear()
        loopedAs = look
        if (looped.size < view.loop) return liveFrame().also(looped::add)
        return looped[framesSent++ % looped.size]
    }

    /** The frame as the sensor sees it, on its side when the camera is. */
    private fun liveFrame(): ByteArray =
        camera.render(currentScene(), view.width, view.height, grain = 5, quality = 70, held.exif)

    /** Simulates the photographer turning the whole camera. Photos always tell; the status may not. */
    fun turn(orientation: CameraOrientation) {
        held = orientation
        if (reportsTurns) _status.update { it.copy(orientation = orientation) }
    }

    override suspend fun set(id: SettingId, option: SettingOption) = camera.transaction(CameraMode.Remote) {
        delay(60.milliseconds)
        val options = _settings.value[id]?.options.orEmpty()
        if (options.isEmpty()) throw CameraException.Rejected(PtpCode.ACCESS_DENIED, "$id is read-only")
        if (option !in options) {
            throw CameraException.Rejected(PtpCode.INVALID_DEVICE_PROP_VALUE, "$id does not accept ${option.label}")
        }
        update(id, option)
    }

    /** Simulates the photographer turning a physical dial, which also works for read-only settings. */
    fun turnDial(id: SettingId, option: SettingOption) = update(id, option)

    override suspend fun focusAt(x: Float, y: Float) = camera.transaction(CameraMode.Remote) {
        require(x in 0f..1f && y in 0f..1f) { "Focus point ($x, $y) is outside the frame" }
        focus()
        Unit
    }

    override suspend fun halfPress(): Boolean = camera.transaction(CameraMode.Remote) {
        focus().also { halfPressHeld = it }
    }

    override suspend fun releaseHalfPress() = camera.transaction(CameraMode.Remote) { releaseFocus() }

    override suspend fun capture(): CaptureResult = camera.transaction(CameraMode.Remote) {
        rejectWhileRecording()
        _status.update { it.copy(busy = true) }
        try {
            val timer = (_settings.value[SettingId.SelfTimer]?.current?.raw ?: 0L).seconds
            if (timer.isPositive()) {
                _status.update { it.copy(selfTimer = timer) }
                delay(timer)
                _status.update { it.copy(selfTimer = null) }
            }
            if (!halfPressHeld) focus()
            delay(350.milliseconds)
            val handle = camera.card.addCapture(MediaKind.Jpeg, currentScene(), held.exif)
            lastCapture = handle
            taken = camera.timeSource.markNow()
            _status.update { it.copy(shotsRemaining = it.shotsRemaining?.minus(1)?.coerceAtLeast(0)) }
            CaptureResult(handle)
        } finally {
            _status.update { it.copy(busy = false, selfTimer = null) }
            releaseFocus()
        }
    }

    override suspend fun startMovie() = camera.transaction(CameraMode.Remote) {
        rejectWhileRecording()
        delay(300.milliseconds)
        _status.update { it.copy(recordingMovie = true) }
    }

    override suspend fun stopMovie() = camera.transaction(CameraMode.Remote) {
        if (_status.value.recordingMovie) {
            delay(400.milliseconds)
            finishMovie()
        }
    }

    override suspend fun lastCapturePreview(): ByteArray? = camera.transaction(CameraMode.Remote) {
        lastCapture?.let { handle ->
            val started = camera.timeSource.markNow()
            val file = camera.card.file(handle)
            val plain = camera.render(file.scene, 1600, 1067, grain = 4, quality = 85, file.orientation)
            val jpeg = withOrientation(plain, file.orientation)
            started.delayUntil(350.milliseconds)
            jpeg
        }
    }

    override suspend fun lastCaptureHandle(): MediaHandle? = lastCapture

    /** Called with the connection held, just before the camera changes mode. */
    internal fun onModeChange() {
        releaseFocus()
        if (_status.value.recordingMovie) finishMovie()
    }

    private suspend fun focus(): Boolean {
        halfPressHeld = false
        _status.update { it.copy(focus = FocusState.Focusing) }
        try {
            delay(250.milliseconds)
        } catch (e: CancellationException) {
            releaseFocus()
            throw e
        }
        val locked = Random.nextFloat() >= focusFailureRate
        _status.update { it.copy(focus = if (locked) FocusState.Locked else FocusState.Failed) }
        return locked
    }

    private fun releaseFocus() {
        halfPressHeld = false
        _status.update { it.copy(focus = FocusState.Idle) }
    }

    private fun finishMovie() {
        camera.card.addCapture(MediaKind.Movie, currentScene())
        _status.update { it.copy(recordingMovie = false) }
    }

    private fun rejectWhileRecording() {
        if (_status.value.recordingMovie) {
            throw CameraException.Rejected(PtpCode.DEVICE_BUSY, "Recording a movie")
        }
    }

    private fun update(id: SettingId, option: SettingOption) = _settings.update { all ->
        all + (id to all.getValue(id).copy(current = option))
    }

    private fun currentScene() = Scene(
        seed = LIVE_SEED,
        phase = sceneStart.elapsedNow().toDouble(DurationUnit.SECONDS).toFloat(),
        grade = grade(_settings.value),
    )

    private companion object {
        val TURNS = listOf(CameraOrientation.Landscape, CameraOrientation.TurnedLeft, CameraOrientation.TurnedRight)

        val CameraOrientation.exif
            get() = when (this) {
                CameraOrientation.Landscape -> 1
                CameraOrientation.TurnedRight -> 6
                CameraOrientation.TurnedLeft -> 8
            }
        const val LIVE_SEED = 7
    }
}

/**
 * What the demo camera sends as live view.
 *
 * @param loop draws only this many frames and then repeats them, to send at a rate that drawing new
 * ones would not allow. 0 draws every frame.
 * @param pauseAfterPhoto how long no frames come after a photo, while the camera saves it.
 */
data class FakeLiveView(
    val every: Duration = 50.milliseconds,
    val width: Int = 640,
    val height: Int = 426,
    val loop: Int = 0,
    val pauseAfterPhoto: Duration = Duration.ZERO,
) {
    companion object {
        /**
         * More than an X100V is likely to send: 30 frames a second in XGA, the largest live view that
         * libgphoto2 lists for Fujifilm bodies.
         */
        val Fast = FakeLiveView(every = 33.milliseconds, width = 1024, height = 683, loop = 24)
    }
}

/** How the current settings change the picture. Suggestive, not a sensor simulation. */
internal fun grade(settings: Map<SettingId, RemoteSetting>): Grade {
    fun current(id: SettingId) = settings[id]?.current
    var stops = (current(SettingId.ExposureCompensation)?.raw ?: 0L) / 3f * 0.5f
    val iso = current(SettingId.Iso)?.raw ?: X100VSettings.AUTO_ISO
    if (iso != X100VSettings.AUTO_ISO) {
        // With a fixed ISO nothing compensates, so ISO and shutter speed shift the exposure.
        val shutterMicros = current(SettingId.ShutterSpeed)?.raw ?: 4_000L
        stops += (log2(iso / 400f) + log2(shutterMicros / 4_000f)) * 0.15f
    }
    val film = current(SettingId.FilmSimulation)?.label.orEmpty()
    val monochrome = film.startsWith("Acros") || film.startsWith("Monochrome") || film == "Sepia"
    val saturation = when {
        monochrome -> 0f
        film.startsWith("Velvia") -> 1.4f
        film.startsWith("Classic") || film.startsWith("Eterna") -> 0.65f
        film.startsWith("Pro Neg") -> 0.8f
        else -> 1f
    }
    val balance = when (current(SettingId.WhiteBalance)?.label) {
        "Shade" -> 0.07f
        "Daylight" -> 0.03f
        "Incandescent" -> -0.09f
        "Fluorescent 1", "Fluorescent 2", "Fluorescent 3", "Underwater" -> -0.05f
        else -> 0f
    }
    val warmth = if (film == "Sepia") 0.12f else if (monochrome) 0f else balance
    return Grade(brightness = 2f.pow(stops), saturation = saturation, warmth = warmth)
}
