package dev.rangefinder.ui.remote

import dev.rangefinder.camera.FocusState
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.RemoteStatus
import dev.rangefinder.camera.SettingId
import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import kotlin.time.TimeMark

/** Where the screen is on its way to live view. */
internal sealed interface Phase {
    /** Bringing the link up; [RemoteUiState.link] says which step it is on. */
    data object Connecting : Phase

    data object Live : Phase

    /** Something else in the app, such as an import, switched the camera out of remote mode. */
    data object Paused : Phase

    /** The Wi-Fi link was up and died. */
    data object Lost : Phase

    data class Failed(val error: LinkError) : Phase

    data class Blocked(val reason: BlockReason) : Phase
}

internal enum class ShootingMode { Photo, Video }

/** A tapped focus point, 0..1 within the frame. [id] tells two taps on one spot apart. */
internal data class FocusPoint(val x: Float, val y: Float, val state: FocusState, val id: Int)

/** [preview] is a JPEG, or null if the camera offered none. */
internal class LastShot(val handle: MediaHandle?, val preview: ByteArray?)

internal data class RemoteUiState(
    val link: LinkState,
    val phase: Phase = Phase.Connecting,
    /** What the camera reports, except that a value being sent to it already shows as current. */
    val settings: Map<SettingId, RemoteSetting> = emptyMap(),
    val status: RemoteStatus = RemoteStatus(),
    val batteryPercent: Int? = null,
    val openDial: SettingId? = null,
    val mode: ShootingMode = ShootingMode.Photo,
    /** From the moment the shutter fires until the camera is ready again. */
    val capturing: Boolean = false,
    /** A start or stop of the recording is on its way to the camera. */
    val switchingMovie: Boolean = false,
    val recordingSince: TimeMark? = null,
    val focusPoint: FocusPoint? = null,
    val lastShot: LastShot? = null,
) {
    val live: Boolean get() = phase == Phase.Live
    val recording: Boolean get() = live && status.recordingMovie
    val busy: Boolean get() = capturing || switchingMovie || (live && status.busy && !status.recordingMovie)

    /** No live view, but the shutter works over Bluetooth. */
    val blind: Boolean
        get() = !live && (link is LinkState.Bluetooth || link is LinkState.WifiStarting || link is LinkState.Wifi)

    val canShoot: Boolean
        get() = !busy && if (mode == ShootingMode.Photo) live || blind else live
}

/** Things that happen once: haptics and short messages. */
internal sealed interface RemoteEvent {
    data object ShutterFired : RemoteEvent
    data object FocusLocked : RemoteEvent
    data object FocusFailed : RemoteEvent
    data class SettingRefused(val id: SettingId, val label: String) : RemoteEvent
    data object CaptureFailed : RemoteEvent
    data object BluetoothShutterFailed : RemoteEvent
    data object MovieFailed : RemoteEvent
    data object MovieUnsupported : RemoteEvent
}
