package dev.rangefinder.link.real

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** The phone's location through the platform's own [LocationManager]. Holds no wake lock and no standing request. */
internal class AndroidLocationSource(
    private val context: Context,
    private val permissions: AndroidAccess,
    visible: StateFlow<Boolean>,
    private val log: LinkLog,
) : LocationSource {
    private val manager by lazy { context.getSystemService(LocationManager::class.java) }
    private val sensors by lazy { context.getSystemService(SensorManager::class.java) }
    private val motionSensor by lazy { sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) }

    /** The phone's switch for location. Android tells of every change. */
    private val switchedOn: Flow<Boolean> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                trySend(manager.isLocationEnabled)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(LocationManager.MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        trySend(manager.isLocationEnabled)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override val access: Flow<LocationAccess> =
        combine(permissions.changes, switchedOn, visible, GeotagService.running) { _, on, isVisible, service ->
            locationAccess(permissions.location, permissions.backgroundLocation, on, isVisible, service)
        }.distinctUntilChanged()

    override val hasCoarse get() = manager.hasProvider(LocationManager.FUSED_PROVIDER)

    private val provider get() = if (hasCoarse) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER

    @SuppressLint("MissingPermission")
    override fun last(): GeoFix? = orNull { manager.getLastKnownLocation(provider)?.toGeoFix() }

    // UNVERIFIED: how long the satellites need on the phone, and whether 30 s are enough for a first
    // location outdoors. Look for "Looked with satellites for ... ms".
    @SuppressLint("MissingPermission")
    override suspend fun current(precise: Boolean): GeoFix? = suspendCancellableCoroutine { waiting ->
        val request = LocationRequest.Builder(0)
            .setQuality(
                if (precise) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY,
            )
            .setDurationMillis(LONGEST_MILLIS)
            .build()
        val stop = CancellationSignal()
        waiting.invokeOnCancellation { stop.cancel() }
        val asked = orNull {
            manager.getCurrentLocation(provider, request, stop, Runnable::run) { waiting.resume(it?.toGeoFix()) }
        }
        if (asked == null) waiting.resume(null)
    }

    // UNVERIFIED: that this sensor fires within some seconds of walking off. Put the phone down for two
    // minutes and walk: "The phone is moving" should come soon.
    override suspend fun awaitMovement() {
        val sensor = motionSensor ?: return
        suspendCancellableCoroutine { waiting ->
            val listener = object : TriggerEventListener() {
                override fun onTrigger(event: TriggerEvent) {
                    if (!waiting.isActive) return
                    log.log(TAG, "The phone is moving")
                    waiting.resume(Unit)
                }
            }
            waiting.invokeOnCancellation { sensors.cancelTriggerSensor(listener, sensor) }
            if (!sensors.requestTriggerSensor(listener, sensor)) waiting.resume(Unit)
        }
    }

    private fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (e: SecurityException) {
        log.log(TAG, "Location refused: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        log.log(TAG, "No provider $provider: ${e.message}")
        null
    }

    private fun Location.toGeoFix() = GeoFix(
        latitude, longitude, if (hasAltitude()) altitude else null, time,
        accuracyMeters = if (hasAccuracy()) accuracy else null,
        measuredMillis = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000,
    )

    private companion object {
        const val TAG = "geo"

        /** Android does not look for longer than this for a single location. */
        const val LONGEST_MILLIS = 30_000L
    }
}

/** How [GeotagService] is doing. */
internal enum class ServiceStatus {
    Stopped,

    /** Android did not let it start in the background. */
    Refused,

    /** Keeps the app alive, but gives it no access to the location. */
    WithoutLocation,
    WithLocation,
}

internal fun locationAccess(
    permitted: Boolean,
    permittedInBackground: Boolean,
    switchedOn: Boolean,
    visible: Boolean,
    service: ServiceStatus,
): LocationAccess = when {
    !permitted -> LocationAccess.NoPermission
    !switchedOn -> LocationAccess.SwitchedOff
    visible -> LocationAccess.Available
    service == ServiceStatus.Refused -> LocationAccess.NoService
    permittedInBackground || service == ServiceStatus.WithLocation -> LocationAccess.Available
    else -> LocationAccess.NotInBackground
}
