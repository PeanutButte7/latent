package dev.rangefinder.camera

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.OutputStream
import java.net.Socket
import kotlin.time.Duration

/**
 * Contract between the camera protocol layer and the app.
 *
 * Everything in this file is pure Kotlin/JVM with no Android types, so the
 * protocol can be unit-tested on the desktop against a fake camera server.
 *
 * Threading: every suspend function is main-safe. Implementations serialise
 * PTP transactions internally; callers may call from any coroutine.
 * Errors: all failures surface as [CameraException].
 */

/** Opens TCP sockets to the camera. On Android this binds to the camera's Wi-Fi network. */
fun interface SocketProvider {
    /** Returns an unconnected socket; the protocol layer calls connect() itself. */
    fun createSocket(): Socket
}

data class ConnectParams(
    val host: String = "192.168.0.1",
    /** Name shown on the camera's screen for this phone. */
    val clientName: String,
    /** Stable 16-byte id for this phone; the camera remembers paired clients by it. */
    val clientGuid: ByteArray,
    /** True when Wi-Fi was started by a Bluetooth handover rather than the camera's Wi-Fi menu. */
    val viaBluetoothHandover: Boolean,
)

interface CameraConnector {
    /**
     * Performs the PTP/IP handshake and session setup, and leaves the camera in [CameraMode.Idle]
     * or [CameraMode.Gallery]. [onStatus] reports progress, including
     * [ConnectStatus.WaitingForCameraConfirmation] while the camera shows its OK prompt.
     */
    suspend fun connect(
        sockets: SocketProvider,
        params: ConnectParams,
        onStatus: (ConnectStatus) -> Unit = {},
    ): Camera
}

enum class ConnectStatus { OpeningSocket, Handshake, WaitingForCameraConfirmation, ConfiguringSession, Ready }

enum class CameraMode { Idle, Gallery, Remote, Closed }

data class CameraInfo(
    val name: String,
    val model: String,
    val supportsRemote: Boolean,
    val supportsGallery: Boolean,
)

interface Camera {
    val info: CameraInfo
    val mode: StateFlow<CameraMode>

    /** Completes (with the cause, or null for a clean close) when the link is gone. */
    val disconnected: StateFlow<DisconnectReason?>

    /** Switches the camera into image-browsing mode. Leaves remote mode first if needed. */
    suspend fun openGallery(): CameraGallery

    /** Switches the camera into remote shooting mode. Leaves the gallery first if needed. */
    suspend fun openRemote(): CameraRemote

    /** Politely ends the session and closes all sockets. Idempotent. */
    suspend fun close()
}

sealed interface DisconnectReason {
    data object ClosedByApp : DisconnectReason
    data object ClosedByCamera : DisconnectReason
    data class Failed(val cause: CameraException) : DisconnectReason
}

// ---------------------------------------------------------------------------------------------
// Gallery
// ---------------------------------------------------------------------------------------------

/** Opaque id of one file on the card. Stable for the life of the connection. */
@JvmInline
value class MediaHandle(val value: Int)

enum class MediaKind { Jpeg, Raw, Heif, Movie, Other }

data class MediaInfo(
    val handle: MediaHandle,
    val fileName: String,
    val kind: MediaKind,
    /** Bytes of the original file; null when the camera does not report it in this mode. */
    val sizeBytes: Long?,
    val widthPx: Int?,
    val heightPx: Int?,
    /**
     * Capture time as epoch millis, or null if unknown. The camera reports wall-clock time with
     * no zone, so implementations interpret it in the phone's current zone. Format it for
     * display in the phone's zone.
     */
    val capturedAtMillis: Long?,
    /**
     * EXIF orientation, 1..8, that turns the stored pixels upright, if the camera says so along with
     * the rest. Null if it does not. A camera may also say 1 about every photo without meaning it.
     */
    val orientation: Int? = null,
)

data class TransferProgress(val bytesTransferred: Long, val totalBytes: Long?)

/** What the phone already has of a file whose download was stopped. */
class DownloadedPart(
    val bytes: Long,
    /** Size of the whole file as reported back then; null if the camera did not say. */
    val totalBytes: Long?,
    /** The first bytes of the file, by which it is recognised. */
    val beginning: ByteArray,
)

enum class DownloadEnd {
    Complete,

    /** Because the caller wanted it to. Everything passed to the sink counts. */
    Stopped,

    /** This is not the file that the part came from. Nothing was written; start over without it. */
    Changed,
}

interface CameraGallery {
    /** All handles on the active card, newest first. Cheap: does not fetch per-file info. */
    suspend fun handles(): List<MediaHandle>

    suspend fun info(handle: MediaHandle): MediaInfo

    /** Small embedded JPEG thumbnail (roughly 160x120). Fast; use for dense grids. */
    suspend fun thumbnail(handle: MediaHandle): ByteArray

    /**
     * Screen-quality JPEG (the camera's reduced-size rendition, roughly 2-3 MP).
     * Use for one- and two-column grids and for the viewer before full download.
     * Not available for movies: throws [CameraException.Unsupported].
     */
    suspend fun preview(handle: MediaHandle, onProgress: (TransferProgress) -> Unit = {}): ByteArray

