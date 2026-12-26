package dev.rangefinder.ui.common

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect

enum class PermissionStatus {
    Granted,

    /** Not granted; [PermissionState.request] can still show the system dialog. */
    Denied,

    /** The system no longer asks. Only [PermissionState.openAppSettings] helps. */
    PermanentlyDenied,
}

/**
 * State of one group of runtime permissions that are requested together. Create it with
 * [rememberPermissionState]. Permissions the running Android version does not have count as granted.
 */
@Stable
class PermissionState internal constructor(
    val permissions: List<String>,
    private val context: Context,
    private val activity: Activity?,
) {
    private val history = context.getSharedPreferences("permission_requests", Context.MODE_PRIVATE)

    var status by mutableStateOf(readStatus())
        private set

    val isGranted get() = status == PermissionStatus.Granted

    internal var launch: (Array<String>) -> Unit = {}

    /**
     * Shows the system dialog, or returns at once with the unchanged status when the system no
     * longer asks. The outcome arrives in `onResult` of [rememberPermissionState].
     */
    fun request() {
        launch(permissions.filter(::existsOnThisAndroid).toTypedArray())
    }

    fun openAppSettings() = context.openAppSettings()

    internal fun refresh() {
        status = readStatus()
    }

    internal fun onRequestFinished() {
        history.edit {
            missing().forEach { permission ->
                val before = lastRefusal(permission)
                putString(permission, refusalAfterRequest(before, canExplain(permission)).name)
            }
        }
        refresh()
    }

    private fun readStatus(): PermissionStatus {
        val missing = missing()
        return when {
            missing.isEmpty() -> PermissionStatus.Granted
            missing.any { lastRefusal(it) == Refusal.Final && !canExplain(it) } ->
                PermissionStatus.PermanentlyDenied
            else -> PermissionStatus.Denied
        }
    }

    private fun missing() = permissions.filter { existsOnThisAndroid(it) && !context.hasPermission(it) }

    private fun canExplain(permission: String) =
        activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)

    private fun lastRefusal(permission: String): Refusal? =
        history.getString(permission, null)?.let { name -> Refusal.entries.find { it.name == name } }
}

/**
 * @param permissions requested together in one go. Must not change between recompositions.
 * @param onResult called after each [PermissionState.request], with the new status.
 */
@Composable
fun rememberPermissionState(
    permissions: List<String>,
    onResult: (PermissionStatus) -> Unit = {},
): PermissionState {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val state = remember(permissions, context, activity) { PermissionState(permissions, context, activity) }
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        state.onRequestFinished()
        currentOnResult(state.status)
    }
    state.launch = launcher::launch
    // The user may come back from the system settings page.
    LifecycleResumeEffect(state) {
        state.refresh()
        onPauseOrDispose {}
    }
    return state
}

fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Opens this app's page in the system settings, where every permission can be changed. */
fun Context.openAppSettings() {
    openSystemPage(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
}

/** Opens a system settings page. Does nothing on a phone that lacks it. */
fun Context.openSystemPage(action: String, data: Uri? = null) {
    try {
        startActivity(Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Nothing better to offer.
    }
}

internal enum class Refusal { AskAgain, Final }

/**
 * Android does not say "don't ask again" directly. After a refusal it wants an explanation shown
 * ([canExplain]); once refused for good it does not. Closing the very first dialog without an
 * answer looks the same as refused for good, so that one time still counts as [Refusal.AskAgain].
 */
internal fun refusalAfterRequest(before: Refusal?, canExplain: Boolean): Refusal =
    if (canExplain || before == null) Refusal.AskAgain else Refusal.Final

private fun existsOnThisAndroid(permission: String): Boolean = when (permission) {
    Manifest.permission.NEARBY_WIFI_DEVICES,
    Manifest.permission.POST_NOTIFICATIONS,
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    // Exists, but is never granted to an app for a recent Android.
    Manifest.permission.READ_EXTERNAL_STORAGE -> Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    else -> true
}
