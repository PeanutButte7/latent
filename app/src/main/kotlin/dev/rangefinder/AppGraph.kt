package dev.rangefinder

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.camera.fuji.FujiCameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.fake.AndroidJpegEncoder
import dev.rangefinder.link.fake.FakeCameraLink
import dev.rangefinder.link.real.RealCameraLink
import dev.rangefinder.media.MediaGraph
import dev.rangefinder.settings.AppSettings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Process-wide dependencies, created once by [RangefinderApp].
 *
 * In composables use [LocalAppGraph]; in services and receivers use
 * `(applicationContext as RangefinderApp).graph`.
 *
 * @param realConnector overrides the camera Wi-Fi protocol implementation; for tests.
 * @param demoMode uses the in-memory camera instead of a real one. By default whatever
 * [AppSettings.demoMode] says when the process starts.
 */
class AppGraph(
    context: Context,
    realConnector: CameraConnector? = null,
    demoMode: Boolean? = null,
) {
    private val appContext: Context = context.applicationContext

    /** Lives as long as the process. For work that must outlast a screen, such as imports. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = AppSettings(appContext)

    /** Link and protocol trace for troubleshooting; shared from Settings. */
    val diagnostics = DiagnosticsLog()

    private val realConnector: CameraConnector =
        realConnector ?: FujiCameraConnector { diagnostics.log("ptp", it) }

    val link: CameraLink =
        if (demoMode ?: readDemoMode()) createFakeLink() else createRealLink()

    init {
        scope.launch { settings.geotagging.collect { link.setGeotagging(it) } }
    }

    /** Blocks briefly: the start screen depends on which link there is. */
    private fun readDemoMode(): Boolean {
        // Debug builds only: `adb shell run-as dev.rangefinder touch files/demo` forces the demo
        // camera, so the app can be driven on an emulator that has no Bluetooth.
        if (BuildConfig.DEBUG && File(appContext.filesDir, "demo").exists()) return true
        return runBlocking { settings.demoMode.first() }
    }

    /** Photos on the camera and on the phone, and importing from one to the other. */
    val media = MediaGraph(appContext, link, settings, diagnostics, scope)

    private fun createFakeLink(): CameraLink = FakeCameraLink(
        connector = FakeCameraConnector(AndroidJpegEncoder),
        scope = scope,
        startPaired = false,
    )

    private fun createRealLink(): CameraLink = RealCameraLink(
        context = appContext,
        scope = scope,
        connector = realConnector,
        diagnostics = diagnostics,
    )
}

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("LocalAppGraph is not provided") }
