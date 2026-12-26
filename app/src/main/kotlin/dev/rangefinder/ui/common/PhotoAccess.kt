package dev.rangefinder.ui.common

import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rangefinder.R

/** How many of the phone's photos the app may see besides those it saved itself. */
enum class PhotoAccess {
    All,

    /** Those the user picked, since Android 14. Not enough: a photo of the camera that was not picked would pass for new. */
    Selected,
    None,
}

internal fun photoAccess(sdk: Int, isGranted: (permission: String) -> Boolean): PhotoAccess = when {
    sdk < Build.VERSION_CODES.TIRAMISU ->
        if (isGranted(Manifest.permission.READ_EXTERNAL_STORAGE)) PhotoAccess.All else PhotoAccess.None
    isGranted(Manifest.permission.READ_MEDIA_IMAGES) && isGranted(Manifest.permission.READ_MEDIA_VIDEO) -> PhotoAccess.All
    sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ->
        PhotoAccess.Selected
    else -> PhotoAccess.None
}

/** What to say about [access] and what the button beside it is called. Null if all is well. */
internal class PhotoAccessNotice(val text: Int, val action: Int)

internal fun photoAccessNotice(access: PhotoAccess, asks: Boolean): PhotoAccessNotice? = when (access) {
    PhotoAccess.All -> null
    PhotoAccess.Selected -> PhotoAccessNotice(
        R.string.library_access_selected, if (asks) R.string.library_access_allow_all else R.string.library_access_settings,
    )
    PhotoAccess.None -> PhotoAccessNotice(
        R.string.library_access_none, if (asks) R.string.library_access_allow else R.string.library_access_settings,
    )
}

internal class PhotoAccessState(val access: PhotoAccess, private val permission: PermissionState) {
    val notice = photoAccessNotice(access, asks = permission.status != PermissionStatus.PermanentlyDenied)

    /** Asks for all photos, or opens the system's settings once Android does not ask any more. */
    fun request() =
        if (permission.status == PermissionStatus.PermanentlyDenied) permission.openAppSettings() else permission.request()
}

/** Never asks by itself. */
@Composable
internal fun rememberPhotoAccess(): PhotoAccessState {
    val context = LocalContext.current
    val permission = rememberPermissionState(photoPermissions)
    fun read() = photoAccess(Build.VERSION.SDK_INT, context::hasPermission)
    var access by remember { mutableStateOf(read()) }
    // Both the system's question and its settings page pause the app.
    LifecycleResumeEffect(context) {
        access = read()
        onPauseOrDispose {}
    }
    val status = permission.status
    return remember(access, permission, status) { PhotoAccessState(access, permission) }
}

/** Android puts them into one question. Those a version does not know are left out by [PermissionState]. */
@SuppressLint("InlinedApi")
private val photoPermissions = listOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    Manifest.permission.READ_EXTERNAL_STORAGE,
)
