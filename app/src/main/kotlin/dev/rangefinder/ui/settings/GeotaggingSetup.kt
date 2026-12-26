package dev.rangefinder.ui.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.ui.common.PermissionState
import dev.rangefinder.ui.common.rememberPermissionState

/** The permissions geotagging needs, in the order they are asked for. */
internal enum class GeotagPermission { Location, BackgroundLocation, Notifications }

/** The first permission still to be asked for, or null when geotagging can be switched on. */
internal fun nextGeotagPermission(granted: (GeotagPermission) -> Boolean): GeotagPermission? =
    GeotagPermission.entries.firstOrNull { !granted(it) }

/** Walks through the geotagging permissions one at a time, then switches geotagging on. */
@Stable
internal class GeotaggingSetup(
    private val states: Map<GeotagPermission, PermissionState>,
    refusedState: MutableState<GeotagPermission?>,
    explainingState: MutableState<Boolean>,
    private val onAllowed: () -> Unit,
) {
    private var refused by refusedState

    /** True while the explanation that must precede the background location request is shown. */
    var explainingBackground by explainingState
        private set

    /** What the user declined, until it is granted after all. */
    val missing: GeotagPermission? get() = refused?.takeUnless(::isGranted)

    /** What keeps geotagging from running, which notifications never do. */
    val lost: GeotagPermission?
        get() = nextGeotagPermission { it == GeotagPermission.Notifications || isGranted(it) }

    fun turnOn() {
        refused = null
        askForNext()
    }

    fun requestBackground() {
        explainingBackground = false
        states.getValue(GeotagPermission.BackgroundLocation).request()
    }

    fun declineBackground() {
        explainingBackground = false
        refused = GeotagPermission.BackgroundLocation
    }

    fun onResult(permission: GeotagPermission) {
        when {
            isGranted(permission) -> askForNext()
            // Geotagging works just as well without its notification.
            permission == GeotagPermission.Notifications -> onAllowed()
            else -> refused = permission
        }
    }

    private fun askForNext() {
        when (val next = nextGeotagPermission(::isGranted)) {
            null -> onAllowed()
            GeotagPermission.BackgroundLocation -> explainingBackground = true
            else -> states.getValue(next).request()
        }
    }

    private fun isGranted(permission: GeotagPermission) = states.getValue(permission).isGranted
}

@Composable
internal fun rememberGeotaggingSetup(onAllowed: () -> Unit): GeotaggingSetup {
    // Saved: the background request leaves for a system page, and the activity may not survive that.
    val refused = rememberSaveable { mutableStateOf<GeotagPermission?>(null) }
    val explaining = rememberSaveable { mutableStateOf(false) }
    val currentOnAllowed by rememberUpdatedState(onAllowed)

    lateinit var setup: GeotaggingSetup
    val location = rememberPermissionState(LinkPermissions.location) {
        setup.onResult(GeotagPermission.Location)
    }
    val background = rememberPermissionState(backgroundPermission) {
        setup.onResult(GeotagPermission.BackgroundLocation)
    }
    val notifications = rememberPermissionState(notificationPermission) {
        setup.onResult(GeotagPermission.Notifications)
    }
    setup = remember(location, background, notifications) {
        GeotaggingSetup(
            states = mapOf(
                GeotagPermission.Location to location,
                GeotagPermission.BackgroundLocation to background,
                GeotagPermission.Notifications to notifications,
            ),
            refusedState = refused,
            explainingState = explaining,
            onAllowed = { currentOnAllowed() },
        )
    }
    return setup
}

private val backgroundPermission = listOf(LinkPermissions.backgroundLocation)
internal val notificationPermission = listOf(LinkPermissions.notifications)

/** Whether the phone's location switch is on, kept up to date. */
@Composable
internal fun rememberDeviceLocationOn(): Boolean {
    val context = LocalContext.current
    var on by remember(context) { mutableStateOf(context.isLocationOn()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                on = context.isLocationOn()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(LocationManager.MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        on = context.isLocationOn()
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

private fun Context.isLocationOn() = getSystemService(LocationManager::class.java).isLocationEnabled
