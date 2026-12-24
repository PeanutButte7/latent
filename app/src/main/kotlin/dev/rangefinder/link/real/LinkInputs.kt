package dev.rangefinder.link.real

import dev.rangefinder.camera.Camera
import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep

/** The Wi-Fi side of the link. */
internal sealed interface WifiPhase {
    data class Starting(val step: WifiStep) : WifiPhase
    data class Up(val camera: Camera) : WifiPhase
}

/** The facts [LinkState] is derived from. Deriving it keeps concurrent parts from fighting over it. */
internal data class LinkInputs(
    val record: PairingRecord?,
    val radio: RadioStatus,
    val session: FujiSession? = null,
    val battery: Int? = null,
    val wifi: WifiPhase? = null,
    /** Shown for a moment, then cleared. */
    val failure: LinkError? = null,
) {
    fun toState(): LinkState = when {
        // Wi-Fi does not need Bluetooth once it is up, so it outranks a lost or blocked radio.
        wifi is WifiPhase.Up -> LinkState.Wifi(wifi.camera)
        failure != null -> LinkState.Failed(failure)
        wifi is WifiPhase.Starting -> LinkState.WifiStarting(wifi.step)
        record == null -> LinkState.Unpaired
        radio == RadioStatus.BluetoothOff -> LinkState.Blocked(BlockReason.BluetoothOff)
        radio == RadioStatus.MissingPermission -> LinkState.Blocked(BlockReason.MissingPermission)
        session != null -> LinkState.Bluetooth(battery)
        else -> LinkState.Searching
    }
}
