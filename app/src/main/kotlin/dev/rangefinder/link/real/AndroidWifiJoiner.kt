// Android specifics learned from Fudge (WiFi.kt).
package dev.rangefinder.link.real

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Joins the camera's access point next to the phone's normal networks, which stay the default. */
internal class AndroidWifiJoiner(context: Context, private val log: LinkLog) : WifiJoiner {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)

    override suspend fun join(accessPoint: AccessPoint): WifiLease {
        if (!wifi.isWifiEnabled) {
            log.log(TAG, "The phone's Wi-Fi is off")
            throw LinkException(LinkError.WifiJoinFailed)
        }
        val request = try {
            request(accessPoint)
        } catch (e: IllegalArgumentException) {
            throw LinkException(LinkError.WifiJoinFailed, e)
        }
        var attempt = 1
        while (true) {
            val connection = Connection(request)
            try {
                connection.await()
                return connection
            } catch (e: Throwable) {
                connection.release()
                val retry = connection.isTransient && attempt++ < ATTEMPTS
                if (e !is LinkException || !retry) throw e
                log.log(TAG, "Trying to join again")
                delay(1.seconds)
            }
        }
    }

    private fun request(accessPoint: AccessPoint): NetworkRequest {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(accessPoint.ssid)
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

    private inner class Connection(private val request: NetworkRequest) :
        ConnectivityManager.NetworkCallback(), WifiLease {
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

        /** Whether the failure is the kind that a fresh access point often recovers from. */
        val isTransient get() = failure.isTransient

        suspend fun await() {
            failure.listen()
            log.log(TAG, "Requesting the network")
            try {
                connectivity.requestNetwork(request, this)
            } catch (e: SecurityException) {
                throw LinkException(LinkError.WifiJoinFailed, e)
            }
            // Android's own dialog gives up after about 30 seconds and does not always say so.
            withTimeoutOrNull(JOIN_TIMEOUT) { network.await() }?.let { return }
            if (!network.isCompleted) {
                log.log(TAG, "Joining timed out")
                throw LinkException(LinkError.WifiJoinFailed)
            }
            // The reason comes on another thread and may be a little late.
            delay(300.milliseconds)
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
        @Volatile
        var code: Int? = null
            private set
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
    }
}