    /**
     * Streams the original file into [sink]. Cancelling the coroutine aborts the transfer and
     * leaves the session usable. Does not close [sink].
     * Throws [CameraException.Unsupported] if the camera refuses originals of this kind over Wi-Fi.
     */
    suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        onProgress: (TransferProgress) -> Unit = {},
    )

    /**
     * Like the other [download], but can be stopped and carried on. Appends to [sink] what comes
     * [after] the part the phone already has, once the camera's file is known to begin the same and to
     * have the same size. [stop] is asked whenever a piece has been written: stopping there loses
     * nothing, while cancelling may lose the piece under way. At least one piece is sent each time.
     *
     * This version, for galleries without the ability, only ever sends whole files.
     */
    suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        after: DownloadedPart?,
        stop: () -> Boolean,
        onProgress: (TransferProgress) -> Unit,
    ): DownloadEnd {
        if (after != null) return DownloadEnd.Changed
        download(handle, sink, onProgress)
        return DownloadEnd.Complete
    }

    /** Emits handles of files that appear on the card while the gallery is open. */
    val added: Flow<MediaHandle>
}

// ---------------------------------------------------------------------------------------------
// Remote shooting
// ---------------------------------------------------------------------------------------------

/** One JPEG live-view frame. */
class LiveFrame(val jpeg: ByteArray, val timestampNanos: Long)

/** Settings the remote screen can show and (when [RemoteSetting.options] is non-empty) change. */
enum class SettingId {
    Iso,
    ShutterSpeed,
    Aperture,
    ExposureCompensation,
    WhiteBalance,
    FilmSimulation,
    FlashMode,
    SelfTimer,
    FocusMode,
    ExposureMode,
    ImageQuality,
    ImageSize,
    DynamicRange,
    DriveMode,
}

/** One selectable value of a setting. [raw] is the camera's own code; [label] is for display. */
data class SettingOption(val raw: Long, val label: String)

data class RemoteSetting(
    val id: SettingId,
    /** Current value; null while unknown. May be absent from [options] (e.g. set by a dial). */
    val current: SettingOption?,
    /**
     * Values the camera will accept right now, in the camera's own order.
     * Empty means read-only at the moment (a physical dial owns it, or the mode forbids it).
     */
    val options: List<SettingOption>,
)

/** How the photographer holds the camera, seen from behind it. */
enum class CameraOrientation(
    /** How far to turn the camera's picture clockwise to show it upright. */
    val degrees: Int,
) {
    Landscape(0),

    /** A quarter turn counter-clockwise: the shutter button is at the top. */
    TurnedLeft(270),

    /** A quarter turn clockwise: the shutter button is at the bottom. */
    TurnedRight(90),
}

enum class FocusState { Idle, Focusing, Locked, Failed }

data class RemoteStatus(
    val batteryPercent: Int? = null,
    val shotsRemaining: Int? = null,
    val focus: FocusState = FocusState.Idle,
    val recordingMovie: Boolean = false,
    val busy: Boolean = false,
    /** Null while the camera has not said, which may be always. [CameraRemote.liveView] frames are never turned to match. */
    val orientation: CameraOrientation? = null,
    /** While the camera counts down to a photo: how long that takes in all, from when this appeared. */
    val selfTimer: Duration? = null,
)

/** Result of a capture: the new file if the camera has already named it; see [CameraRemote.lastCaptureHandle]. */
data class CaptureResult(val handle: MediaHandle?)

interface CameraRemote {
    /** Hot stream of live-view frames; conflated, so slow collectors skip frames. */
    val liveView: Flow<LiveFrame>

    /** Only the settings this camera exposes. Updated as the camera reports changes. */
    val settings: StateFlow<Map<SettingId, RemoteSetting>>

    val status: StateFlow<RemoteStatus>

    /** Throws [CameraException.Rejected] if the camera refuses the value. */
    suspend fun set(id: SettingId, option: SettingOption)

    /**
     * Moves the AF point to a position in the live-view image and focuses there.
     * [x] and [y] are 0..1 from the top-left of the frame as delivered in [liveView].
     */
    suspend fun focusAt(x: Float, y: Float)

    /** Half-press: autofocus and hold. Returns whether focus locked. */
    suspend fun halfPress(): Boolean

    /** Releases a half-press without shooting. */
    suspend fun releaseHalfPress()

    /**
     * Full press. Focuses first unless a half-press is already held. Returns as soon as the photo is
     * taken, so that the next one can be; its preview and file may only be known later.
     */
    suspend fun capture(): CaptureResult

    suspend fun startMovie()
    suspend fun stopMovie()

    /** JPEG preview of the most recent capture, if the camera offers one. */
    suspend fun lastCapturePreview(): ByteArray?

    /** The file of the most recent capture. Waits briefly for the camera to name it; null if it does not. */
    suspend fun lastCaptureHandle(): MediaHandle? = null

    /**
     * How the camera was held for the most recent capture, as its file says; for when the EXIF data of
     * [lastCapturePreview] does not. Null if the camera does not tell.
     */
    suspend fun lastCaptureOrientation(): CameraOrientation? = null
}

// ---------------------------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------------------------

sealed class CameraException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Socket-level failure or timeout; the connection is no longer usable. */
    class Io(message: String, cause: Throwable? = null) : CameraException(message, cause)

    /** The camera refused the connection (declined on camera, or another client holds it). */
    class Refused(message: String) : CameraException(message)

    /** The camera answered a request with a PTP error code; the session is still usable. */
    class Rejected(val responseCode: Int, message: String) : CameraException(message)

    /** This camera or mode cannot do what was asked. */
    class Unsupported(message: String) : CameraException(message)

    /** The camera sent something the protocol layer could not parse. */
    class Protocol(message: String, cause: Throwable? = null) : CameraException(message, cause)
}
