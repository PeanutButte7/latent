package dev.rangefinder.link.real

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.PairedCamera
import dev.rangefinder.link.ShutterAction
import dev.rangefinder.link.WifiStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * All behaviour of the real link, without Android types.
 *
 * Runs on [scope]'s dispatcher, which must be single-threaded: that is what guards the plain fields.
 */
internal class LinkEngine(
    private val scope: CoroutineScope,
    private val radio: BleRadio,
    private val wifi: WifiJoiner,
    private val location: LocationSource,
    private val store: PairingStore,
    private val connector: CameraConnector,
    phoneName: String,
    private val log: LinkLog,
    private val clock: () -> Long = System::currentTimeMillis,
) : CameraLink {
    private val phoneName = FujiCodec.phoneName(phoneName)
    private val dispatcher = requireNotNull(scope.coroutineContext[ContinuationInterceptor])

    private val inputsLock = Any()
    private var inputs = LinkInputs(record = store.load(), radio = radio.status.value)

    private val _paired = MutableStateFlow(inputs.record?.toPairedCamera())
    override val paired: StateFlow<PairedCamera?> = _paired.asStateFlow()

    private val _state = MutableStateFlow(inputs.toState())
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _geotagging = MutableStateFlow<GeotagState>(GeotagState.Off)
    override val geotagging: StateFlow<GeotagState> = _geotagging.asStateFlow()

    private val _geotagEnabled = MutableStateFlow(false)
    val geotagEnabled: StateFlow<Boolean> = _geotagEnabled.asStateFlow()

    private val session = MutableStateFlow<FujiSession?>(null)

    /** What the background connection should do. Paused while [pair] has the radio. */
    private data class Target(val record: PairingRecord?, val paused: Boolean = false)

    private val target = MutableStateFlow(Target(inputs.record))

    /** Held by whoever has a connection to the camera. */
    private val connectionOwner = Mutex()

    /** A session opened by [pair] for the background connection to take over. */
    private var handover: FujiSession? = null

    private val pairing = Mutex()
    private val wifiTurn = Mutex()
    private var wifiAttempt: Job? = null
    private var wifiLink: WifiLink? = null
    private var failureTimer: Job? = null

    private val sightings = mutableMapOf<String, Sighting>()

    private class Sighting(val camera: SeenCamera, val atMillis: Long)

    private class WifiLink {
        var lease: WifiLease? = null
        var camera: Camera? = null
    }

    init {
        log.log(TAG, "Start: ${_state.value}, paired=${_paired.value}")
        scope.launch { radio.status.collect { status -> update { it.copy(radio = status) } } }
        scope.launch {
            combine(target, radio.status, ::Pair).distinctUntilChanged().collectLatest { (target, status) ->
                if (target.record != null && !target.paused && status == RadioStatus.Ready) {
                    keepConnected(target.record)
                }
            }
        }
        scope.launch { runGeotagging() }
    }

    // ---- State ----

    /** May be called from any thread: connect progress arrives on the protocol layer's. */
    private fun update(change: (LinkInputs) -> LinkInputs) = synchronized(inputsLock) {
        inputs = change(inputs)
        _paired.value = inputs.record?.toPairedCamera()
        session.value = inputs.session
        val next = inputs.toState()
        if (_state.value != next) {
            log.log(TAG, "State: ${next.describe()}")
            _state.value = next
        }
    }

    /** Shows [error] for a moment, applying [change] at the same time. */
    private fun fail(error: LinkError, change: (LinkInputs) -> LinkInputs = { it }) {
        update { change(it).copy(failure = error) }
        failureTimer?.cancel()
        failureTimer = scope.launch {
            delay(FAILURE_SHOWN)
            update { it.copy(failure = null) }
        }
    }

    private suspend fun <T> onEngine(block: suspend CoroutineScope.() -> T): T = withContext(dispatcher, block)

    // ---- Discovery ----

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun discover(): Flow<List<DiscoveredCamera>> = flow {
        radio.refresh()
        emitAll(
            radio.status.flatMapLatest { status ->
                if (status == RadioStatus.Ready) scanForCameras() else flowOf(emptyList())
            },
        )
    }.distinctUntilChanged().conflate().flowOn(dispatcher)

    private fun scanForCameras(): Flow<List<DiscoveredCamera>> = channelFlow {
        val visible = linkedMapOf<String, Sighting>()
        suspend fun publish() = send(visible.values.map { it.camera.toDiscoveredCamera() })
        publish()
        launch {
            while (true) {
                delay(2.seconds)
                val limit = clock() - SIGHTING_LIFETIME.inWholeMilliseconds
                if (visible.values.removeAll { it.atMillis < limit }) publish()
            }
        }
        while (true) {
            try {
                radio.scan().collect { seen ->
                    val sighting = remember(seen)
                    visible[seen.address] = sighting
                    publish()
                }
            } catch (e: BleException) {
                log.log(TAG, "Scan failed: ${e.message}")
            }
            // Android refuses more than five scans in 30 seconds.
            delay(SCAN_RETRY)
        }
    }

    /** Keeps the name from earlier packets, as not every packet has it. */
    private fun remember(seen: SeenCamera): Sighting {
        val previous = sightings[seen.address]?.camera
        if (previous?.advertisement != seen.advertisement) {
            log.log(TAG, "Found ${seen.address} \"${seen.name}\" ${seen.rssi} dBm ${seen.advertisement}")
        }
        val sighting = Sighting(seen.copy(name = seen.name ?: previous?.name), clock())
        sightings[seen.address] = sighting
        return sighting
    }

    // ---- Pairing ----

    override suspend fun pair(camera: DiscoveredCamera) = onEngine {
        pairing.withLock {
            log.log(TAG, "Pairing with ${camera.address} \"${camera.name}\"")
            try {
                pairNow(camera)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failure = e.toLinkException()
                log.log(TAG, "Pairing failed: ${failure.error}: ${e.message}")
                fail(failure.error)
                throw failure
            }
        }
    }

    private suspend fun pairNow(camera: DiscoveredCamera) {
        if (!camera.inPairingMode) throw LinkException(LinkError.CameraNotInPairingMode)
        radio.refresh()
        if (radio.status.value != RadioStatus.Ready) throw LinkException(LinkError.BluetoothLost)
        update { it.copy(failure = null) }
        closeWifi()

        target.value = target.value.copy(paused = true)
        try {
            connectionOwner.withLock {
                val seen = findInPairingMode(camera.address)
                // Keys from an earlier pairing no longer match the camera's.
                if (seen.advertisement.secure) radio.removeBond(seen.address)
                val session = connectForPairing(seen)
                try {
                    session.handshake(seen.advertisement.token, phoneName, pairing = true)
                    val name = seen.name ?: camera.name
                    val record = PairingRecord(
                        address = session.address,
                        name = name,
                        model = session.model ?: FujiCodec.modelFromName(name),
                        token = seen.advertisement.token,
                        serial = seen.advertisement.serial,
                    )
                    store.save(record)
                    handover = session
                    update { it.copy(record = record, session = session, battery = session.battery.value) }
                    target.value = Target(record, paused = true)
                } catch (e: Throwable) {
                    session.close()
                    throw e
                }
            }
        } finally {
            target.value = target.value.copy(paused = false)
        }
    }

    /** The pairing token is in the advertisement, so it has to be a recent one. */
    private suspend fun findInPairingMode(address: String): SeenCamera {
        sightings[address]
            ?.takeIf { clock() - it.atMillis < SIGHTING_LIFETIME.inWholeMilliseconds }
            ?.camera
            ?.takeIf { it.advertisement.inPairingMode }
            ?.let { return it }
        return withTimeoutOrNull(PAIRING_SCAN) {
            radio.scan().first { it.address == address && it.advertisement.inPairingMode }
        }?.let { remember(it).camera } ?: throw LinkException(LinkError.CameraNotInPairingMode)
    }

    /** First connections often fail for no lasting reason (GATT status 133). */
    private suspend fun connectForPairing(camera: SeenCamera): FujiSession {
        var attempt = 1
        while (true) {
            try {
                return open(camera.address, camera.name, whenAvailable = false, CONNECT_TIMEOUT)
            } catch (e: BleException) {
                log.log(TAG, "Connection attempt $attempt failed: ${e.message}")
                if (attempt++ == CONNECT_ATTEMPTS) throw e
                delay(1.seconds)
            }
        }
    }

    private suspend fun open(address: String, name: String?, whenAvailable: Boolean, timeout: Duration) =
        FujiSession(radio.connect(address, name, whenAvailable, timeout), scope, log, clock)

    override suspend fun forget() = onEngine {
        pairing.withLock {
            log.log(TAG, "Forgetting ${_paired.value}")
            closeWifi()
            val address = inputs.record?.address
            store.save(null)
            failureTimer?.cancel()
            update { it.copy(record = null, session = null, battery = null, failure = null) }
            target.value = Target(null)
            handover?.close()
            handover = null
            // The background connection lets go once it has closed.
            connectionOwner.withLock { if (address != null) radio.removeBond(address) }
        }
    }

    // ---- Background connection ----

    private suspend fun keepConnected(record: PairingRecord) {
        var failures = 0
        var toldAboutRejection = false
        while (true) {
            val startedAt = clock()
            try {
                connectionOwner.withLock { holdConnection(record) }
            } catch (e: BleException) {
                log.log(TAG, "Connection failed (${e.kind}): ${e.message}")
                if (e.kind == BleException.Kind.PairingRejected && !toldAboutRejection) {
                    toldAboutRejection = true
                    // Wi-Fi progress and results take precedence over background trouble.
                    if (wifiAttempt == null) fail(LinkError.PairingRejected)
                }
            }
            // A connection that lasted was fine; one that keeps dying must not drain the battery.
            failures = if (clock() - startedAt > STABLE_AFTER.inWholeMilliseconds) 0 else failures + 1
            delay(RECONNECT_DELAYS[failures.coerceAtMost(RECONNECT_DELAYS.lastIndex)])
        }
    }

    /** Connects, admits the phone and returns when the connection is gone. */
    private suspend fun holdConnection(record: PairingRecord) {
        val ready = handover
        handover = null
        val session = ready
            ?: open(record.address, record.name, whenAvailable = true, WAIT_FOR_CAMERA)
        try {
            if (ready == null) {
                withTimeoutOrNull(HANDSHAKE_TIMEOUT) {
                    session.handshake(record.token, phoneName, pairing = false)
                } ?: throw BleException(BleException.Kind.Timeout, "Handshake timed out")
            }
            update { it.copy(session = session, battery = session.battery.value) }
            coroutineScope {
                launch {
                    session.battery.collect { level -> update { it.copy(battery = level) } }
                }
                session.awaitClosed()
                log.log(TAG, "Connection closed")
                coroutineContext.job.cancelChildren()
            }
        } finally {
            session.close()
            update { if (it.session === session) it.copy(session = null, battery = null) else it }
        }
    }

    override suspend fun bluetoothShutter(action: ShutterAction) = onEngine {
        val session = session.value ?: throw LinkException(LinkError.BluetoothLost)
        try {
            session.shutter(action)
        } catch (e: BleException) {
            log.log(TAG, "Shutter $action failed: ${e.message}")
            throw e.toLinkException()
        }
    }

    // ---- Wi-Fi ----

    override suspend fun openWifi(): Camera {
        val link = WifiLink()
        try {
            return onEngine { wifiTurn.withLock { currentCamera() ?: bringUpWifi(link) } }
        } catch (e: CancellationException) {
            // Cancelled in the instant it succeeded: the caller never got the camera.
            withContext(NonCancellable + dispatcher) { wifiTurn.withLock { takeDown(link) } }
            throw e
        }
    }

    private fun currentCamera(): Camera? =
        wifiLink?.camera?.takeIf { it.disconnected.value == null }

    private suspend fun bringUpWifi(link: WifiLink): Camera {
        // A camera that has just disconnected may still be on its way out.
        wifiLink?.let { takeDown(it) }
        try {
            if (inputs.record == null) throw LinkException(LinkError.Unknown)
            val camera = coroutineScope {
                wifiAttempt = coroutineContext.job
                connectWifi(link)
            }
            wifiLink = link
            failureTimer?.cancel()
            update { it.copy(wifi = WifiPhase.Up(camera), failure = null) }
            watch(link, camera)
            return camera
        } catch (e: Throwable) {
            withContext(NonCancellable) { release(link) }
            if (!currentCoroutineContext().isActive || e is Error) {
                log.log(TAG_WIFI, "Wi-Fi attempt cancelled")
                update { it.copy(wifi = null) }
                throw e
            }
            // A cancellation here came from closeWifi() or forget(), not from the caller.
            val aborted = e is CancellationException && e !is TimeoutCancellationException
            val failure = e.toLinkException()
            log.log(TAG_WIFI, "Wi-Fi failed: ${failure.error}: ${e.message}")
            if (aborted) {
                update { it.copy(wifi = null) }
            } else {
                fail(failure.error) { it.copy(wifi = null) }
            }
            throw failure
        } finally {
            wifiAttempt = null
        }
    }

    private suspend fun connectWifi(link: WifiLink): Camera = coroutineScope {
        val session = awaitSession()
        failureTimer?.cancel()
        update { it.copy(failure = null, wifi = WifiPhase.Starting(WifiStep.AskingCamera)) }
        val accessPoint = withTimeoutOrNull(ASK_TIMEOUT) { session.startAccessPoint() }
            ?: throw LinkException(LinkError.Timeout)

        showStep(WifiStep.JoiningNetwork)
        val lease = wifi.join(accessPoint)
        link.lease = lease

        val networkLoss = launch {
            lease.lost.first { it }
            log.log(TAG_WIFI, "Network lost while connecting")
            throw LinkException(LinkError.WifiJoinFailed)
        }
        val camera = withTimeoutOrNull(CONNECT_WIFI_TIMEOUT) {
            connector.connect(
                sockets = lease.sockets,
                params = ConnectParams(
                    clientName = phoneName,
                    clientGuid = store.clientGuid(),
                    viaBluetoothHandover = true,
                ),
                onStatus = ::onConnectStatus,
            ).also { link.camera = it }
        } ?: throw LinkException(LinkError.Timeout)
        networkLoss.cancel()
        camera
    }

    private suspend fun awaitSession(): FujiSession {
        radio.refresh()
        if (radio.status.value != RadioStatus.Ready) throw LinkException(LinkError.BluetoothLost)
        return withTimeoutOrNull(SESSION_WAIT) { session.filterNotNull().first() }
            ?: throw LinkException(LinkError.BluetoothLost)
    }

    private fun onConnectStatus(status: ConnectStatus) {
        log.log(TAG_WIFI, "Protocol: $status")
        when (status) {
            ConnectStatus.OpeningSocket, ConnectStatus.Handshake -> Unit
            ConnectStatus.WaitingForCameraConfirmation -> showStep(WifiStep.WaitingForCameraConfirmation)
            ConnectStatus.ConfiguringSession, ConnectStatus.Ready -> showStep(WifiStep.Configuring)
        }
    }

    /** Ignored once the attempt is over, as progress may arrive late from another thread. */
    private fun showStep(step: WifiStep) = update {
        if (it.wifi is WifiPhase.Starting) it.copy(wifi = WifiPhase.Starting(step)) else it
    }

    private fun watch(link: WifiLink, camera: Camera) {
        // Read now: by the time the coroutine runs the link may have been released.
        val networkLost = link.lease?.lost ?: return
        scope.launch {
            combine(camera.disconnected, networkLost, ::Pair).first { (reason, lost) ->
                if (reason != null || lost) log.log(TAG_WIFI, "Wi-Fi ended: $reason, network lost=$lost")
                reason != null || lost
            }
            wifiTurn.withLock { takeDown(link) }
        }
    }

    override suspend fun closeWifi() = onEngine {
        wifiAttempt?.cancel()
        wifiTurn.withLock { wifiLink?.let { takeDown(it) } }
        Unit
    }

    /** Leaves the Wi-Fi state if [link] is the current one, then releases it. */
    private suspend fun takeDown(link: WifiLink) {
        if (wifiLink !== link) return
        wifiLink = null
        withContext(NonCancellable) {
            // State first: the camera in LinkState.Wifi must be valid for as long as that state lasts.
            update { it.copy(wifi = null) }
            release(link)
        }
    }

    private suspend fun release(link: WifiLink) {
        link.camera?.let { camera ->
            try {
                withTimeoutOrNull(CLOSE_TIMEOUT) { camera.close() }
                    ?: log.log(TAG_WIFI, "Closing the session timed out")
            } catch (e: Exception) {
                log.log(TAG_WIFI, "Closing the session failed: ${e.message}")
            }
        }
        link.lease?.release()
        link.camera = null
        link.lease = null
    }

    // ---- Geotagging ----

    override suspend fun setGeotagging(enabled: Boolean) {
        if (_geotagEnabled.value != enabled) log.log(TAG_GEO, "Geotagging ${if (enabled) "on" else "off"}")
        _geotagEnabled.value = enabled
    }

    private suspend fun runGeotagging() {
        combine(_geotagEnabled, session, location.permitted, ::Triple)
            .collectLatest { (enabled, session, permitted) ->
                showGeotagging(if (enabled) GeotagState.Waiting else GeotagState.Off)
                if (enabled && !permitted) log.log(TAG_GEO, "No location permission")
                if (enabled && permitted && session != null) sendLocations(session)
            }
    }

    private suspend fun sendLocations(session: FujiSession): Unit = coroutineScope {
        val latest = MutableStateFlow<GeoFix?>(null)
        launch {
            session.geotagInterval.collectLatest { interval ->
                location.fixes(interval).collect { latest.value = it }
            }
        }
        while (true) {
            session.awaitGeotagRequest()
            // Better no location than one from another town.
            val fix = latest.filterNotNull()
                .first { clock() - it.timeMillis < FIX_LIFETIME.inWholeMilliseconds }
            try {
                session.sendGeotag(fix)
                log.log(TAG_GEO, "Location sent")
                showGeotagging(GeotagState.Active(clock()))
            } catch (e: BleException) {
                log.log(TAG_GEO, "Sending the location failed: ${e.message}")
                // Without the characteristic there is nothing to retry.
                if (e.kind == BleException.Kind.Unsupported) awaitCancellation()
                delay(GEOTAG_RETRY)
            }
        }
    }

    private fun showGeotagging(state: GeotagState) {
        if (_geotagging.value != state) log.log(TAG_GEO, "State: $state")
        _geotagging.value = state
    }

    private companion object {
        const val TAG = "ble"
        const val TAG_WIFI = "wifi"
        const val TAG_GEO = "geo"

        const val CONNECT_ATTEMPTS = 3
        val FAILURE_SHOWN = 3.seconds
        val SIGHTING_LIFETIME = 10.seconds
        val SCAN_RETRY = 7.seconds
        val PAIRING_SCAN = 10.seconds
        val CONNECT_TIMEOUT = 15.seconds

        /** Then connecting is started afresh, in case Android has forgotten about it. */
        val WAIT_FOR_CAMERA = 15.minutes
        val HANDSHAKE_TIMEOUT = 90.seconds
        val STABLE_AFTER = 30.seconds
        val RECONNECT_DELAYS = listOf(1, 2, 5, 15, 30, 60).map { it.seconds }

        val SESSION_WAIT = 15.seconds
        val ASK_TIMEOUT = 30.seconds

        /** Includes the time to walk through the camera's confirmation prompt. */
        val CONNECT_WIFI_TIMEOUT = 90.seconds
        val CLOSE_TIMEOUT = 5.seconds

        val FIX_LIFETIME = 5.minutes
        val GEOTAG_RETRY = 10.seconds
    }
}

private fun PairingRecord.toPairedCamera() = PairedCamera(address, name, model)

private fun SeenCamera.toDiscoveredCamera() =
    DiscoveredCamera(address, name ?: address, rssi, advertisement.inPairingMode)

private fun LinkState.describe() = if (this is LinkState.Wifi) "Wifi" else toString()

internal fun Throwable.toLinkException(): LinkException = when (this) {
    is LinkException -> this
    is BleException -> LinkException(
        when (kind) {
            BleException.Kind.Timeout -> LinkError.Timeout
            BleException.Kind.Disconnected, BleException.Kind.Unavailable -> LinkError.BluetoothLost
            BleException.Kind.Rejected -> LinkError.CameraRefused
            BleException.Kind.PairingRejected -> LinkError.PairingRejected
            BleException.Kind.Unsupported -> LinkError.Unknown
        },
        this,
    )
    is CameraException.Refused, is CameraException.Rejected -> LinkException(LinkError.CameraRefused, this)
    is CameraException.Io -> LinkException(LinkError.WifiJoinFailed, this)
    is TimeoutCancellationException -> LinkException(LinkError.Timeout, this)
    else -> LinkException(LinkError.Unknown, this)
}
