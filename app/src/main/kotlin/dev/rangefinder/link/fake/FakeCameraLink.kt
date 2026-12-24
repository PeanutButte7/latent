package dev.rangefinder.link.fake

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.LinkError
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
import java.net.Socket
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Demo-mode link. Remembers nothing between launches; [startPaired] decides how it begins. */
class FakeCameraLink(
    private val connector: CameraConnector,
    private val scope: CoroutineScope,
    startPaired: Boolean,
) : CameraLink {
    private val _paired = MutableStateFlow(if (startPaired) X100V else null)
    override val paired: StateFlow<PairedCamera?> = _paired.asStateFlow()

    private val _state = MutableStateFlow(if (startPaired) LinkState.Searching else LinkState.Unpaired)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private val geotagEnabled = MutableStateFlow(false)
    private val _geotagging = MutableStateFlow<GeotagState>(GeotagState.Off)
    override val geotagging: StateFlow<GeotagState> = _geotagging.asStateFlow()

    /** Held while the Wi-Fi link is being brought up or torn down. */
    private val wifi = Mutex()
    private var search: Job? = null

    init {
        if (startPaired) startSearching()
        scope.launch { runGeotagging() }
    }

    override fun discover(): Flow<List<DiscoveredCamera>> = flow {
        emit(emptyList())
        delay(1500.milliseconds)
        emit(listOf(DiscoveredCamera(X100V.address, X100V.name, rssi = -52, inPairingMode = true)))
        awaitCancellation()
    }

    override suspend fun pair(camera: DiscoveredCamera) {
        if (!camera.inPairingMode) {
            _state.value = LinkState.Failed(LinkError.CameraNotInPairingMode)
            throw CameraException.Refused("${camera.name} is not in pairing mode")
        }
        delay(2.seconds)
        _paired.value = PairedCamera(camera.address, camera.name, model = X100V.model)
        startSearching()
    }

    override suspend fun forget() = wifi.withLock {
        search?.cancel()
        (_state.value as? LinkState.Wifi)?.camera?.close()
        _paired.value = null
        _state.value = LinkState.Unpaired
    }

    override suspend fun openWifi(): Camera = wifi.withLock {
        (_state.value as? LinkState.Wifi)?.let { return it.camera }
        if (_paired.value == null) throw CameraException.Refused("No camera is paired")
        _state.first { it is LinkState.Bluetooth }

        try {
            _state.value = LinkState.WifiStarting(WifiStep.AskingCamera)
            delay(700.milliseconds)
            _state.value = LinkState.WifiStarting(WifiStep.JoiningNetwork)
            delay(900.milliseconds)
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
        if (!_state.value.isLinkUp()) throw CameraException.Io("The Bluetooth link is down")
        delay(80.milliseconds)
    }

    override suspend fun setGeotagging(enabled: Boolean) {
        geotagEnabled.value = enabled
    }

    private fun startSearching() {
        search?.cancel()
        _state.value = LinkState.Searching
        search = scope.launch {
            delay(1200.milliseconds)
            _state.value = BLUETOOTH
        }
    }

    private fun fallBackWhenDisconnected(camera: Camera) {
        scope.launch {
            camera.disconnected.first { it != null }
            _state.compareAndSet(LinkState.Wifi(camera), BLUETOOTH)
        }
    }

    private suspend fun runGeotagging() {
        val linkUp = _state.map { it.isLinkUp() }.distinctUntilChanged()
        combine(geotagEnabled, linkUp, ::Pair).collectLatest { (enabled, up) ->
            _geotagging.value = if (enabled) GeotagState.Waiting else GeotagState.Off
            if (enabled && up) {
                delay(1500.milliseconds)
                while (true) {
                    _geotagging.value = GeotagState.Active(System.currentTimeMillis())
                    delay(30.seconds)
                }
            }
        }
    }

    private fun LinkState.isLinkUp() =
        this is LinkState.Bluetooth || this is LinkState.WifiStarting || this is LinkState.Wifi

    private companion object {
        val X100V = PairedCamera(address = "02:00:00:01:00:56", name = "X100V", model = "X100V")
        val BLUETOOTH = LinkState.Bluetooth(batteryPercent = 78)
    }
}
