package dev.latent.ui.home

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.latent.LocalAppGraph
import dev.latent.link.LinkPermissions
import dev.latent.ui.common.hasPermission
import dev.latent.ui.common.openSystemPage
import dev.latent.ui.common.rememberWifiSwitch

/** Carries out what a [ConnectionStatus] offers, asking for the permissions it takes. */
@SuppressLint("MissingPermission") // Turning Bluetooth on is only offered once its permission is granted.
@Composable
internal fun rememberStatusActions(model: HomeViewModel): (StatusAction) -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val camera = LocalAppGraph.current.media.camera
    fun mayJoinWifi() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || context.hasPermission(LinkPermissions.nearbyWifi)
    val wifiPermission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { granted ->
        if (mayJoinWifi()) {
            model.connect()
        } else if (granted.isNotEmpty()) { // Empty if the request was interrupted, which is no answer.
            model.onWifiPermissionDenied()
            activity?.openSettingsIfDeniedForGood(granted)
        }
    }
    LifecycleResumeEffect(model) {
        if (mayJoinWifi()) model.onWifiPermissionGranted()
        onPauseOrDispose {}
    }
    val bluetoothPermission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { granted ->
        activity?.openSettingsIfDeniedForGood(granted)
    }
    val connect = {
        if (mayJoinWifi()) model.connect() else wifiPermission.launch(arrayOf(LinkPermissions.nearbyWifi))
    }
    val turnOnWifi = rememberWifiSwitch(connect)
    return { action ->
        when (action) {
            StatusAction.Connect, StatusAction.Retry -> connect()
            StatusAction.Search -> if (mayJoinWifi()) model.connect() else model.search()
            StatusAction.CancelConnecting -> model.cancelConnecting()
            StatusAction.Disconnect -> model.disconnect()
            StatusAction.AllowNearbyDevices -> bluetoothPermission.launch(LinkPermissions.bluetooth.toTypedArray())
            StatusAction.TurnOnBluetooth ->
                context.open(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), Settings.ACTION_BLUETOOTH_SETTINGS)
            StatusAction.TurnOnWifi -> turnOnWifi()
            StatusAction.TurnOnLocation ->
                context.open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), Settings.ACTION_SETTINGS)
            StatusAction.ReopenGallery -> camera.retry()
        }
    }
}

/** After a second refusal the system no longer asks, and only its settings page can help. */
private fun Activity.openSettingsIfDeniedForGood(granted: Map<String, Boolean>) {
    val denied = granted.filterValues { !it }.keys
    if (denied.isNotEmpty() && denied.none { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }) {
        open(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            Settings.ACTION_SETTINGS,
        )
    }
}

private fun Context.open(intent: Intent, fallback: String) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        openSystemPage(fallback)
    } catch (_: SecurityException) {
        openSystemPage(fallback)
    }
}
