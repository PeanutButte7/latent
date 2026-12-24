// Android specifics learned from Fudge (WiFi.kt).
package dev.rangefinder.link.real

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import dev.rangefinder.camera.SocketProvider
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Joins the camera's access point next to the phone's normal networks, which stay the default. */
internal class AndroidWifiJoiner(context: Context, private val log: LinkLog) : WifiJoiner {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val memory = AccessPointMemory(context, log)

    override suspend fun join(accessPoint: AccessPoint): WifiLease {
        if (!wifi.isWifiEnabled) {
            log.log(TAG, "The phone's Wi-Fi is off")
            throw LinkException(LinkError.WifiJoinFailed)
        }
        val started = TimeSource.Monotonic.markNow()
        val known = memory.load(accessPoint.ssid)
        if (known != null) {
            joinKnown(accessPoint, known)?.let { return it.joinedAfter(started, "known") }
        }
        val request = request(accessPoint)
        var attempt = 1
        while (true) {
            val connection = Connection(request)
            try {
                connection.await(JOIN_TIMEOUT)
                return connection.joinedAfter(started, "new")
            } catch (e: Throwable) {
                connection.release()
                val retry = connection.isTransient && attempt++ < ATTEMPTS
                if (e !is LinkException || !retry) throw e
                log.log(TAG, "Trying to join again")
                delay(1.seconds)
            }
        }
    }

    override fun joinsQuietly(accessPoint: AccessPoint) = memory.load(accessPoint.ssid)?.proven == true

    /** Not finding it says nothing about what is remembered of it, so nothing is forgotten. */
    override suspend fun rejoin(accessPoint: AccessPoint, mayAsk: Boolean): WifiLease {
        val known = memory.load(accessPoint.ssid)
        val quiet = known?.proven == true
        if (!wifi.isWifiEnabled || (!quiet && !mayAsk)) throw LinkException(LinkError.WifiJoinFailed)
        val started = TimeSource.Monotonic.markNow()
        val connection = Connection(request(accessPoint, known))
        try {
            connection.await(if (quiet) KNOWN_TIMEOUT else JOIN_TIMEOUT)
            return connection.joinedAfter(started, "remembered")
        } catch (e: Throwable) {
            connection.release()
            throw e
        }
    }

    private fun Connection.joinedAfter(started: TimeSource.Monotonic.ValueTimeMark, how: String): Connection {
        log.log("timing", "network: joined after ${started.elapsedNow().inWholeMilliseconds} ms ($how access point)")
        return this
    }

    /**
     * Asks for the very access point we were on last time, which Android joins without its dialog: for
     * a network without a password it only skips that if the request names the access point's address.
     * Null if that one is not there, after which it is not tried again until learned anew.
     */
    private suspend fun joinKnown(accessPoint: AccessPoint, known: KnownAccessPoint): Connection? {
        val connection = Connection(request(accessPoint, known))
        try {
            // Until it has worked once, the dialog may still come up, and the user needs time for that.
            connection.await(if (known.proven) KNOWN_TIMEOUT else JOIN_TIMEOUT)
            return connection
        } catch (e: Throwable) {
            connection.release()
            if (e !is LinkException) throw e
            memory.forget()
            if (e.error == LinkError.WifiJoinDeclined) throw e
            log.log(TAG, "The access point is not the one from last time")
            return null
        }
    }

    private fun request(accessPoint: AccessPoint, known: KnownAccessPoint? = null): NetworkRequest = try {
        buildRequest(accessPoint, known)
    } catch (e: IllegalArgumentException) {
        throw LinkException(LinkError.WifiJoinFailed, e)
    }

