package dev.rangefinder

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.camera.SocketProvider
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.fake.AndroidJpegEncoder
import dev.rangefinder.link.fake.FakeCameraLink
import dev.rangefinder.link.real.RealCameraLink
import dev.rangefinder.settings.AppSettings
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
 * @param realConnector speaks the camera's Wi-Fi protocol. Not used in demo mode.
 * @param demoMode uses the in-memory camera instead of a real one. By default whatever
 * [AppSettings.demoMode] says when the process starts.
 */
class AppGraph(
    context: Context,
    private val realConnector: CameraConnector = ProtocolNotMergedConnector,
    demoMode: Boolean? = null,
) {
    private val appContext: Context = context.applicationContext

    /** Lives as long as the process. For work that must outlast a screen, such as imports. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = AppSettings(appContext)

    /** Link and protocol trace for troubleshooting; shared from Settings. */
    val diagnostics = DiagnosticsLog()

    val link: CameraLink =
        if (demoMode ?: readDemoMode()) createFakeLink() else createRealLink()

    init {
        scope.launch { settings.geotagging.collect { link.setGeotagging(it) } }
    }

    /** Blocks briefly: the start screen depends on which link there is. */
    private fun readDemoMode(): Boolean = runBlocking { settings.demoMode.first() }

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

/** Placeholder until the Wi-Fi protocol is merged; then pass its connector to [AppGraph]. */
private object ProtocolNotMergedConnector : CameraConnector {
    override suspend fun connect(
        sockets: SocketProvider,
        params: ConnectParams,
        onStatus: (ConnectStatus) -> Unit,
    ): Camera = throw CameraException.Unsupported("protocol not merged yet")
}

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("LocalAppGraph is not provided") }
