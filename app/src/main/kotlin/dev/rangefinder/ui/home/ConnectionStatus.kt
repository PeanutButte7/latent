package dev.rangefinder.ui.home

import androidx.annotation.StringRes
import dev.rangefinder.R
import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep
import dev.rangefinder.media.LibraryPhase

internal enum class StatusAction(@param:StringRes val label: Int) {
    Connect(R.string.library_action_connect),
    Retry(R.string.library_action_retry),
    CancelConnecting(R.string.library_action_cancel),
    Disconnect(R.string.library_action_disconnect),
    TurnOnBluetooth(R.string.library_action_bluetooth),
    AllowNearbyDevices(R.string.library_action_permission),
    TurnOnLocation(R.string.library_action_location),
    ReopenGallery(R.string.library_action_retry),
}

/** The connection in words. [text] may take the camera's name and then the battery level. */
internal data class ConnectionStatus(
    @param:StringRes val text: Int,
    @param:StringRes val hint: Int? = null,
    val battery: Int? = null,
    /** Something is happening that the user only has to wait for. */
    val busy: Boolean = false,
    val action: StatusAction? = null,
    /** False while there is a link, however weak. */
    val connected: Boolean = true,
)

/**
 * @param error why the last attempt to connect failed. The link itself only shows that briefly,
 * so the screen holds on to it until the next attempt.
 */
internal fun connectionStatus(
    link: LinkState,
    phase: LibraryPhase,
    indexed: Boolean,
    error: LinkError?,
    wifiPermissionDenied: Boolean,
): ConnectionStatus = when (link) {
    LinkState.Unpaired -> ConnectionStatus(R.string.library_status_unpaired, connected = false)
    is LinkState.Blocked -> when (link.reason) {
        BlockReason.BluetoothOff -> ConnectionStatus(
            R.string.library_status_bluetooth_off, action = StatusAction.TurnOnBluetooth, connected = false,
        )
        BlockReason.MissingPermission -> ConnectionStatus(
            R.string.library_status_permission, action = StatusAction.AllowNearbyDevices, connected = false,
        )
        BlockReason.LocationOff -> ConnectionStatus(
            R.string.library_status_location_off, action = StatusAction.TurnOnLocation, connected = false,
        )
    }
    is LinkState.WifiStarting -> ConnectionStatus(
        when (link.step) {
            WifiStep.AskingCamera -> R.string.library_step_asking
            WifiStep.JoiningNetwork -> R.string.library_step_joining
            WifiStep.WaitingForCameraConfirmation -> R.string.library_step_confirm
            WifiStep.Configuring -> R.string.library_step_configuring
        },
        busy = true,
        action = StatusAction.CancelConnecting,
    )
    is LinkState.Wifi -> when (phase) {
        LibraryPhase.OpenFailed ->
            ConnectionStatus(R.string.library_status_open_failed, action = StatusAction.ReopenGallery)
        LibraryPhase.RemoteInUse -> ConnectionStatus(R.string.library_status_remote_in_use)
        LibraryPhase.Offline, LibraryPhase.Opening ->
            ConnectionStatus(R.string.library_status_reading, busy = true)
        LibraryPhase.Live -> ConnectionStatus(
            if (indexed) R.string.library_status_connected else R.string.library_status_checking,
            action = StatusAction.Disconnect,
        )
    }
    is LinkState.Failed -> failed(link.error)
    LinkState.Searching ->
        // Out of range is the reason for the failure, and there is nothing to retry until it is back.
        ConnectionStatus(
            R.string.library_status_searching, R.string.library_status_searching_hint, connected = false,
        )
    is LinkState.Bluetooth -> when {
        wifiPermissionDenied ->
            ConnectionStatus(R.string.library_status_permission, action = StatusAction.Connect)
        error != null -> failed(error)
        else -> ConnectionStatus(
            if (link.batteryPercent == null) R.string.library_status_bluetooth
            else R.string.library_status_bluetooth_battery,
            hint = R.string.library_connect_hint,
            battery = link.batteryPercent,
            action = StatusAction.Connect,
        )
    }
}

private fun failed(error: LinkError) = ConnectionStatus(
    text = when (error) {
        LinkError.BluetoothLost -> R.string.library_error_bluetooth_lost
        LinkError.CameraBusy -> R.string.library_error_busy
        LinkError.WifiJoinDeclined -> R.string.library_error_join_declined
        LinkError.WifiJoinFailed -> R.string.library_error_join_failed
        LinkError.CameraRefused -> R.string.library_error_refused
        LinkError.Timeout -> R.string.library_error_timeout
        // Pairing errors cannot come from connecting.
        LinkError.PairingRejected, LinkError.CameraNotInPairingMode, LinkError.Unknown ->
            R.string.library_error_unknown
    },
    action = StatusAction.Retry,
)
