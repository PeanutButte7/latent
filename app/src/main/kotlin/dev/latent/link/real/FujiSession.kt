// Order of operations ported from libfuji/Fudge (bluetooth.c) and furble (FujifilmBasic.cpp,
// FujifilmSecure.cpp).
package dev.latent.link.real

import dev.latent.link.ShutterAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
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

    /** How often the camera has asked. Its requests also wake up a phone that sleeps. */
    private val _geotagRequests = MutableStateFlow(0)
    val geotagRequests: StateFlow<Int> = _geotagRequests.asStateFlow()
    private val wifiStatus = MutableStateFlow<Int?>(null)
    private val shutterTurn = Mutex()
    private var lastTimeSync: Long? = null

    /** Somebody is waiting for [startAccessPoint]. */
    private var startingAccessPoint = false

    private val listener = scope.launch {
        connection.notifications.collect { onNotification(it) }
    }

    /** What the camera calls itself, and its model; only read while pairing. */
    var name: String? = null
        private set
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

        if (pairing) {
            name = readText(Fuji.deviceName)?.also { log.log(TAG, "Camera name: ${it.withoutIdentity()}") }
            readText(Fuji.firmware)?.let { log.log(TAG, "Camera firmware: $it") }
            model = readText(Fuji.modelNumber)
        }

        // UNVERIFIED: furble gives up when a subscription fails, Fudge carries on. We carry on, so
        // a missing feature does not cost the link; look for "failed" lines in the log.
        for (it in if (legacy) Fuji.legacySubscriptions else Fuji.secureSubscriptions) {
            optional(it.ref) { connection.subscribe(it.ref, it.indicate) }
        }
        // UNVERIFIED: neither reference reads the battery over Bluetooth. Check whether the X100V
        // has the standard battery service; without it the percentage stays unknown.
        optional(Fuji.battery) {
            try {
                onBattery(connection.read(Fuji.battery))
            } finally {
                connection.subscribe(Fuji.battery, indicate = false)
            }
        }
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

    /** The rest of the setup, which nothing but geotagging has to wait for. */
    suspend fun prepareGeotagging() {
        // UNVERIFIED: furble sets this interval, Fudge leaves the camera's own. Without the
        // characteristic (older firmware?) the camera's requests alone set the pace.
        optional(Fuji.geotagInterval) {
            val seconds = DEFAULT_GEOTAG_INTERVAL.inWholeSeconds.toInt()
            connection.write(Fuji.geotagInterval, FujiCodec.uint16(seconds))
        }
        // The request may predate the subscription.
        optional(Fuji.geotagRequest) { onGeotagRequest(connection.read(Fuji.geotagRequest)) }
        // Connecting ahead of use starts right after the handshake, so it may be under way by now.
        if (!startingAccessPoint) connection.hurry(false)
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

    /** The same, without ever offering one unasked. */
    suspend fun awaitGeotagAsked() {
        geotagWanted.first { it }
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
        val started = clock()
        startingAccessPoint = true
        connection.hurry(true)
        try {
            val wasUp = wifiStatus.value.isUp
            // The official app does this first, probably to free a stuck shutter.
            try {
                shutter(ShutterAction.Release)
            } catch (e: BleException) {
                if (!connection.isOpen) throw e
                log.log(TAG_WIFI, "Shutter release before Wi-Fi failed: ${e.message}")
            }
            val released = clock()
            // Read before the trigger, in case the camera drops Bluetooth when Wi-Fi starts.
            val before = readText(Fuji.ssid)
            val password = readText(Fuji.password)
            // The references wait a second here. The reads above are part of it.
            delay(TRIGGER_PAUSE - (clock() - released).milliseconds)
            if (wasUp) awaitAccessPointGone()
            val triggered = clock()
            val triggers = trigger()

            val ssid = before ?: readText(Fuji.ssid)
                ?: throw BleException(BleException.Kind.Unsupported, "The camera reported no SSID")
            val accessPoint = AccessPoint(ssid, password)
            log.log(TAG_WIFI, "Access point $accessPoint")
            log.log(
                TAG_TIMING,
                "access point: asked after ${triggered - started} ms, up ${clock() - triggered} ms later, $triggers trigger(s)",
            )
            return accessPoint
        } finally {
            startingAccessPoint = false
            connection.hurry(false)
        }
    }

    /**
     * Suspends until the camera says that the access point it had started is gone again, as after a
     * [shutter] release: people may well take a photo while they wait for Wi-Fi.
     */
    suspend fun awaitAccessPointStopped() {
        wifiStatus.first { it.isDown }
    }

    /**
     * An access point that is still up from last time is stopped by the shutter release, about a
     * second later. Seen on an X100V: a trigger written at that moment is lost.
     */
    private suspend fun awaitAccessPointGone() {
        val gone = withTimeoutOrNull(ACCESS_POINT_STOP) { wifiStatus.first { it.isDown } }
        log.log(TAG_WIFI, if (gone == null) "The old access point did not stop" else "The old access point has stopped")
        delay(ACCESS_POINT_REST)
    }

    /**
     * Asks for the access point and waits until it is up; returns how often it had to ask. Not being
     * told is not fatal: the phone keeps looking for the network for a while anyway.
     *
     * Seen on an X100V (firmware 3.01): the camera indicates 0x8001 about six seconds after the
     * trigger, and 0x8000 when the access point goes away. Only the low byte is compared.
     */
    private suspend fun trigger(): Int {
        var triggers = 0
        withTimeoutOrNull(ACCESS_POINT_WAIT) {
            while (true) {
                wifiStatus.value = null
                connection.write(Fuji.wifiTrigger, FujiCodec.WIFI_START)
                triggers++
                if (awaitAnswer()) return@withTimeoutOrNull
                // Stopping instead of starting: the trigger came at a bad moment and is forgotten.
                if (triggers == MAX_TRIGGERS) break
                log.log(TAG_WIFI, "The access point went down; asking again")
                delay(ACCESS_POINT_REST)
            }
            awaitCancellation()
        } ?: log.log(TAG_WIFI, "No access point status; joining anyway")
        return triggers
    }

    /** True once the access point is up, or should be if Bluetooth is gone; false if it went down. */
    private suspend fun awaitAnswer(): Boolean = coroutineScope {
        // The camera has been seen to drop Bluetooth while it starts Wi-Fi, and cannot tell us then.
        val blind = launch {
            val asked = clock()
            connection.awaitClosed()
            log.log(TAG_WIFI, "Bluetooth is gone; giving the access point time to start")
            delay(ACCESS_POINT_START - (clock() - asked).milliseconds)
            wifiStatus.value = WIFI_UP
        }
        val up = wifiStatus.first { it.isUp || it.isDown }.isUp
        blind.cancel()
        if (up) log.log(TAG_WIFI, "Access point is up")
        up
    }

    private val Int?.isUp get() = this != null && (this and 0xff) == WIFI_UP
    private val Int?.isDown get() = this != null && (this and 0xff) == WIFI_DOWN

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
        if (FujiCodec.number(value) != 1) return
        geotagWanted.value = true
        _geotagRequests.value++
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
        private const val TAG_TIMING = "timing"
        private const val WIFI_UP = 1
        private const val WIFI_DOWN = 0
        private const val MAX_TRIGGERS = 3
        private val TRIGGER_PAUSE = 1.seconds
        private val ACCESS_POINT_WAIT = 15.seconds

        /** Measured: 5.7 to 6.7 s. */
        private val ACCESS_POINT_START = 6.5.seconds
        private val ACCESS_POINT_STOP = 3.seconds

        /** Judged: triggers up to 110 ms after the access point stopped were lost. */
        private val ACCESS_POINT_REST = 1.seconds
        private val TIME_SYNC_GUARD = 2.seconds
        private val DEFAULT_GEOTAG_INTERVAL = 10.seconds
    }
}
