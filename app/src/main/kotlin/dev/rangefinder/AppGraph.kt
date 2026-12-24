package dev.rangefinder

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.fake.AndroidJpegEncoder
import dev.rangefinder.link.fake.FakeCameraLink
import dev.rangefinder.media.MediaGraph
import dev.rangefinder.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide dependencies, created once by [RangefinderApp].
 *
 * In composables use [LocalAppGraph]; in services and receivers use
 * `(applicationContext as RangefinderApp).graph`.
 *
 * @param demoMode uses the in-memory camera instead of a real one. [AppSettings.demoMode] is
 * stored but not read here yet: until the real link exists, turning it off could only crash.
 */
class AppGraph(
    context: Context,
    demoMode: Boolean = BuildConfig.DEBUG,
) {
    private val appContext: Context = context.applicationContext

    /** Lives as long as the process. For work that must outlast a screen, such as imports. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = AppSettings(appContext)

    /** Link and protocol trace for troubleshooting; shared from Settings. */
    val diagnostics = DiagnosticsLog()

    val link: CameraLink = if (demoMode) createFakeLink() else createRealLink()

    /** Photos on the camera and on the phone, and importing from one to the other. */
    val media = MediaGraph(appContext, link, settings, diagnostics, scope)

    private fun createFakeLink(): CameraLink = FakeCameraLink(
        connector = FakeCameraConnector(AndroidJpegEncoder),
        scope = scope,
        startPaired = false,
    )

    /**
     * REAL LINK HOOK. Return `dev.rangefinder.link.real.RealCameraLink` here, then choose
     * [demoMode] from [AppSettings.demoMode] in [RangefinderApp].
     *
     * [CameraLink.paired] must already hold the stored pairing when this returns: the start
     * destination is decided from its value on the first frame.
     */
    private fun createRealLink(): CameraLink = TODO("real link")
}

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("LocalAppGraph is not provided") }
