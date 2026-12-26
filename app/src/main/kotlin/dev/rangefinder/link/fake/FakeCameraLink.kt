package dev.rangefinder.link.fake

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.GeotagWait
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.PairedCamera
import dev.rangefinder.link.ShutterAction
import dev.rangefinder.link.WifiStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Socket
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Demo-mode link. Remembers nothing between launches; [startPaired] decides how it begins.
 * Wi-Fi takes as long as it was measured to take with an X100V and a Pixel 7 Pro.
 *
 * To try the unhappy paths of pairing, two more cameras turn up after the one that works: [NOT_READY] is
 * not in pairing mode, and [FAULTY] fails once with each of [PAIRING_ERRORS] before it pairs.
 */
class FakeCameraLink(
    private val connector: CameraConnector,
    private val scope: CoroutineScope,
    startPaired: Boolean,
    /** What the camera that works calls itself over Bluetooth. */
    cameraName: String = "X100V",
    /** Once paired, the camera is switched off and never found. */
    private val isAway: Boolean = false,
    /** What goes wrong with geotagging after it has worked for a while. */
    private val geotagFails: GeotagWait? = null,
) : CameraLink {
    private val demo = PairedCamera(address = "02:00:00:01:00:56", name = cameraName, model = null)
    private val _paired = MutableStateFlow(if (startPaired) demo else null)
    override val paired: StateFlow<PairedCamera?> = _paired.asStateFlow()

    private val _state = MutableStateFlow(if (startPaired) LinkState.Searching else LinkState.Unpaired)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private val geotagEnabled = MutableStateFlow(false)
    private val _geotagging = MutableStateFlow<GeotagState>(GeotagState.Off)
    override val geotagging: StateFlow<GeotagState> = _geotagging.asStateFlow()

    /** Held while the Wi-Fi link is being brought up or torn down. */
    private val wifi = Mutex()
    private var search: Job? = null
    private val remainingErrors = ArrayDeque(PAIRING_ERRORS)

    init {
        if (startPaired) startSearching()
        scope.launch { runGeotagging() }
    }

    override fun discover(): Flow<List<DiscoveredCamera>> = flow {
        emit(emptyList())
        delay(1500.milliseconds)
        val works = DiscoveredCamera(demo.address, demo.name, rssi = -52, inPairingMode = true)
        emit(listOf(works))
        delay(1500.milliseconds)
        emit(listOf(works, NOT_READY, FAULTY))
        awaitCancellation()
    }

    override suspend fun pair(camera: DiscoveredCamera) {
        if (!camera.inPairingMode) failPairing(LinkError.CameraNotInPairingMode)
        delay(2.seconds)
        if (camera.address == FAULTY.address) remainingErrors.removeFirstOrNull()?.let(::failPairing)
        _paired.value = PairedCamera(camera.address, camera.name, model = null)
        startSearching()
    }

    private fun failPairing(error: LinkError): Nothing {
        val failed = LinkState.Failed(error)
        _state.value = failed
        scope.launch {
            delay(1.seconds)
            _state.compareAndSet(failed, LinkState.Unpaired)
        }
        throw LinkException(error)
    }

    override suspend fun forget() = wifi.withLock {
        search?.cancel()
        (_state.value as? LinkState.Wifi)?.camera?.close()
        _paired.value = null
        _state.value = LinkState.Unpaired
    }

    override suspend fun openWifi(): Camera = wifi.withLock {
        (_state.value as? LinkState.Wifi)?.let {
            if (it.camera.disconnected.value == null) return it.camera
            _state.value = BLUETOOTH
        }
        if (_paired.value == null) throw LinkException(LinkError.Unknown)
        withTimeoutOrNull(SEARCH) { _state.first { it is LinkState.Bluetooth } } ?: throw LinkException(LinkError.BluetoothLost)

        try {
            _state.value = LinkState.WifiStarting(WifiStep.AskingCamera)
            delay(ASKING)
            _state.value = LinkState.WifiStarting(WifiStep.JoiningNetwork)
            delay(JOINING)
            _state.value = LinkState.WifiStarting(WifiStep.Configuring)
            val camera = connector.connect(
                sockets = { Socket() },
                params = ConnectParams(
                    clientName = "Rangefinder",
                    clientGuid = ByteArray(16),
                    viaBluetoothHandover = true,
                ),
                onStatus = { status ->
                    when (status) {
                        ConnectStatus.WaitingForCameraConfirmation ->
                            _state.value = LinkState.WifiStarting(WifiStep.WaitingForCameraConfirmation)
                        ConnectStatus.ConfiguringSession ->
                            _state.value = LinkState.WifiStarting(WifiStep.Configuring)
                        else -> Unit
                    }
                },
            )
            _state.value = LinkState.Wifi(camera)
            fallBackWhenDisconnected(camera)
            camera
        } finally {
            // Failed or cancelled part-way: the Bluetooth link is still there.
            if (_state.value is LinkState.WifiStarting) _state.value = BLUETOOTH
        }
    }

    override suspend fun closeWifi() = wifi.withLock {
        (_state.value as? LinkState.Wifi)?.let {
            it.camera.close()
            _state.value = BLUETOOTH
        }
        Unit
    }

    override suspend fun bluetoothShutter(action: ShutterAction) {
        if (!_state.value.isLinkUp()) throw LinkException(LinkError.BluetoothLost)
        delay(80.milliseconds)
    }

    override suspend fun setGeotagging(enabled: Boolean) {
        geotagEnabled.value = enabled
    }

    private fun startSearching() {
        search?.cancel()
        _state.value = LinkState.Searching
        if (isAway) return
        search = scope.launch {
            delay(1200.milliseconds)
            _state.value = BLUETOOTH
        }
    }

    override fun search() {
        if (_state.value is LinkState.Searching) startSearching()
    }

    private fun fallBackWhenDisconnected(camera: Camera) {
        scope.launch {
            camera.disconnected.first { it != null }
            _state.compareAndSet(LinkState.Wifi(camera), BLUETOOTH)
        }
    }

    private suspend fun runGeotagging() {
        val reason = _state.map {
            when {
                !it.isLinkUp() -> GeotagWait.Camera
                // One that is to fail does so on the screen as well, where the demo camera soon has Wi-Fi.
                it is LinkState.Bluetooth || geotagFails != null -> GeotagWait.Request
                else -> GeotagWait.Wifi
            }
        }.distinctUntilChanged()
        var lastSync: Long? = null
        combine(geotagEnabled, reason, ::Pair).collectLatest { (enabled, reason) ->
            fun waits(reason: GeotagWait) {
                _geotagging.value = GeotagState.Waiting(reason, System.currentTimeMillis(), lastSync)
            }
            if (!enabled) {
                _geotagging.value = GeotagState.Off
                return@collectLatest
            }
            waits(reason)
            if (reason != GeotagWait.Request) return@collectLatest
            delay(1500.milliseconds)
            repeat(if (geotagFails == null) Int.MAX_VALUE else 2) {
                lastSync = System.currentTimeMillis().also { _geotagging.value = GeotagState.Active(it) }
                delay(10.seconds)
            }
            geotagFails?.let(::waits)
        }
    }

    private fun LinkState.isLinkUp() =
        this is LinkState.Bluetooth || this is LinkState.WifiStarting || this is LinkState.Wifi

    companion object {
        /** 1.4 s until the camera is asked, and 5.7 s until its access point is up. */
        private val ASKING = 7100.milliseconds
        private val JOINING = 7400.milliseconds
        private val SEARCH = 15.seconds
        private val BLUETOOTH = LinkState.Bluetooth(batteryPercent = 78)

        val NOT_READY = DiscoveredCamera("02:00:00:01:00:57", "Demo: not ready", rssi = -71, inPairingMode = false)
        val FAULTY = DiscoveredCamera("02:00:00:01:00:58", "Demo: faulty", rssi = -88, inPairingMode = true)
        val PAIRING_ERRORS = listOf(
            LinkError.PairingRejected,
            LinkError.BluetoothLost,
            LinkError.CameraBusy,
            LinkError.Timeout,
        )
    }
}
