package dev.latent.link.real

import dev.latent.camera.SocketProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import kotlin.time.Duration

// What the link's logic needs from Android, kept free of Android types so it can be tested with fakes.

internal enum class RadioStatus { Ready, BluetoothOff, MissingPermission }

internal data class SeenCamera(
    val address: String,
    val name: String?,
    val rssi: Int,
    val advertisement: FujiAdvertisement,
)

internal interface BleRadio {
    val status: StateFlow<RadioStatus>

    /** Re-checks permissions, which Android does not announce. */
    fun refresh()

    /** Every advertisement from a Fujifilm camera. Throws [BleException] if scanning fails. */
    fun scan(): Flow<SeenCamera>

    /**
     * Connects and discovers services.
     * @param whenAvailable waits for a known camera to appear instead of failing if it is not there.
     * @param name recognises the camera should its address have changed.
     */
    suspend fun connect(
        address: String,
        name: String?,
        whenAvailable: Boolean,
        timeout: Duration,
    ): BleConnection

    /** Best effort: makes the phone forget its Bluetooth keys for the camera. */
    suspend fun removeBond(address: String)
}

internal class GattNotification(val characteristic: UUID, val value: ByteArray)

/** An open GATT connection. Operations queue up behind each other and throw [BleException]. */
internal interface BleConnection {
    /** For one collector. */
    val notifications: Flow<GattNotification>
    val isOpen: Boolean
    val isBonded: Boolean

    /** The address to reconnect to, which bonding may have changed. */
    val address: String

    fun has(ref: GattRef): Boolean
    suspend fun read(ref: GattRef): ByteArray
    suspend fun write(ref: GattRef, value: ByteArray)
    suspend fun subscribe(ref: GattRef, indicate: Boolean)
    suspend fun bond()
    suspend fun rediscoverServices()

    /** Trades battery for speed while [on]; for the moments somebody is waiting. */
    fun hurry(on: Boolean)

    /** Suspends until the connection is gone. */
    suspend fun awaitClosed()
    fun close()
}

internal class BleException(val kind: Kind, message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    enum class Kind { Timeout, Disconnected, Rejected, Unsupported, PairingRejected, Unavailable }
}

internal data class AccessPoint(val ssid: String, val password: String?) {
    override fun toString() = "${ssid.withoutIdentity()}, ${if (password == null) "open" else "with password"}"
}

internal interface WifiJoiner {
    /** Whether the phone's Wi-Fi is on. */
    val isOn: Boolean

    /** Joins the access point; throws [dev.latent.link.LinkException]. Cancelling leaves it. */
    suspend fun join(accessPoint: AccessPoint): WifiLease

    /**
     * Looks once for an access point that may well not be up; throws and is cancelled like [join].
     * [mayAsk] allows a dialog of Android's, for somebody who is waiting for this.
     */
    suspend fun rejoin(accessPoint: AccessPoint, mayAsk: Boolean): WifiLease

    /** Whether [rejoin] can do without that dialog. */
    fun joinsQuietly(accessPoint: AccessPoint): Boolean

    /** Forgets every access point it has learned. */
    fun forget()
}

internal interface WifiLease {
    /** The camera's address on this network. */
    val host: String
    val sockets: SocketProvider
    val lost: StateFlow<Boolean>

    /** Leaves the network. Idempotent. */
    fun release()
}

internal enum class LocationAccess { Available, NoPermission, SwitchedOff, NotInBackground, NoService }

internal interface LocationSource {
    /** Whether the app can read the location right now. Watches the phone's settings while collected. */
    val access: Flow<LocationAccess>

    /** Whether there is a cheaper way than satellites. */
    val hasCoarse: Boolean

    /** What the phone knows already. Costs nothing. */
    fun last(): GeoFix?

    /**
     * Finds out where the phone is, once; null if it cannot. Not [precise] means Wi-Fi and cell towers,
     * otherwise the satellites are used. Cancelling stops looking.
     */
    suspend fun current(precise: Boolean): GeoFix?

    /** Suspends until the phone is carried off. Returns at once if the phone cannot tell. */
    suspend fun awaitMovement()
}

/** Everything needed to reconnect to the paired camera. */
internal data class PairingRecord(
    val address: String,
    val name: String,
    val model: String?,
    val token: Bytes?,
    val serial: Bytes?,
    /** The camera's network as of the last handover; null before the first. */
    val accessPoint: AccessPoint? = null,
)

internal interface PairingStore {
    fun load(): PairingRecord?
    fun save(record: PairingRecord?)

    /** Stable 16-byte id of this phone. */
    fun clientGuid(): ByteArray
}

internal fun interface LinkLog {
    fun log(tag: String, message: String)
}
