package dev.latent.link.real

import dev.latent.camera.Camera
import dev.latent.camera.CameraConnector
import dev.latent.camera.CameraException
import dev.latent.camera.ConnectParams
import dev.latent.camera.ConnectStatus
import dev.latent.camera.DisconnectReason
import dev.latent.link.CameraLink
import dev.latent.link.DiscoveredCamera
import dev.latent.link.GeotagState
import dev.latent.link.GeotagWait
import dev.latent.link.LinkError
import dev.latent.link.LinkException
import dev.latent.link.LinkState
import dev.latent.link.PairedCamera
import dev.latent.link.ShutterAction
import dev.latent.link.WifiStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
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
    /** Whether somebody is there to benefit from bringing back a Wi-Fi link that was lost. */
    private val wantsReconnect: () -> Boolean = { false },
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
        var upSince = 0L

        /** Brought up by [reconnect] after an earlier one was lost. */
        var isSecondChance = false

        /** Ends after the link did, and after the attempt to bring it back; gives why that failed. */
        var watcher: Deferred<LinkException?>? = null

        val isLost get() = camera?.disconnected?.value != null || lease?.lost?.value == true
    }

    /** The attempt to bring a lost link back, while there is one. */
    private var comeback: Deferred<LinkException?>? = null

    /** One stretch of looking for the camera over Bluetooth. */
    private class Search(val since: Long) {
        var triedAccessPoint = false
    }

    private var search = Search(clock())

    /** Somebody is looking: try the camera now rather than when Android gets round to it. */
    private val urgent = Channel<Unit>(Channel.CONFLATED)

    // Before `init`: what it launches runs at once on the main thread, and must find these there.
    private val fixes = GeotagFixes(location, clock, log)

    /** When the camera last received a location. */
    private var lastSync: Long? = null

    init {
        log.log(TAG, "Start: ${_state.value}, paired=${_paired.value?.name?.withoutIdentity()}")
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
            log.log(TAG, "Found ${seen.address.withoutIdentity()} \"${seen.name?.withoutIdentity()}\" ${seen.rssi} dBm ${seen.advertisement}")
        }
        val sighting = Sighting(seen.copy(name = seen.name ?: previous?.name), clock())
        sightings[seen.address] = sighting
        return sighting
    }

    // ---- Pairing ----

    override suspend fun pair(camera: DiscoveredCamera) = onEngine {
        pairing.withLock {
            log.log(TAG, "Pairing with ${camera.address.withoutIdentity()} \"${camera.name.withoutIdentity()}\"")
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
                    session.prepareGeotagging()
                    // The name to show is the address for a camera that advertises none.
                    val name = seen.name ?: session.name ?: camera.name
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
            log.log(TAG, "Forgetting ${_paired.value?.name?.withoutIdentity()}")
            closeWifi()
            val address = inputs.record?.address
            store.save(null)
            wifi.forget()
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

    /** The app has come to the front, so a camera in range should be connected without delay. */
    fun hurry() {
        if (session.value != null) return
        search = Search(clock())
        urgent.trySend(Unit)
    }

    override fun search() {
        log.log(TAG, "Asked to look for the camera")
        hurry()
    }

    private suspend fun keepConnected(record: PairingRecord) {
        var failures = 0
        var toldAboutRejection = false
        var direct = false
        while (true) {
            val startedAt = clock()
            var held = false
            try {
                connectionOwner.withLock { holdConnection(record, direct) { held = true } }
            } catch (e: BleException) {
                log.log(TAG, "Connection failed (${e.kind}): ${e.message}")
                if (e.kind == BleException.Kind.PairingRejected && !toldAboutRejection) {
                    toldAboutRejection = true
                    // Wi-Fi progress and results take precedence over background trouble.
                    if (wifiAttempt == null) fail(LinkError.PairingRejected)
                }
            }
            // A connection that lasted was fine; one that keeps dying must not drain the battery.
            val lasted = clock() - startedAt > STABLE_AFTER.inWholeMilliseconds
            failures = if (lasted) 0 else failures + 1
            // The camera drops Bluetooth for a moment when its Wi-Fi starts or stops, and is right back.
            val hurried = withTimeoutOrNull(RECONNECT_DELAYS[failures.coerceAtMost(RECONNECT_DELAYS.lastIndex)]) {
                urgent.receive()
            } != null
            direct = held || hurried
        }
    }

    /**
     * Connects, admits the phone and returns when the connection is gone. [direct] first tries the
     * quick way, which only works for a camera that is there. [onHeld] is called once connected.
     */
    private suspend fun holdConnection(record: PairingRecord, direct: Boolean, onHeld: () -> Unit) {
        val ready = handover
        handover = null
        val session = ready ?: reach(record, direct)
        try {
            val connectedAt = clock()
            if (ready == null) {
                withTimeoutOrNull(HANDSHAKE_TIMEOUT) {
                    session.handshake(record.token, phoneName, pairing = false)
                } ?: throw BleException(BleException.Kind.Timeout, "Handshake timed out")
            }
            onHeld()
            update { it.copy(session = session, battery = session.battery.value) }
            log.log(TAG_TIMING, "bluetooth: handshake ${clock() - connectedAt} ms")
            coroutineScope {
                launch {
                    session.battery.collect { level -> update { it.copy(battery = level) } }
                }
                if (ready == null) launch { session.prepareGeotagging() }
                session.awaitClosed()
                log.log(TAG, "Connection closed")
                coroutineContext.job.cancelChildren()
            }
        } finally {
            session.close()
            search = Search(clock())
            update { if (it.session === session) it.copy(session = null, battery = null) else it }
        }
    }

    private suspend fun reach(record: PairingRecord, direct: Boolean): FujiSession {
        var tryDirect = direct
        while (true) {
            if (tryDirect) {
                try {
                    return open(record.address, record.name, whenAvailable = false, DIRECT_TIMEOUT)
                } catch (e: BleException) {
                    if (e.kind == BleException.Kind.Unavailable) throw e
                    log.log(TAG, "Not there right now: ${e.message}")
                }
            }
            // What was urgent before has just been tried.
            urgent.tryReceive()
            openWhenAvailable(record)?.let { return it }
            tryDirect = true
        }
    }

    /** Waits for the camera to turn up, however long that takes; null if it became [urgent]. */
    private suspend fun openWhenAvailable(record: PairingRecord): FujiSession? = coroutineScope {
        val opening = async { open(record.address, record.name, whenAvailable = true, WAIT_FOR_CAMERA) }
        val interrupt = launch {
            urgent.receive()
            opening.cancel()
        }
        try {
            opening.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            interrupt.cancel()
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
            return onEngine {
                // A lost link may be on its way back. That is this caller's attempt too, and if it
                // fails there is no point in silently going through the same again.
                val returning = comeback ?: wifiLink?.takeIf { it.isLost }?.watcher
                returning?.await()?.let { throw it }
                wifiTurn.withLock { currentCamera() ?: bringUpWifi(link, mayAsk = true) }
            }
        } catch (e: CancellationException) {
            unwind(link)
            throw e
        }
    }

    override suspend fun recoverWifi(mayAsk: Boolean): Camera? {
        val link = WifiLink()
        try {
            return onEngine {
                if (rememberedAccessPoint(mayAsk) == null || awaitSearch() != null) return@onEngine null
                wifiTurn.withLock {
                    // Somebody else may have connected, or tried this, in the meantime.
                    val accessPoint = rememberedAccessPoint(mayAsk).takeIf { session.value == null }
                    currentCamera() ?: accessPoint?.let { attemptWifi(link) { recover(link, it, mayAsk) } }
                }
            }
        } catch (e: CancellationException) {
            unwind(link)
            throw e
        }
    }

    /** Cancelled in the instant it succeeded: the caller never got the camera. */
    private suspend fun unwind(link: WifiLink) =
        withContext(NonCancellable + dispatcher) { wifiTurn.withLock { takeDown(link) } }

    private fun currentCamera(): Camera? =
        wifiLink?.camera?.takeIf { it.disconnected.value == null }

    private suspend fun bringUpWifi(link: WifiLink, mayAsk: Boolean): Camera =
        checkNotNull(attemptWifi(link) { connectWifi(link, mayAsk) })

    /** Runs [connect] as the current attempt. Null, without a failure, if that returns null. */
    private suspend fun attemptWifi(link: WifiLink, connect: suspend () -> Camera?): Camera? {
        // A camera that has just disconnected may still be on its way out.
        wifiLink?.let { takeDown(it) }
        try {
            if (inputs.record == null) throw LinkException(LinkError.Unknown)
            val camera = coroutineScope {
                wifiAttempt = coroutineContext.job
                connect()
            }
            if (camera == null) {
                release(link)
                update { it.copy(wifi = null) }
                return null
            }
            settle(link, camera)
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

    private fun settle(link: WifiLink, camera: Camera) {
        link.upSince = clock()
        wifiLink = link
        failureTimer?.cancel()
        update { it.copy(wifi = WifiPhase.Up(camera), failure = null) }
        watch(link, camera)
    }

    private suspend fun connectWifi(link: WifiLink, mayAsk: Boolean): Camera = coroutineScope {
        val started = clock()
        radio.refresh()
        if (radio.status.value != RadioStatus.Ready) throw LinkException(LinkError.BluetoothLost)
        // Before the camera starts an access point that nobody can join, and stays in Wi-Fi mode.
        if (!wifi.isOn) throw LinkException(LinkError.PhoneWifiOff)
        val remembered = rememberedAccessPoint(mayAsk)
        if (remembered != null && awaitSearch() == null) {
            recover(link, remembered, mayAsk)?.let { return@coroutineScope it }
        }
        val patience = SESSION_WAIT - (clock() - started).milliseconds
        val session = session.value
            ?: withTimeoutOrNull(patience) { session.filterNotNull().first() }
            ?: throw LinkException(LinkError.BluetoothLost)
        val found = clock()
        failureTimer?.cancel()
        update { it.copy(failure = null, wifi = WifiPhase.Starting(WifiStep.AskingCamera)) }
        var asked: Long
        var attempt = 1
        while (true) {
            val accessPoint = withTimeoutOrNull(ASK_TIMEOUT) { session.startAccessPoint() }
                ?: throw LinkException(LinkError.Timeout)
            remember(accessPoint)
            showStep(WifiStep.JoiningNetwork)
            asked = clock()
            if (joinWhileUp(link, session, accessPoint)) break
            log.log(TAG_WIFI, "The access point went away while joining it")
            if (attempt++ == ACCESS_POINT_ATTEMPTS) throw LinkException(LinkError.WifiJoinFailed)
            showStep(WifiStep.AskingCamera)
        }
        val lease = checkNotNull(link.lease)
        val joined = clock()
        // The camera's first answers take a moment, and none of that is joining.
        showStep(WifiStep.Configuring)
        connectCamera(link, lease).also {
            val now = clock()
            log.log(
                TAG_TIMING,
                "wifi: up after ${now - started} ms: waiting for bluetooth ${found - started}, camera ${asked - found}, " +
                    "joining ${joined - asked}, connecting ${now - joined}",
            )
        }
    }

    /**
     * False if the camera stopped its access point meanwhile, which a photo taken over Bluetooth makes
     * it do. Android would go on looking for it until it gives up.
     *
     * UNVERIFIED: seen on an X100V is that a shutter release stops an access point left over from
     * before, not that it stops one just started. Take a photo from Remote while it says "Joining the
     * camera's Wi-Fi", and look for "went away while joining".
     */
    private suspend fun joinWhileUp(link: WifiLink, session: FujiSession, accessPoint: AccessPoint): Boolean = coroutineScope {
        val joining = launch { link.lease = wifi.join(accessPoint) }
        val stopped = launch {
            session.awaitAccessPointStopped()
            // Not at once: should the camera say so about an access point that is in fact still up,
            // the join that worked before this check existed must still get through.
            log.log(TAG_WIFI, "The camera says its access point has stopped")
            delay(STOPPED_GRACE)
            joining.cancel()
        }
        joining.join()
        stopped.cancel()
        link.lease != null
    }

    private suspend fun connectCamera(link: WifiLink, lease: WifiLease): Camera = coroutineScope {
        val networkLoss = launch {
            lease.lost.first { it }
            log.log(TAG_WIFI, "Network lost while connecting")
            throw LinkException(LinkError.WifiJoinFailed)
        }
        val camera = withTimeoutOrNull(CONNECT_WIFI_TIMEOUT) {
            connector.connect(
                sockets = lease.sockets,
                params = ConnectParams(
                    host = lease.host,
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

    /** Before joining it: should the app be killed from here on, the camera stays in Wi-Fi mode. */
    private fun remember(accessPoint: AccessPoint) {
        val record = inputs.record?.takeIf { it.accessPoint != accessPoint } ?: return
        val updated = record.copy(accessPoint = accessPoint)
        store.save(updated)
        update { it.copy(record = updated) }
    }

    /** The access point to try without Bluetooth, unless this [search] already has. */
    private fun rememberedAccessPoint(mayAsk: Boolean): AccessPoint? = inputs.record?.accessPoint?.takeIf {
        !search.triedAccessPoint && radio.status.value == RadioStatus.Ready && (mayAsk || wifi.joinsQuietly(it))
    }

    /** Gives a camera that is there the time to answer. Null if it does not. */
    private suspend fun awaitSearch(): FujiSession? = session.value
        ?: withTimeoutOrNull(DIRECT_TIMEOUT - (clock() - search.since).milliseconds) { session.filterNotNull().first() }

    /**
     * Joins the camera's access point without having asked for it. Null if it is not there, or if the
     * camera answers over Bluetooth first, which means that it is not in Wi-Fi mode.
     */
    private suspend fun recover(link: WifiLink, accessPoint: AccessPoint, mayAsk: Boolean): Camera? {
        search.triedAccessPoint = true
        log.log(TAG_WIFI, "No answer over Bluetooth; looking for the access point $accessPoint")
        if (mayAsk) {
            failureTimer?.cancel()
            update { it.copy(failure = null, wifi = WifiPhase.Starting(WifiStep.JoiningNetwork)) }
        }
        coroutineScope {
            val joining = launch {
                withTimeoutOrNull(RECOVERY_JOIN) {
                    try {
                        link.lease = wifi.rejoin(accessPoint, mayAsk)
                    } catch (e: LinkException) {
                        log.log(TAG_WIFI, "The access point is not there: ${e.error}")
                    }
                } ?: log.log(TAG_WIFI, "Looking for the access point timed out")
            }
            val answer = launch {
                session.filterNotNull().first()
                joining.cancel()
            }
            joining.join()
            answer.cancel()
        }
        val lease = link.lease
        if (lease == null) {
            update { it.copy(wifi = null) }
            return null
        }
        log.log(TAG_WIFI, "The camera was still in Wi-Fi mode")
        update { it.copy(failure = null, wifi = WifiPhase.Starting(WifiStep.Configuring)) }
        // Bluetooth is what put the camera into this mode, if in an earlier life of this app.
        return connectCamera(link, lease)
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
        link.watcher = scope.async {
            combine(camera.disconnected, networkLost, ::Pair).first { (reason, lost) ->
                if (reason != null || lost) log.log(TAG_WIFI, "Wi-Fi ended: $reason, network lost=$lost")
                reason != null || lost
            }
            wifiTurn.withLock {
                if (wifiLink !== link) return@withLock null
                val meant = camera.disconnected.value == DisconnectReason.ClosedByApp
                // One that breaks again at once would only go on doing so.
                val futile = link.isSecondChance && clock() - link.upSince < STABLE_AFTER.inWholeMilliseconds
                if (!meant && !futile && wantsReconnect()) {
                    comeback = link.watcher
                    try {
                        reconnect(link, camera)
                    } finally {
                        comeback = null
                    }
                } else {
                    takeDown(link)
                    null
                }
            }
        }
    }

    /**
     * Brings a lost link back, once, going straight from [LinkState.Wifi] to the steps of connecting.
     * Callers of [openWifi] wait for it like for any other attempt, and [closeWifi] ends it.
     * Returns why it failed, or null if it did not.
     */
    private suspend fun reconnect(lost: WifiLink, camera: Camera): LinkException? {
        val lease = lost.lease
        val reusable = lease != null && !lease.lost.value && camera.disconnected.value is DisconnectReason.Failed
        log.log(TAG_WIFI, "Reconnecting, ${if (reusable) "still on the camera's network" else "from the start"}")
        wifiLink = null
        search = Search(clock())
        lost.camera = null
        lost.lease = null
        // Without Bluetooth the next step is to find the camera, and the state should say so.
        val next = when {
            reusable -> WifiPhase.Starting(WifiStep.Configuring)
            session.value != null -> WifiPhase.Starting(WifiStep.AskingCamera)
            else -> null
        }
        update { it.copy(wifi = next) }
        // Saying goodbye to a camera that is not listening takes time nobody has.
        scope.launch { camera.closeQuietly() }

        val link = WifiLink().apply { isSecondChance = true }
        if (reusable) {
            link.lease = lease
            val again = try {
                coroutineScope {
                    wifiAttempt = coroutineContext.job
                    withTimeoutOrNull(REUSE_TIMEOUT) { connectCamera(link, lease) }
                }
            } catch (e: CancellationException) {
                release(link)
                update { it.copy(wifi = null) }
                // From closeWifi() or forget(); nobody else is waiting for this.
                return LinkException(LinkError.Unknown, e)
            } catch (e: Exception) {
                log.log(TAG_WIFI, "Not on this network: ${e.message}")
                null
            } finally {
                wifiAttempt = null
            }
            if (again != null) {
                settle(link, again)
                return null
            }
            release(link)
        } else {
            lease?.release()
        }
        try {
            bringUpWifi(link, mayAsk = false)
            return null
        } catch (e: LinkException) {
            log.log(TAG_WIFI, "Reconnecting failed: ${e.error}")
            return e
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
        search = Search(clock())
        withContext(NonCancellable) {
            // State first: the camera in LinkState.Wifi must be valid for as long as that state lasts.
            update { it.copy(wifi = null) }
            release(link)
        }
    }

    private suspend fun release(link: WifiLink) {
        val lease = link.lease
        // On a network that is gone nobody hears the goodbye, but Android may still hold on to it.
        if (lease?.lost?.value == true) lease.release()
        link.camera?.closeQuietly()
        lease?.release()
        link.camera = null
        link.lease = null
    }

    private suspend fun Camera.closeQuietly() {
        try {
            withTimeoutOrNull(CLOSE_TIMEOUT) { close() } ?: log.log(TAG_WIFI, "Closing the session timed out")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.log(TAG_WIFI, "Closing the session failed: ${e.message}")
        }
    }

    // ---- Geotagging ----

    override suspend fun setGeotagging(enabled: Boolean) {
        if (_geotagEnabled.value != enabled) log.log(TAG_GEO, "Geotagging ${if (enabled) "on" else "off"}")
        _geotagEnabled.value = enabled
    }

    /** What geotagging depends on, while it is on. */
    private data class GeotagSituation(val session: FujiSession?, val wifi: Boolean, val access: LocationAccess)

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun runGeotagging() {
        val wifiMode = _state.map { it is LinkState.WifiStarting || it is LinkState.Wifi }.distinctUntilChanged()
        _geotagEnabled.flatMapLatest { enabled ->
            if (enabled) combine(session, wifiMode, location.access, ::GeotagSituation) else flowOf(null)
        }.distinctUntilChanged().collectLatest { now ->
            when {
                now == null -> {
                    fixes.forget()
                    showGeotagging(GeotagState.Off)
                }
                // Nothing runs for long without it, so this is wrong whether or not the camera is there.
                now.access == LocationAccess.NoService && !now.wifi -> geotagWaits(GeotagWait.Service)
                now.wifi -> {
                    geotagWaits(GeotagWait.Wifi)
                    if (now.session != null && now.access == LocationAccess.Available) sendLocations(now.session, wifi = true)
                }
                now.session == null -> geotagWaits(GeotagWait.Camera)
                else -> when (now.access) {
                    LocationAccess.Available -> {
                        geotagWaits(GeotagWait.Request)
                        sendLocations(now.session, wifi = false)
                    }
                    LocationAccess.NoPermission -> geotagWaits(GeotagWait.LocationPermission)
                    LocationAccess.SwitchedOff -> geotagWaits(GeotagWait.LocationOff)
                    LocationAccess.NotInBackground -> geotagWaits(GeotagWait.Background)
                    LocationAccess.NoService -> geotagWaits(GeotagWait.Service)
                }
            }
        }
    }

    /**
     * The phone looks for its location only when the camera wants one. In [wifi] mode the camera is not
     * expected to; should it ask all the same it gets its answer, but nothing is offered or reported missing.
     */
    private suspend fun sendLocations(session: FujiSession, wifi: Boolean): Unit = coroutineScope {
        fun waits(reason: GeotagWait) = geotagWaits(if (wifi) GeotagWait.Wifi else reason, session.geotagInterval.value)
        while (true) {
            if (wifi) session.awaitGeotagAsked() else session.awaitGeotagRequest()
            // Better no location than one from another town.
            var fix: GeoFix?
            while (true) {
                if (fixes.usable == null) waits(GeotagWait.Fix)
                fix = fixes.next(this)
                if (fix != null) break
                // The timer stands still while the phone sleeps. The camera's requests wake it up.
                withTimeoutOrNull((fixes.retryAt - clock()).milliseconds) {
                    session.geotagRequests.first { clock() >= fixes.retryAt }
                }
            }
            try {
                session.sendGeotag(checkNotNull(fix))
                val now = clock()
                log.log(TAG_GEO, "Location sent, ${(now - fix.measuredMillis) / 1000} s old, within ${fix.accuracyMeters?.toInt() ?: "?"} m")
                lastSync = now
                if (wifi) waits(GeotagWait.Wifi) else showGeotagging(GeotagState.Active(now))
            } catch (e: BleException) {
                log.log(TAG_GEO, "Sending the location failed: ${e.message}")
                waits(GeotagWait.Refused)
                // Without the characteristic there is nothing to retry.
                if (e.kind == BleException.Kind.Unsupported) awaitCancellation()
                delay(GEOTAG_RETRY)
            }
        }
    }

    /** Keeps the time at which waiting for the same thing began. */
    private fun geotagWaits(reason: GeotagWait, interval: Duration? = null) {
        val before = (_geotagging.value as? GeotagState.Waiting)?.takeIf { it.reason == reason }
        val new = GeotagState.Waiting(reason, before?.sinceMillis ?: clock(), lastSync)
        showGeotagging(if (interval == null) new else new.copy(interval = interval))
    }

    private fun showGeotagging(state: GeotagState) {
        val before = _geotagging.value
        // Once per location sent would drown the rest.
        val isNews = before::class != state::class || (state as? GeotagState.Waiting)?.reason != (before as? GeotagState.Waiting)?.reason
        if (isNews) log.log(TAG_GEO, "State: $state")
        _geotagging.value = state
    }

    private companion object {
        const val TAG = "ble"
        const val TAG_WIFI = "wifi"
        const val TAG_GEO = "geo"
        const val TAG_TIMING = "timing"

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
        val RECONNECT_DELAYS = listOf(0.3, 1.0, 2.0, 5.0, 15.0, 30.0, 60.0).map { it.seconds }

        /** How long a camera that is there may take to answer. */
        val DIRECT_TIMEOUT = 8.seconds

        /** For a new session on a network that is still up. */
        val REUSE_TIMEOUT = 6.seconds

        val SESSION_WAIT = 15.seconds
        val ASK_TIMEOUT = 30.seconds
        const val ACCESS_POINT_ATTEMPTS = 2

        /** How long a join may still succeed after the camera reported its access point gone. */
        val STOPPED_GRACE = 3.seconds

        /** For an access point that may not be up. Leaves time to answer Android's dialog. */
        val RECOVERY_JOIN = 30.seconds

        /** Includes the time to walk through the camera's confirmation prompt. */
        val CONNECT_WIFI_TIMEOUT = 90.seconds
        val CLOSE_TIMEOUT = 5.seconds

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
    is CameraException.Io -> LinkException(if (isRefusedByPhone()) LinkError.PhoneBlockedWifi else LinkError.WifiJoinFailed, this)
    is TimeoutCancellationException -> LinkException(LinkError.Timeout, this)
    else -> LinkException(LinkError.Unknown, this)
}

/**
 * Android itself refused to open a connection on the camera's network: "Binding socket to network 164 failed: EPERM".
 * Seen with an always-on VPN set to block connections without it. Moving closer or asking again does not help.
 */
internal fun Throwable.isRefusedByPhone(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it.message?.contains("EPERM") == true }
