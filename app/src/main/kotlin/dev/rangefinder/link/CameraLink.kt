package dev.rangefinder.link

import dev.rangefinder.camera.Camera
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * App-facing contract for everything between "phone" and "connected [Camera]":
 * Bluetooth LE pairing and the always-on low-power link, the Bluetooth-to-Wi-Fi handover,
 * joining the camera's access point, and geotagging.
 *
 * The UI only ever talks to this interface and to [Camera]; it never touches Bluetooth or
 * Wi-Fi APIs directly. One process-wide instance, owned by the app graph.
 *
 * Runtime permissions are the UI's job: call sites must hold the permissions listed in
 * [LinkPermissions] before calling anything that scans, connects or reads location.
 *
 * Failures: [pair], [openWifi] and [bluetoothShutter] throw [LinkException]. A failed [pair] or
 * [openWifi] also shows briefly in [state] as [LinkState.Failed] before the link settles back.
 * Cancelling the calling coroutine aborts the attempt cleanly.
 */
interface CameraLink {
    /** The camera this phone is paired with, or null. Persisted across launches. */
    val paired: StateFlow<PairedCamera?>

    val state: StateFlow<LinkState>

    /** Cameras currently advertising nearby. Scans while collected. */
    fun discover(): Flow<List<DiscoveredCamera>>

    /** Pairs and bonds with a camera that is in pairing mode, then keeps the BLE link up. */
    suspend fun pair(camera: DiscoveredCamera)

    /** Drops the pairing and all links. */
    suspend fun forget()

    /**
     * Brings up the full Wi-Fi link: asks the camera over Bluetooth to start its access point,
     * joins it, and runs the protocol handshake. Returns the existing [Camera] if already up.
     * Progress is visible in [state] as [LinkState.WifiStarting].
     */
    suspend fun openWifi(): Camera

    /**
     * For a camera that does not answer over Bluetooth because it is still in Wi-Fi mode, as when the
     * app was killed in the middle of a session: joins the access point it had last time directly.
     *
     * Gives Bluetooth a moment first. Returns null when there is nothing to recover: the camera
     * answered after all, its access point is not known or not there, or this search for the camera
     * has tried already. Throws like [openWifi] if the camera is there but connecting to it fails.
     *
     * [mayAsk]: somebody is waiting for this, so progress is shown in [state] and Android may ask to
     * join the network. Otherwise [state] stays [LinkState.Searching] until the network is joined.
     */
    suspend fun recoverWifi(mayAsk: Boolean): Camera? = null

    /** Somebody asks for the camera: looks for it now, instead of when Android gets round to it. */
    fun search() {}

    /** Ends the Wi-Fi session and returns to the Bluetooth-only link. */
    suspend fun closeWifi()

    /** Remote shutter over Bluetooth only (no live view, no Wi-Fi). */
    suspend fun bluetoothShutter(action: ShutterAction)

    val geotagging: StateFlow<GeotagState>

    /** When enabled, the phone's location is pushed to the camera while the BLE link is up. */
    suspend fun setGeotagging(enabled: Boolean)
}

data class PairedCamera(
    /** Bluetooth address; the stable id of the pairing. */
    val address: String,
    val name: String,
    val model: String?,
)

data class DiscoveredCamera(
    val address: String,
    val name: String,
    val rssi: Int,
    /** True when the camera is advertising in pairing mode and can be paired right now. */
    val inPairingMode: Boolean,
)

enum class ShutterAction { HalfPress, FullPress, Release }

sealed interface LinkState {
    /** Nothing paired yet. */
    data object Unpaired : LinkState

    /** Paired, but Bluetooth is off or a needed permission is missing. */
    data class Blocked(val reason: BlockReason) : LinkState

    /** Paired and looking for the camera over Bluetooth (camera off or out of range). */
    data object Searching : LinkState

    /** Low-power Bluetooth link is up. Remote shutter and geotagging work here. */
    data class Bluetooth(val batteryPercent: Int? = null) : LinkState

    /** Wi-Fi handover in progress. */
    data class WifiStarting(val step: WifiStep) : LinkState

    /** Full link. [camera] stays valid until the state changes. */
    data class Wifi(val camera: Camera) : LinkState

    /** The last attempt failed. The link falls back to [Searching] or [Bluetooth] on its own. */
    data class Failed(val error: LinkError) : LinkState
}

enum class BlockReason { BluetoothOff, MissingPermission, LocationOff }

enum class WifiStep { AskingCamera, JoiningNetwork, WaitingForCameraConfirmation, Configuring }

enum class LinkError {
    PairingRejected,
    CameraNotInPairingMode,
    BluetoothLost,
    CameraBusy,
    WifiJoinDeclined,
    WifiJoinFailed,

    /** The phone joined the camera's Wi-Fi, and Android let nothing through. A VPN that blocks all other traffic does that. */
    PhoneBlockedWifi,

    /** The Wi-Fi of the phone, not the camera's. */
    PhoneWifiOff,
    CameraRefused,
    Timeout,
    Unknown,
}

class LinkException(val error: LinkError, cause: Throwable? = null) :
    Exception("Camera link failed: $error", cause)

sealed interface GeotagState {
    data object Off : GeotagState

    /**
     * On, but nothing is being sent, for [reason], which has been the case since [sinceMillis].
     * [lastSyncMillis] is when the camera last received a location, null if not since the app started.
     * [interval] is how often the camera wants one.
     */
    data class Waiting(
        val reason: GeotagWait,
        val sinceMillis: Long,
        val lastSyncMillis: Long? = null,
        val interval: Duration = 10.seconds,
    ) : GeotagState

    /** On and syncing; [lastSyncMillis] is when the camera last received a fix. */
    data class Active(val lastSyncMillis: Long) : GeotagState
}

/** Why the camera is getting no location. The first three are the normal course of things. */
enum class GeotagWait {
    /** It is off or out of range, or Bluetooth is. */
    Camera,

    /** It is in Wi-Fi mode, in which it does not listen to Bluetooth. */
    Wifi,

    /** It is connected and has not asked yet. */
    Request,

    /** It has asked, and the phone does not know where it is. */
    Fix,
    LocationPermission,

    /** Location is switched off for the whole phone. */
    LocationOff,

    /** Android lets the app read the location only once it has been opened again. */
    Background,

    /** Android did not let the service run that keeps the app going without its screen. */
    Service,

    /** The camera does not take the location. */
    Refused,
}

object LinkPermissions {
    /** Needed to scan, pair and keep the BLE link (Android 12+). */
    val bluetooth = listOf(
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_CONNECT",
    )

    /** Needed for geotagging. */
    val location = listOf(
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
    )

    /** Needed in addition to [location] for geotagging while the app is not on screen. */
    const val backgroundLocation = "android.permission.ACCESS_BACKGROUND_LOCATION"

    /** Needed on Android 13+ to join the camera's Wi-Fi network. */
    const val nearbyWifi = "android.permission.NEARBY_WIFI_DEVICES"

    /** Needed on Android 13+ for the import and geotagging notifications. */
    const val notifications = "android.permission.POST_NOTIFICATIONS"
}
