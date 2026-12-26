package dev.rangefinder.camera.fake

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import dev.rangefinder.camera.CameraInfo
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.MediaHandle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Create through [FakeCameraConnector]. */
class FakeCamera internal constructor(
    internal val card: FakeCard,
    internal val encoder: JpegEncoder,
    private val dispatcher: CoroutineDispatcher,
    internal val timeSource: TimeSource,
    focusFailureRate: Float,
    turnEvery: Duration? = null,
    reportsTurns: Boolean = true,
    liveView: FakeLiveView = FakeLiveView(),
    internal val infoTellsOrientation: Boolean = false,
    internal val originals: FakeOriginals = FakeOriginals(),
    private val pictures: ScenePictures? = null,
) : Camera {
    override val info = CameraInfo(
        name = "X100V",
        model = "X100V",
        supportsRemote = true,
        supportsGallery = true,
    )

    private val _mode = MutableStateFlow(CameraMode.Idle)
    override val mode: StateFlow<CameraMode> = _mode.asStateFlow()

    private val _disconnected = MutableStateFlow<DisconnectReason?>(null)
    override val disconnected: StateFlow<DisconnectReason?> = _disconnected.asStateFlow()

    /** The real camera handles one PTP transaction at a time, and so does this one. */
    private val connection = Mutex()
    internal val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val gallery = FakeCameraGallery(this)
    private val remote = FakeCameraRemote(this, focusFailureRate, turnEvery, reportsTurns, liveView)

    override suspend fun openGallery(): CameraGallery {
        switchTo(CameraMode.Gallery)
        return gallery
    }

    override suspend fun openRemote(): FakeCameraRemote {
        switchTo(CameraMode.Remote)
        return remote
    }

    override suspend fun close() = disconnect(DisconnectReason.ClosedByApp)

    /** Ends the session as if the link had dropped or the camera had been switched off. */
    fun disconnect(reason: DisconnectReason) {
        if (_disconnected.compareAndSet(null, reason)) {
            _mode.value = CameraMode.Closed
            scope.cancel()
        }
    }

    private suspend fun switchTo(target: CameraMode) = exclusively {
        if (mode.value != target) {
            delay(400.milliseconds)
            remote.onModeChange()
            // Do not reopen a session that was closed during the delay.
            _mode.update { if (it == CameraMode.Closed) throw closed() else target }
        }
    }

    /** Runs [block] as one PTP transaction that is only valid in [required] mode. */
    internal suspend fun <T> transaction(required: CameraMode, block: suspend () -> T): T = exclusively {
        if (mode.value != required) {
            throw CameraException.Rejected(PtpCode.OPERATION_NOT_SUPPORTED, "Not in $required mode")
        }
        block()
    }

    private suspend fun <T> exclusively(block: suspend () -> T): T = withContext(dispatcher) {
        connection.withLock {
            ensureOpen()
            block().also { ensureOpen() }
        }
    }

    internal fun ensureOpen() {
        if (disconnected.value != null) throw closed()
    }

    private fun closed() = CameraException.Io("The camera connection is closed")

    /** Files whose info was read over this connection. Reading it again costs nothing. */
    internal val described = HashSet<MediaHandle>()

    /** The file whose info was read last. The camera only sends a thumbnail right after that. */
    internal var lastDescribed: MediaHandle? = null

    /** [width] and [height] are as stored: an [orientation] of 6 or 8 stores the picture on its side. */
    internal fun render(
        scene: Scene,
        width: Int,
        height: Int,
        grain: Int,
        quality: Int,
        orientation: Int = 1,
    ): ByteArray {
        fun upright(width: Int, height: Int) =
            pictures?.pixels(scene.seed, scene.phase, width, height) ?: renderScene(scene, width, height, grain)
        val pixels =
            if (orientation == 1) upright(width, height)
            else layOnSide(upright(height, width), height, width, orientation)
        return encoder.encode(width, height, pixels, quality)
    }
}

/** Waits until [total] has passed since this mark; returns at once if it already has. */
internal suspend fun TimeMark.delayUntil(total: Duration) = delay(total - elapsedNow())
