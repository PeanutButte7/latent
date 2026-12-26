package dev.rangefinder.link.real

import android.content.Context
import android.os.Build
import android.provider.Settings
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The link to a real camera. [LinkEngine] has the behaviour; this gives it Android's Bluetooth,
 * Wi-Fi, location and storage, and keeps [GeotagService] running while it is needed.
 *
 * @param scope must run on the main thread and live as long as the process.
 * @param visible whether the app is on screen.
 */
class RealCameraLink private constructor(
    private val context: Context,
    scope: CoroutineScope,
    diagnostics: DiagnosticsLog,
    visible: StateFlow<Boolean>,
    access: AndroidAccess,
    private val engine: LinkEngine,
) : CameraLink by engine {

    constructor(
        context: Context,
        scope: CoroutineScope,
        connector: CameraConnector,
        diagnostics: DiagnosticsLog,
        visible: StateFlow<Boolean>,
    ) : this(context.applicationContext, scope, connector, diagnostics, visible, AndroidAccess(context))

    private constructor(
        context: Context,
        scope: CoroutineScope,
        connector: CameraConnector,
        diagnostics: DiagnosticsLog,
        visible: StateFlow<Boolean>,
        access: AndroidAccess,
    ) : this(
        context,
        scope,
        diagnostics,
        visible,
        access,
        LinkEngine(
            scope = scope,
            radio = AndroidBleRadio(context, scope, access, diagnostics::log),
            wifi = AndroidWifiJoiner(context, diagnostics::log),
            location = AndroidLocationSource(context, access, visible, diagnostics::log),
            store = PreferencesPairingStore(context),
            connector = connector,
            phoneName = phoneName(context),
            log = diagnostics::log,
            wantsReconnect = visible::value,
        ),
    )

    /** Whether geotagging has to go on without the app on screen. */
    internal val geotagServiceNeeded: Flow<Boolean> =
        combine(engine.geotagEnabled, engine.paired) { enabled, paired -> enabled && paired != null }
            .distinctUntilChanged()

    init {
        scope.launch { visible.collect { if (it) engine.hurry() } }
        // Also on every return to the app: Android refuses to start the service from the
        // background, and a location permission granted meanwhile changes its type.
        scope.launch {
            combine(geotagServiceNeeded, access.changes, ::Pair).collect { (needed, _) ->
                if (!needed) return@collect
                try {
                    GeotagService.start(this@RealCameraLink.context, access.location, visible.value)
                } catch (e: IllegalStateException) {
                    diagnostics.log("geo", "Service not started: ${e.message}")
                    GeotagService.onRefused()
                }
            }
        }
    }

    private companion object {
        fun phoneName(context: Context): String =
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
                ?: Build.MODEL
    }
}
