package dev.rangefinder

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app is on screen. A system dialog over it, such as the one for joining the camera's
 * Wi-Fi, does not count as leaving; [log] tells when one came and went.
 */
class AppForeground(app: Application, private val log: (String) -> Unit) {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private var started = 0

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
                if (_visible.value) return
                log("on screen")
                _visible.value = true
            }

            override fun onActivityStopped(activity: Activity) {
                started--
                if (started > 0 || activity.isChangingConfigurations) return
                log("off screen")
                _visible.value = false
            }

            override fun onActivityResumed(activity: Activity) = log("in front")
            override fun onActivityPaused(activity: Activity) = log("covered or leaving")
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
