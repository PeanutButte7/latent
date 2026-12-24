// Order of operations ported from libfuji/Fudge (bluetooth.c) and furble (FujifilmBasic.cpp,
// FujifilmSecure.cpp).
package dev.rangefinder.link.real

import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.ShutterAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The Fujifilm conversation over one open [connection]. Call [handshake] first; until [close] the
 * session then answers the camera's time requests by itself.
 */
internal class FujiSession(
    private val connection: BleConnection,
    scope: CoroutineScope,
    private val log: LinkLog,
    private val clock: () -> Long,
) {
    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery.asStateFlow()

    private val _geotagInterval = MutableStateFlow(DEFAULT_GEOTAG_INTERVAL)
    val geotagInterval: StateFlow<Duration> = _geotagInterval.asStateFlow()

    /** True from the camera asking for a location until it gets one. */
    private val geotagWanted = MutableStateFlow(false)
    private val wifiStatus = MutableStateFlow<Int?>(null)
    private val shutterTurn = Mutex()
    private var lastTimeSync: Long? = null

    private val listener = scope.launch {
        connection.notifications.collect { onNotification(it) }
    }

    var model: String? = null
        private set

    val address get() = connection.address

    suspend fun awaitClosed() = connection.awaitClosed()

    fun close() {
        listener.cancel()
        connection.close()
    }

    /**
     * Identifies this phone to the camera and subscribes to its notifications. The same exchange
     * pairs a new phone and re-admits a known one.
     */
    suspend fun handshake(token: Bytes?, phoneName: String, pairing: Boolean) {
        val legacy = connection.has(Fuji.legacyToken)
        log.log(TAG, "Handshake: ${if (legacy) "legacy" else "secure"}, pairing=$pairing")
        try {
            if (legacy) admitLegacy(token) else admitSecure(pairing)
            val identifier = if (legacy) Fuji.legacyIdentifier else Fuji.secureIdentifier
            connection.write(identifier, phoneName.encodeToByteArray())
        } catch (e: BleException) {
            val refused = e.kind == BleException.Kind.Rejected ||
                (pairing && e.kind == BleException.Kind.Disconnected)
            throw if (refused) BleException(BleException.Kind.PairingRejected, e.message.orEmpty(), e) else e
        }

        readText(Fuji.deviceName)?.let { log.log(TAG, "Camera name: $it") }
        readText(Fuji.firmware)?.let { log.log(TAG, "Camera firmware: $it") }
        model = readText(Fuji.modelNumber)

        // UNVERIFIED: furble gives up when a subscription fails, Fudge carries on. We carry on, so
        // a missing feature does not cost the link; look for "failed" lines in the log.
        for (it in if (legacy) Fuji.legacySubscriptions else Fuji.secureSubscriptions) {
            optional(it.ref) { connection.subscribe(it.ref, it.indicate) }
        }
        prepareGeotagging()
        // UNVERIFIED: neither reference reads the battery over Bluetooth. Check whether the X100V
        // has the standard battery service; without it the percentage stays unknown.
        optional(Fuji.battery) { onBattery(connection.read(Fuji.battery)) }
        optional(Fuji.battery) { connection.subscribe(Fuji.battery, indicate = false) }
        if (!connection.isOpen) {
            throw BleException(BleException.Kind.Disconnected, "Connection lost during the handshake")
        }
        log.log(TAG, "Handshake done")
    }

    private suspend fun admitLegacy(token: Bytes?) {
        token ?: throw BleException(BleException.Kind.PairingRejected, "No pairing token stored")
        connection.write(Fuji.legacyToken, token.array)
    }

    private suspend fun admitSecure(pairing: Boolean) {
        if (!connection.isBonded) {
            if (!pairing) throw BleException(BleException.Kind.PairingRejected, "Bond is gone")
            connection.bond()
        }
        // UNVERIFIED: some devices only reveal services once bonded; Fudge never needs this.
        if (!connection.has(Fuji.secureStatus)) connection.rediscoverServices()
        val status = connection.read(Fuji.secureStatus)
        val acknowledgement = FujiCodec.secureAcknowledgement(status)
            ?: throw BleException(BleException.Kind.Rejected, "Unexpected pairing status ${status.toHex()}")
        connection.write(Fuji.secureStatus, acknowledgement)
    }

    private suspend fun prepareGeotagging() {
        // UNVERIFIED: furble sets this interval, Fudge leaves the camera's own. Without the
        // characteristic (older firmware?) the camera's requests alone set the pace.
        optional(Fuji.geotagInterval) {
            val seconds = DEFAULT_GEOTAG_INTERVAL.inWholeSeconds.toInt()
            connection.write(Fuji.geotagInterval, FujiCodec.uint16(seconds))
        }
        // The request may predate the subscription.
        optional(Fuji.geotagRequest) { onGeotagRequest(connection.read(Fuji.geotagRequest)) }
    }

    suspend fun shutter(action: ShutterAction) = shutterTurn.withLock {
        // Command and parameter belong together, whatever happens to the caller.
        withContext(NonCancellable) {
            connection.write(Fuji.shutter, FujiCodec.SHUTTER_COMMAND)
            connection.write(
                Fuji.shutter,
                when (action) {
                    ShutterAction.HalfPress -> FujiCodec.SHUTTER_HALF
                    ShutterAction.FullPress -> FujiCodec.SHUTTER_FULL
                    ShutterAction.Release -> FujiCodec.SHUTTER_RELEASE
                },
            )
        }
    }

    // ---- Geotagging ----

    /** Suspends until the camera wants a location. */
    suspend fun awaitGeotagRequest() {
        // UNVERIFIED: furble only answers requests. If this camera never sends any, offer a
        // location now and then instead of never tagging. Check for "geotag-request" notifications.
        val patience = maxOf(60.seconds, geotagInterval.value * 3)
        withTimeoutOrNull(patience) { geotagWanted.first { it } }
            ?: log.log(TAG_GEO, "No request from the camera for $patience; sending anyway")
    }

    suspend fun sendGeotag(fix: GeoFix) {
        // UNVERIFIED: furble sends GPS time (UTC), Fudge local time. Check GPSTimeStamp in EXIF.
        val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(fix.timeMillis), ZoneOffset.UTC)
        geotagWanted.value = false
        try {
            connection.write(Fuji.geotag, FujiCodec.geotag(fix, time))
        } catch (e: BleException) {
            geotagWanted.value = true
            throw e
        }
    }

    // ---- Wi-Fi ----

    /** Makes the camera start its access point and returns how to join it. */
    suspend fun startAccessPoint(): AccessPoint {
        // The official app does this first, probably to free a stuck shutter.
        try {
            shutter(ShutterAction.Release)
        } catch (e: BleException) {
            if (!connection.isOpen) throw e
            log.log(TAG_WIFI, "Shutter release before Wi-Fi failed: ${e.message}")
        }
        delay(1.seconds)

        // Read before the trigger, in case the camera drops Bluetooth when Wi-Fi starts.
        val before = readText(Fuji.ssid)
        val password = readText(Fuji.password)
        wifiStatus.value = null
        connection.write(Fuji.wifiTrigger, FujiCodec.WIFI_START)
        checkCameraIsFree()
        awaitAccessPoint()

        val ssid = before ?: readText(Fuji.ssid)
            ?: throw BleException(BleException.Kind.Unsupported, "The camera reported no SSID")
        log.log(TAG_WIFI, "Access point $ssid, ${if (password == null) "open" else "with password"}")
        return AccessPoint(ssid, password)
    }

    /** Fudge's rule: anything but 1 means the camera is in a menu or otherwise occupied. */
    private suspend fun checkCameraIsFree() {
        if (!connection.has(Fuji.wifiAllowed)) return
        // UNVERIFIED: Fudge reads once. We give the camera a moment to change its mind; check that
        // this does not report "busy" while the camera shows live view.
        repeat(BUSY_CHECKS) { attempt ->
            if (attempt > 0) delay(500.milliseconds)
            val value = readOptional(Fuji.wifiAllowed) ?: return
            if (value.firstOrNull() == 1.toByte()) return
        }
        throw LinkException(LinkError.CameraBusy)
    }

    /** Not fatal: the phone keeps looking for the network for a while anyway. */
    private suspend fun awaitAccessPoint() {
        // UNVERIFIED: the meaning of the values (2 starting, 1 up) is a guess in Fudge's source.
        // Check the order of "wifi-status" values in the log against when the network appears.
        val up = withTimeoutOrNull(ACCESS_POINT_WAIT) { wifiStatus.first { it == WIFI_UP } }
        log.log(TAG_WIFI, if (up == null) "No access point status; joining anyway" else "Access point is up")
    }

    // ---- Notifications ----

    private suspend fun onNotification(notification: GattNotification) {
        val value = notification.value
        when (notification.characteristic) {
            Fuji.timeRequest.characteristic -> syncTime()
            Fuji.geotagRequest.characteristic -> onGeotagRequest(value)
            Fuji.geotagInterval.characteristic -> onGeotagInterval(value)
            Fuji.wifiStatus.characteristic -> wifiStatus.value = FujiCodec.number(value)
            Fuji.battery.characteristic -> onBattery(value)
        }
    }

    private suspend fun syncTime() {
        // UNVERIFIED: Fudge writes the time on every notification; furble reads the value 02 00 as
        // "configured". Guard against the write itself causing the next notification.
        val now = clock()
        if (lastTimeSync?.let { now - it < TIME_SYNC_GUARD.inWholeMilliseconds } == true) return
        lastTimeSync = now
        // UNVERIFIED: local time, as in Fudge. Check the camera's clock after connecting.
        val local = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault())
        optional(Fuji.time) {
            connection.write(Fuji.time, FujiCodec.time(local))
            log.log(TAG, "Time synced to $local")
        }
    }

    private fun onGeotagRequest(value: ByteArray) {
        if (FujiCodec.number(value) == 1) geotagWanted.value = true
    }

    private fun onGeotagInterval(value: ByteArray) {
        val seconds = FujiCodec.number(value)?.takeIf { it > 0 } ?: return
        _geotagInterval.value = seconds.seconds
    }

    private fun onBattery(value: ByteArray) {
        _battery.value = FujiCodec.number(value)?.takeIf { it in 0..100 }
    }

    // ---- Helpers ----

    /** Runs [block] if the camera has [ref]. Failures only matter if they end the connection. */
    private suspend fun optional(ref: GattRef, block: suspend () -> Unit) {
        if (!connection.has(ref)) {
            log.log(TAG, "Camera has no ${ref.label}")
            return
        }
        try {
            block()
        } catch (e: BleException) {
            log.log(TAG, "${ref.label} failed: ${e.message}")
        }
    }

    private suspend fun readOptional(ref: GattRef): ByteArray? {
        var value: ByteArray? = null
        optional(ref) { value = connection.read(ref) }
        return value
    }

    private suspend fun readText(ref: GattRef): String? = readOptional(ref)?.let(FujiCodec::text)

    companion object {
        private const val TAG = "ble"
        private const val TAG_GEO = "geo"
        private const val TAG_WIFI = "wifi"
        private const val WIFI_UP = 1
        private const val BUSY_CHECKS = 4
        private val ACCESS_POINT_WAIT = 5.seconds
        private val TIME_SYNC_GUARD = 2.seconds
        private val DEFAULT_GEOTAG_INTERVAL = 10.seconds
    }
}
