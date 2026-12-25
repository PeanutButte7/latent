package dev.rangefinder.link.real

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class AndroidLocationSource(
    context: Context,
    scope: CoroutineScope,
    private val access: AndroidAccess,
    private val log: LinkLog,
) : LocationSource {
    private val manager by lazy { context.getSystemService(LocationManager::class.java) }

    private val _permitted = MutableStateFlow(access.location)
    override val permitted: StateFlow<Boolean> = _permitted.asStateFlow()

    init {
        scope.launch { access.changes.collect { _permitted.value = access.location } }
    }

    @SuppressLint("MissingPermission")
    override fun fixes(interval: Duration): Flow<GeoFix> = callbackFlow {
        // An explicit object: older versions call methods that a lambda does not implement.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(location.toGeoFix())
            }

            override fun onProviderDisabled(provider: String) = log.log(TAG, "Location is off")
            override fun onProviderEnabled(provider: String) = log.log(TAG, "Location is on")
        }
        // The camera may ask more often than is worth spending battery on; it then gets the last fix.
        val pace = maxOf(interval, MIN_INTERVAL)
        val request = LocationRequest.Builder(pace.inWholeMilliseconds)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .build()
        val provider = if (manager.hasProvider(LocationManager.FUSED_PROVIDER)) {
            LocationManager.FUSED_PROVIDER
        } else {
            LocationManager.GPS_PROVIDER
        }
        try {
            manager.getLastKnownLocation(provider)?.let { trySend(it.toGeoFix()) }
            manager.requestLocationUpdates(provider, request, Runnable::run, listener)
            log.log(TAG, "Listening to $provider every $pace")
        } catch (e: SecurityException) {
            log.log(TAG, "Location refused: ${e.message}")
        } catch (e: IllegalArgumentException) {
            log.log(TAG, "No provider $provider: ${e.message}")
        }
        awaitClose {
            manager.removeUpdates(listener)
            log.log(TAG, "Stopped listening for locations")
        }
    }

    private fun Location.toGeoFix() =
        GeoFix(latitude, longitude, if (hasAltitude()) altitude else null, time)

    private companion object {
        const val TAG = "geo"
        val MIN_INTERVAL = 30.seconds
    }
}
