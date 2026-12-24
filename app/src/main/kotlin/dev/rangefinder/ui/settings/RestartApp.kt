package dev.rangefinder.ui.settings

import android.content.Context
import android.content.Intent
import dev.rangefinder.link.CameraLink
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

/** Ends the camera session, then replaces this process with a fresh one on the first screen. */
internal suspend fun restartApp(context: Context, link: CameraLink) {
    withTimeoutOrNull(2.seconds) { link.closeWifi() }
    val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
    context.startActivity(Intent.makeRestartActivityTask(launcher))
    exitProcess(0)
}
