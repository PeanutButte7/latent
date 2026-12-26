package dev.rangefinder.link.real

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import dev.rangefinder.link.LinkPermissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Runtime permissions. Android does not announce grants, but every way to give one takes the user
 * away from the activity and back, so [changes] ticks whenever an activity resumes.
 */
internal class AndroidAccess(private val context: Context) {
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    val bluetooth get() = LinkPermissions.bluetooth.all(::granted)

    /** Precise only: Android moves an approximate location by a kilometre or two, which is no use in a photo. */
    val location get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    val backgroundLocation get() = granted(LinkPermissions.backgroundLocation)

    init {
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) = recheck()
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    fun recheck() = _changes.update { it + 1 }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
