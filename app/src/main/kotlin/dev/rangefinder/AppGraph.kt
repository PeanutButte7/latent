package dev.rangefinder

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.staticCompositionLocalOf
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.camera.fake.FakeLiveView
import dev.rangefinder.camera.fake.FakeOriginals
import dev.rangefinder.camera.fuji.FujiCameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.ConnectProgress
import dev.rangefinder.link.GeotagWait
import dev.rangefinder.link.GeotagWarnings
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.PreferencesConnectHistory
import dev.rangefinder.link.WifiKeeper
import dev.rangefinder.link.fake.AndroidJpegEncoder
import dev.rangefinder.link.fake.DemoPhotos
import java.io.File
import java.io.IOException
import dev.rangefinder.link.fake.FakeCameraLink
import dev.rangefinder.link.real.AndroidReleaseAlarm
import dev.rangefinder.link.real.RealCameraLink
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.MediaGraph
import dev.rangefinder.settings.AppSettings
import dev.rangefinder.ui.common.HERO_ASSETS
import dev.rangefinder.ui.common.RosterCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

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
    private val switches = DevSwitches(appContext.filesDir)

    /** Lives as long as the process. For work that must outlast a screen, such as imports. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = AppSettings(appContext)

    /** Without the 3D model on Home, to measure what it costs. */
    val showsHero = !switches.isOn("no-hero")

    /**
     * The cameras there is a 3D model of, in the order of the roster: whichever files are in the app. Null for the few
     * milliseconds it takes to look, which begins with the process and is over before the first screen.
     */
    val heroCameras: StateFlow<List<RosterCamera>?> = flow {
        emit(
            try {
                RosterCamera.among(appContext.assets.list(HERO_ASSETS).orEmpty().asList())
            } catch (_: IOException) {
                emptyList()
            },
        )
    }.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)

    /** Link and protocol trace for troubleshooting; shared from Settings. */
    val diagnostics = DiagnosticsLog()

    private val timing: (String) -> Unit = { diagnostics.log("timing", it) }

    /** Of a start, what [logStart] has reported. */
    private val startLogged = HashSet<String>()

    /** Says once per process how long after its start [what] was there. Call from the main thread. */
    fun logStart(what: String) {
        if (!startLogged.add(what)) return
        timing("start: $what ${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} ms after the process began")
    }

    private val realConnector: CameraConnector =
        realConnector ?: FujiCameraConnector(log = { diagnostics.log("ptp", it) }, timing = timing)

    private val foreground = AppForeground(appContext as Application) { diagnostics.log("app", it) }

    val link: CameraLink =
        if (demoMode ?: readDemoMode()) createFakeLink() else createRealLink()

    /** How far along connecting is, for whichever screen shows it. */
    val connectProgress = ConnectProgress(link, PreferencesConnectHistory(appContext), scope, timing = timing)

    /** How many more photos fit on the card, as Remote last heard on this connection. Null if it was not open. */
    val shotsRemaining: StateFlow<Int?> get() = _shotsRemaining
    private val _shotsRemaining = MutableStateFlow<Int?>(null)

    fun setShotsRemaining(shots: Int) {
        if (link.state.value is LinkState.Wifi) _shotsRemaining.value = shots
    }

    /**
     * The camera's battery as it last said over Bluetooth. Over Wi-Fi it does not say, but it is still the
     * same battery. Kept here and not by a screen, since the camera may say it before any screen is up.
     */
    val battery: StateFlow<Int?> get() = _battery
    private val _battery = MutableStateFlow<Int?>(null)

    init {
        scope.launch { settings.geotagging.collect { link.setGeotagging(it) } }
        scope.launch {
            link.state.collect { state ->
                when (state) {
                    is LinkState.Bluetooth -> state.batteryPercent?.let { _battery.value = it }
                    LinkState.Unpaired, LinkState.Searching, is LinkState.Blocked -> _battery.value = null
                    else -> Unit
                }
            }
        }
        scope.launch { link.state.collect { if (it !is LinkState.Wifi) _shotsRemaining.value = null } }
    }

    internal val geotagWarnings = GeotagWarnings(
        context = appContext,
        states = link.geotagging,
        enabled = settings.geotagWarning,
        scope = scope,
        log = { diagnostics.log("geo", it) },
    )

    private fun readDemoMode(): Boolean {
        if (switches.isOn("demo")) return true
        return settings.demoMode.value
    }

    /** Photos on the camera and on the phone, and importing from one to the other. */
    val media = MediaGraph(appContext, link, diagnostics, scope)

    val wifiKeeper = WifiKeeper(
        link = link,
        visible = foreground.visible,
        enabled = settings.autoConnectWifi,
        busy = media.imports.phase.map { it == ImportPhase.Running }.stateIn(scope, SharingStarted.Eagerly, false),
        permitted = ::mayJoinWifi,
        alarm = AndroidReleaseAlarm(appContext, scope),
        scope = scope,
        log = { diagnostics.log("wifi", it) },
    )

    /** Left alone, the camera would stay in Wi-Fi mode, draining its battery and deaf to Bluetooth. */
    fun onAppClosed() {
        scope.launch { wifiKeeper.appClosed() }
    }

    private fun mayJoinWifi() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        appContext.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

    private fun createFakeLink(): CameraLink = FakeCameraLink(
        connector = FakeCameraConnector(
            AndroidJpegEncoder,
            // As many photos as the real card held when it was measured.
            itemCount = if (switches.isOn("demo-full")) 1631 else 240,
            turnEvery = 20.seconds,
            // With the switch on, only its photos show how the camera is held.
            reportsTurns = !switches.isOn("demo-photos-tell"),
            // To measure the viewfinder at a high frame rate.
            liveView = (if (switches.isOn("demo-fast")) FakeLiveView.Fast else FakeLiveView())
                // About what an X100V needs until it offers the preview.
                .copy(pauseAfterPhoto = 850.milliseconds),
            // Each file's info says which way up it belongs.
            infoTellsOrientation = switches.isOn("demo-info-tells"),
            originals = demoOriginals(),
            // Real photos, if somebody pushed some: `adb push photos/. <external files>/demo-photos/`.
            pictures = DemoPhotos { File(appContext.getExternalFilesDir(null), "demo-photos") },
        ),
        scope = scope,
        // To measure a start with a library that was there before.
        startPaired = switches.isOn("demo-paired"),
        cameraName = switches.text("demo-model")?.takeIf { it != "0" } ?: "X100V",
        // To look at Home without a connection.
        isAway = switches.isOn("demo-away"),
        geotagFails = geotagFailure(),
    )

    /**
     * For measuring imports: `demo-originals` holds bytes per second and the size of a photo, such as
     * "2000000 20000000". 0 bytes per second is as fast as the phone takes them.
     */
    private fun demoOriginals(): FakeOriginals {
        val (rate, size) = switches.text("demo-originals")?.split(' ') ?: return FakeOriginals()
        return FakeOriginals(rate.toInt().takeIf { it > 0 }, size.toLong())
    }

    private fun geotagFailure(): GeotagWait? = when (switches.text("demo-geotag-fails")) {
        "off" -> GeotagWait.LocationOff
        "permission" -> GeotagWait.LocationPermission
        "background" -> GeotagWait.Background
        "service" -> GeotagWait.Service
        "refused" -> GeotagWait.Refused
        null, "0" -> null
        else -> GeotagWait.Fix
    }

    private fun createRealLink(): CameraLink = RealCameraLink(
        context = appContext,
        scope = scope,
        connector = realConnector,
        diagnostics = diagnostics,
        visible = foreground.visible,
    )
}

val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("LocalAppGraph is not provided") }
