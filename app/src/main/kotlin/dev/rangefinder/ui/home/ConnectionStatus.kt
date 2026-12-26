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
    /** Look for a camera that is not in reach, and connect to it. */
    Search(R.string.library_action_retry),
    CancelConnecting(R.string.library_action_cancel),
    Disconnect(R.string.library_action_disconnect),
    TurnOnBluetooth(R.string.library_action_bluetooth),
    AllowNearbyDevices(R.string.library_page_permission),
    TurnOnWifi(R.string.library_action_wifi),
    TurnOnLocation(R.string.library_action_location),
    ReopenGallery(R.string.library_action_retry),
}

/** The connection in a word or two, for the line under the camera's name. */
internal enum class HomeState(@param:StringRes val label: Int) {
    Connected(R.string.home_state_connected),
    Connecting(R.string.home_state_connecting),
    /** The user asked for the camera, and it has not answered yet. */
    Looking(R.string.home_state_looking),
    Nearby(R.string.home_state_nearby),
    /** Something is wrong, and the line below says what. */
    NotConnected(R.string.home_state_not_connected),
    Away(R.string.home_state_away),
}

/**
 * The connection in words. [text] is for the status row of the library and may take the camera's name and then
 * the battery level. [title] and [hint] fill its page while there are no photos: below the row, they say
 * what the user can do about it instead of repeating it. Home has [state] and [detail] instead.
 */
internal data class ConnectionStatus(
    @param:StringRes val text: Int,
    @param:StringRes val title: Int,
    @param:StringRes val hint: Int? = null,
    val battery: Int? = null,
    /** Something is happening that the user only has to wait for. */
    val busy: Boolean = false,
    val action: StatusAction? = null,
    val state: HomeState = HomeState.NotConnected,
    /** What Home says about [state]; may take the camera's name. Null if it needs no words. */
    @param:StringRes val detail: Int? = text,
    /** Nothing goes on until the user does what [title] and [hint] say. */
    val needsUser: Boolean = false,
) {
    /** What the page offers. Disconnecting is no way to get to the photos, so it stays in the row. */
    val pageAction get() = action.takeIf { it != StatusAction.Disconnect }

    /** While the camera waits for its button the title only says that photos follow. */
    val helpTitle get() = if (busy) text else title

    /**
     * Whether the photos on the camera, importing them and Remote are there to be used. Whatever needs that
     * is not shown without it; [pageAction] is what gets the user there.
     */
    val canUseCamera get() = state == HomeState.Connected
}

/**
 * @param error why the last attempt to connect failed. The link itself only shows that briefly,
 * so the screen holds on to it until the next attempt.
 * @param trying the user has asked for a connection, and the attempt is not over.
 */
internal fun connectionStatus(
    link: LinkState,
    phase: LibraryPhase,
    indexed: Boolean,
    error: LinkError?,
    wifiPermissionDenied: Boolean,
    trying: Boolean = false,
): ConnectionStatus = when (link) {
    LinkState.Unpaired -> ConnectionStatus(
        R.string.library_status_unpaired, R.string.library_page_unpaired,
    )
    is LinkState.Blocked -> when (link.reason) {
        BlockReason.BluetoothOff -> ConnectionStatus(
            R.string.library_status_bluetooth_off,
            R.string.library_page_bluetooth_off, R.string.library_page_bluetooth_off_hint,
            action = StatusAction.TurnOnBluetooth, needsUser = true,
        )
        BlockReason.MissingPermission -> ConnectionStatus(
            R.string.library_status_permission,
            R.string.library_page_permission, R.string.library_page_permission_hint,
            action = StatusAction.AllowNearbyDevices, needsUser = true,
        )
        BlockReason.LocationOff -> ConnectionStatus(
            R.string.library_status_location_off,
            R.string.library_page_location_off, R.string.library_page_location_off_hint,
            action = StatusAction.TurnOnLocation, needsUser = true,
        )
    }
    is LinkState.WifiStarting -> ConnectionStatus(
        when (link.step) {
            WifiStep.AskingCamera -> R.string.library_step_asking
            WifiStep.JoiningNetwork -> R.string.library_step_joining
            WifiStep.WaitingForCameraConfirmation -> R.string.library_step_confirm
            WifiStep.Configuring -> R.string.library_step_configuring
        },
        R.string.library_page_wait,
        when (link.step) {
            WifiStep.AskingCamera, WifiStep.Configuring -> R.string.library_page_wait_hint
            WifiStep.JoiningNetwork -> R.string.library_page_joining_hint
            WifiStep.WaitingForCameraConfirmation -> R.string.library_page_confirm_hint
        },
        busy = true,
        action = StatusAction.CancelConnecting,
        state = HomeState.Connecting,
        needsUser = link.step == WifiStep.WaitingForCameraConfirmation,
    )
    is LinkState.Wifi -> when (phase) {
        LibraryPhase.OpenFailed -> ConnectionStatus(
            R.string.library_status_open_failed,
            R.string.library_page_open_failed, R.string.library_page_open_failed_hint,
            action = StatusAction.ReopenGallery, state = HomeState.Connected, needsUser = true,
        )
        LibraryPhase.RemoteInUse ->
            ConnectionStatus(
                R.string.library_status_remote_in_use, R.string.library_page_remote_in_use, state = HomeState.Connected,
            )
        LibraryPhase.Offline, LibraryPhase.Opening ->
            ConnectionStatus(
                R.string.library_status_reading, R.string.library_page_wait, busy = true, state = HomeState.Connected,
            )
        LibraryPhase.Live -> ConnectionStatus(
            if (indexed) R.string.library_status_connected else R.string.library_status_connected_reading,
            R.string.library_page_wait,
            action = StatusAction.Disconnect,
            state = HomeState.Connected,
            detail = if (indexed) null else R.string.library_status_reading,
        )
    }
    // Out of range is the reason for losing it, and what helps is the same.
    is LinkState.Failed -> if (link.error == LinkError.BluetoothLost) away() else failed(link.error)
    LinkState.Searching -> if (trying) looking() else away()
    is LinkState.Bluetooth -> when {
        // It has just answered and is about to be asked for its Wi-Fi.
        trying -> looking()
        wifiPermissionDenied -> ConnectionStatus(
            R.string.library_status_permission,
            R.string.library_page_permission, R.string.library_page_permission_hint,
            action = StatusAction.Connect, needsUser = true,
        )
        error != null -> failed(error)
        else -> ConnectionStatus(
            if (link.batteryPercent == null) R.string.library_status_bluetooth
            else R.string.library_status_bluetooth_battery,
            R.string.library_page_connect, R.string.library_page_connect_hint,
            battery = link.batteryPercent,
            action = StatusAction.Connect,
            state = HomeState.Nearby,
            detail = R.string.library_page_connect,
        )
    }
}