    private fun buildRequest(accessPoint: AccessPoint, known: KnownAccessPoint?): NetworkRequest {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(accessPoint.ssid)
            .apply {
                if (known == null) return@apply
                setBssid(MacAddress.fromString(known.bssid))
                // Android otherwise first scans every channel of every band, which takes seconds. A
                // miss costs ten seconds until its next scan, so this needs a channel seen before.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    setPreferredChannelsFrequenciesMhz((listOf(known.frequency) + USUAL_CHANNELS).distinct().toIntArray())
                }
            }
            .apply {
                accessPoint.password?.let {
                    // UNVERIFIED: Fudge takes a readable password to mean WPA2 and a hidden SSID.
                    // "Hidden" also finds visible networks, only slower.
                    setWpa2Passphrase(it)
                    setIsHiddenSsid(true)
                }
            }
            .build()
        return NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
    }

    // Without the flag, or the location permission, the access point's address reads as zeros.
    private inner class Connection(private val request: NetworkRequest) :
        ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO), WifiLease {
        /** Null once Android has given up. */
        private val network = CompletableDeferred<Network?>()
        private val released = AtomicBoolean(false)
        private val failure = FailureReason()

        override val lost = MutableStateFlow(false)
        override val sockets = SocketProvider {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val joined = checkNotNull(network.getCompleted())
            joined.socketFactory.createSocket()
        }

        override val host: String
            get() {
                @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                val properties = network.getCompleted()?.let(connectivity::getLinkProperties)
                val found = cameraHost(
                    addresses = properties?.linkAddresses.orEmpty().map { it.address to it.prefixLength },
                    server = properties?.dhcpServerAddress,
                    gateway = properties?.routes.orEmpty().firstOrNull { it.isDefaultRoute && it.hasGateway() }?.gateway,
                )
                log.log(TAG, "Camera at $found; address server ${properties?.dhcpServerAddress}")
                return found
            }

        /** Whether the failure is the kind that a fresh access point often recovers from. */
        val isTransient get() = failure.isTransient

        suspend fun await(timeout: Duration) {
            failure.listen()
            log.log(TAG, "Requesting the network")
            try {
                connectivity.requestNetwork(request, this)
            } catch (e: SecurityException) {
                throw LinkException(LinkError.WifiJoinFailed, e)
            }
            // Android's own dialog gives up after about 30 seconds and does not always say so.
            withTimeoutOrNull(timeout) { network.await() }?.let { return }
            if (!network.isCompleted) {
                log.log(TAG, "Joining timed out")
                throw LinkException(LinkError.WifiJoinFailed)
            }
            // The reason comes on another thread and may be a little late.
            failure.await(300.milliseconds)
            log.log(TAG, "Network unavailable, reason ${failure.code}")
            // UNVERIFIED: without a reason the user has most likely dismissed the dialog, as a
            // network that is merely missing runs into the timeout. Check with the camera off.
            throw LinkException(
                if (failure.isUserDecision) LinkError.WifiJoinDeclined else LinkError.WifiJoinFailed,
            )
        }

        override fun onAvailable(network: Network) {
            log.log(TAG, "Network $network available")
            this.network.complete(network)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val info = capabilities.transportInfo as? WifiInfo ?: return
            memory.learn(info.ssid.removeSurrounding("\""), info.bssid, info.frequency)
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) =
            log.log(TAG, "Addresses: ${properties.linkAddresses}")

        override fun onUnavailable() {
            network.complete(null)
        }

        override fun onLost(network: Network) {
            log.log(TAG, "Network $network lost")
            lost.value = true
        }

        override fun release() {
            if (!released.compareAndSet(false, true)) return
            failure.stopListening()
            try {
                connectivity.unregisterNetworkCallback(this)
                log.log(TAG, "Network released")
            } catch (_: IllegalArgumentException) {
                log.log(TAG, "Android had already dropped the network request")
            }
        }
    }

    /** Why joining failed, which only Android 14 and later tell. */
    private inner class FailureReason {
        private val reported = CompletableDeferred<Int>()

        @Volatile
        var code: Int? = null
            private set

        suspend fun await(timeout: Duration) {
            withTimeoutOrNull(timeout) { reported.await() }
        }
        private var stop: () -> Unit = {}

        val isUserDecision
            get() = when {
                code == null -> true
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA ->
                    code == WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_USER_REJECT
                // Android 14 and 15 have no reason of its own for this.
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                    code == WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_UNKNOWN
                else -> false
            }
        val isTransient get() = !isUserDecision

        fun listen() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            val listener = WifiManager.LocalOnlyConnectionFailureListener { _, reason ->
                log.log(TAG, "Joining failed with reason $reason")
                code = reason
                reported.complete(reason)
            }
            wifi.addLocalOnlyConnectionFailureListener(Runnable::run, listener)
            stop = { wifi.removeLocalOnlyConnectionFailureListener(listener) }
        }

        fun stopListening() = stop()
    }

    private companion object {
        const val TAG = "wifi"
        const val ATTEMPTS = 2
        val JOIN_TIMEOUT = 45.seconds
        val KNOWN_TIMEOUT = 10.seconds

        /** 1, 6 and 11. Together with the camera's own that is within Android's limit of five. */
        val USUAL_CHANNELS = listOf(2412, 2437, 2462)
    }
}
