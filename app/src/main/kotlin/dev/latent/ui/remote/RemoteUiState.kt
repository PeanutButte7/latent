package dev.latent.ui.remote

import dev.latent.camera.CameraOrientation
import dev.latent.camera.FocusState
import dev.latent.camera.MediaHandle
import dev.latent.camera.RemoteSetting
import dev.latent.camera.RemoteStatus
import dev.latent.camera.SettingId
import dev.latent.link.BlockReason
import dev.latent.link.LinkError
import dev.latent.link.LinkState
import dev.latent.settings.LiveViewTurn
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

    /** The camera has no remote control, or none over this kind of connection. */
    data object Unsupported : Phase

    data class Failed(val error: LinkError) : Phase

    data class Blocked(val reason: BlockReason) : Phase
}

internal enum class ShootingMode { Photo, Video }

/** A tapped focus point, 0..1 within the frame. [id] tells two taps on one spot apart. */
internal data class FocusPoint(val x: Float, val y: Float, val state: FocusState, val id: Int)

/**
 * [preview] is a JPEG, or null if the camera offered none. [handle] may follow later than the preview.
 * [orientation] is how the camera was held, or else how the live view was shown, when it was taken.
 */
internal class LastShot(val handle: MediaHandle?, val preview: ByteArray?, val orientation: CameraOrientation)

internal data class RemoteUiState(
    val link: LinkState,
    val phase: Phase = Phase.Connecting,
    /** The connection dropped, and [phase] is on the way back by itself. */
    val reconnecting: Boolean = false,
    /**
     * What the camera reports, except that a value being sent to it already shows as current. While not
     * [live], what it reported last, to look at but not to change.
     */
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
    /** Photos taken on this screen. */
    val shots: Int = 0,
    /** Goes up when the shutter opens, as far as we can tell. Each time briefly dims the live view. */
    val exposures: Int = 0,
    /** Seconds until the self-timer takes the photo; null while it is not running. */
    val countdown: Int? = null,
    val turn: LiveViewTurn = LiveViewTurn.Auto,
    /**
     * How the camera is held as far as we know: from the camera itself if it tells, else from the last
     * photo, else from last time.
     */
    val held: CameraOrientation? = null,
) {
    /** How the live view is shown. */
    val orientation: CameraOrientation get() = shownOrientation(turn, held)
    val live: Boolean get() = phase == Phase.Live
    val recording: Boolean get() = live && status.recordingMovie
    val busy: Boolean get() = capturing || switchingMovie || (live && status.busy && !status.recordingMovie)

    /**
     * No live view, but the shutter works over Bluetooth: until the camera's Wi-Fi is up, and for the moment
     * it then takes to start. A camera that stays in Wi-Fi mode does not listen to Bluetooth.
     */
    val blind: Boolean
        get() = !live && (link is LinkState.Bluetooth || link is LinkState.WifiStarting || (link is LinkState.Wifi && phase == Phase.Connecting))

    /**
     * Whether everything that takes a connection over Wi-Fi is on the screen. For the second until live view
     * starts it is there already, dimmed, so that nothing moves then.
     */
    val showsControls: Boolean
        get() = link is LinkState.Wifi && (phase == Phase.Connecting || phase == Phase.Live)

    /** Not while the camera is off or something is wrong, which may be for as long as the phone lies there. */
    val keepsScreenOn: Boolean
        get() = live || (phase == Phase.Connecting && (link is LinkState.Bluetooth || link is LinkState.WifiStarting || link is LinkState.Wifi))

    val showsShutter: Boolean
        get() = showsControls || (blind && mode == ShootingMode.Photo)

    val canShoot: Boolean
        get() = !busy && if (mode == ShootingMode.Photo) live || blind else live

    /** A press now is kept until the photo being taken is done. With the self-timer that would surprise. */
    val canQueue: Boolean
        get() = live && capturing && mode == ShootingMode.Photo && !hasSelfTimer

    val hasSelfTimer: Boolean get() = settings[SettingId.SelfTimer]?.isOn == true
}

/** For settings with an "off". The camera has no separate flag for it; its label is the only sign. */
internal val RemoteSetting.isOn: Boolean
    get() = current != null && !current?.label.equals("Off", ignoreCase = true)

/** Things that happen once: haptics and short messages. */
internal sealed interface RemoteEvent {
    data object ShutterFired : RemoteEvent
    data object TimerTick : RemoteEvent
    data object FocusLocked : RemoteEvent
    data object FocusFailed : RemoteEvent
    data class SettingRefused(val id: SettingId, val label: String) : RemoteEvent
    data object CaptureFailed : RemoteEvent
    data object BluetoothShutterFailed : RemoteEvent
    data object MovieFailed : RemoteEvent
    data object MovieUnsupported : RemoteEvent
}