private fun looking() = ConnectionStatus(
    R.string.library_status_searching,
    R.string.library_page_searching, R.string.library_page_wait_hint,
    busy = true,
    action = StatusAction.CancelConnecting,
    state = HomeState.Looking,
    detail = R.string.library_page_wait_hint,
)

private fun away() = ConnectionStatus(
    R.string.library_status_away,
    R.string.library_page_searching, R.string.library_page_searching_hint,
    action = StatusAction.Search,
    state = HomeState.Away,
    detail = R.string.library_page_searching_hint,
)

private fun failed(error: LinkError) = ConnectionStatus(
    text = when (error) {
        LinkError.BluetoothLost -> R.string.library_error_bluetooth_lost
        LinkError.CameraBusy -> R.string.library_error_busy
        LinkError.WifiJoinDeclined -> R.string.library_error_join_declined
        LinkError.WifiJoinFailed -> R.string.library_error_join_failed
        LinkError.PhoneBlockedWifi -> R.string.library_error_phone_blocked
        LinkError.PhoneWifiOff -> R.string.library_error_wifi_off
        LinkError.CameraRefused -> R.string.library_error_refused
        LinkError.Timeout -> R.string.library_error_timeout
        // Pairing errors cannot come from connecting.
        LinkError.PairingRejected, LinkError.CameraNotInPairingMode, LinkError.Unknown ->
            R.string.library_error_unknown
    },
    title = when (error) {
        LinkError.BluetoothLost, LinkError.WifiJoinFailed -> R.string.library_page_closer
        LinkError.CameraBusy -> R.string.library_page_busy
        LinkError.WifiJoinDeclined -> R.string.library_page_join_declined
        LinkError.PhoneWifiOff -> R.string.library_page_wifi_off
        LinkError.PhoneBlockedWifi -> R.string.library_page_phone_blocked
        LinkError.Timeout -> R.string.library_page_timeout
        LinkError.CameraRefused,
        LinkError.PairingRejected, LinkError.CameraNotInPairingMode, LinkError.Unknown ->
            R.string.library_page_restart
    },
    hint = when (error) {
        LinkError.CameraBusy -> R.string.library_page_busy_hint
        LinkError.WifiJoinDeclined -> R.string.library_page_join_declined_hint
        LinkError.BluetoothLost, LinkError.WifiJoinFailed -> R.string.library_page_closer_hint
        LinkError.PhoneWifiOff -> R.string.library_page_wifi_off_hint
        LinkError.PhoneBlockedWifi -> R.string.library_page_phone_blocked_hint
        else -> R.string.library_page_retry_hint
    },
    action = if (error == LinkError.PhoneWifiOff) StatusAction.TurnOnWifi else StatusAction.Retry,
    needsUser = true,
)
