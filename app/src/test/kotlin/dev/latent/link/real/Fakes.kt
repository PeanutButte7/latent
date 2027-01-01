package dev.latent.link.real

import dev.latent.camera.SocketProvider
import dev.latent.link.LinkError
import dev.latent.link.LinkException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Socket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The Bluetooth side of a camera: what it advertises, exposes and does when written to. */
internal class FakeBody(secure: Boolean = false) {
    val on = MutableStateFlow(true)
    val advertised = MutableStateFlow<SeenCamera?>(null)
    val connections = mutableListOf<FakeConnection>()
    val connection get() = connections.last()
    var bonded = false
    var acceptsBond = true
    val values = mutableMapOf<GattRef, ByteArray>()
    val rejectedWrites = mutableSetOf<GattRef>()
    val writes = mutableListOf<Pair<GattRef, String>>()
    val subscriptions = mutableListOf<GattRef>()
    var onWrite: (GattRef, ByteArray) -> Unit = { ref, _ ->
        if (ref == Fuji.wifiTrigger) answerTrigger()
    }

    /** Triggers that make the access point go down instead of up, as when one is just stopping. */
    var lostTriggers = 0
    private var accessPointUp = false

    private fun answerTrigger() {
        accessPointUp = lostTriggers-- <= 0
        if (accessPointUp) {
            connection.notify(Fuji.wifiStatus, 2, 0)
            connection.notify(Fuji.wifiStatus, 1, 0x80.toByte())
        } else {
            connection.notify(Fuji.wifiStatus, 0, 0x80.toByte())
        }
    }

    /** A shutter release stops an access point that is up. */
    fun onShutter(value: ByteArray) {
        if (accessPointUp && value.toHex() == "0000") {
            accessPointUp = false
            connection.notify(Fuji.wifiStatus, 0, 0x80.toByte())
        }
    }

    val exposed: MutableSet<GattRef> = buildSet {
        addAll(listOf(Fuji.shutter, Fuji.wifiTrigger, Fuji.geotag, Fuji.time, Fuji.battery))
        if (secure) {
            addAll(listOf(Fuji.secureStatus, Fuji.secureIdentifier, Fuji.password))
            addAll(Fuji.secureSubscriptions.map { it.ref })
        } else {
            addAll(listOf(Fuji.legacyToken, Fuji.legacyIdentifier))
            addAll(Fuji.legacySubscriptions.map { it.ref })
        }
    }.toMutableSet()

    init {
        values[Fuji.ssid] = "FUJIFILM-X100V-1A2B".encodeToByteArray()
        values[Fuji.password] = "secret123".encodeToByteArray()
        values[Fuji.secureStatus] = byteArrayOf(7, 0x96.toByte(), 0, 0)
        values[Fuji.wifiAllowed] = byteArrayOf(1)
        values[Fuji.battery] = byteArrayOf(80)
        advertised.value = SeenCamera(
            address = ADDRESS,
            name = "X100V-1A2B",
            rssi = -50,
            advertisement = if (secure) {
                FujiAdvertisement(true, secure = true, serial = Bytes.fromHex("0102030405"))
            } else {
                FujiAdvertisement(true, secure = false, token = Bytes.fromHex("a1b2c3d4"))
            },
        )
    }

    fun powerOff() {
        on.value = false
        connections.forEach { it.close() }
    }

    fun written(ref: GattRef) = writes.filter { it.first == ref }.map { it.second }

    companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}

internal class FakeConnection(private val body: FakeBody) : BleConnection {
    private val closed = CompletableDeferred<Unit>()
    private val incoming = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications = incoming.receiveAsFlow()
    override val isOpen get() = !closed.isCompleted
    override val isBonded get() = body.bonded
    override val address = FakeBody.ADDRESS

    fun notify(ref: GattRef, vararg value: Byte) {
        incoming.trySend(GattNotification(ref.characteristic, value))
    }

    override fun has(ref: GattRef) = ref in body.exposed

    private fun check(ref: GattRef) {
        if (!isOpen) throw BleException(BleException.Kind.Disconnected, "gone")
        if (!has(ref)) throw BleException(BleException.Kind.Unsupported, "no $ref")
    }

    override suspend fun read(ref: GattRef): ByteArray {
        check(ref)
        return body.values[ref] ?: throw BleException(BleException.Kind.Rejected, "unreadable $ref")
    }

    override suspend fun write(ref: GattRef, value: ByteArray) {
        check(ref)
        if (ref in body.rejectedWrites) throw BleException(BleException.Kind.Rejected, "refused $ref")
        body.writes += ref to value.toHex()
        if (ref == Fuji.shutter) body.onShutter(value)
        body.onWrite(ref, value)
    }

    override suspend fun subscribe(ref: GattRef, indicate: Boolean) {
        check(ref)
        body.subscriptions += ref
    }

    override suspend fun bond() {
        if (!body.acceptsBond) throw BleException(BleException.Kind.PairingRejected, "no")
        body.bonded = true
    }

    override suspend fun rediscoverServices() = Unit

    var hurried = true
        private set

    override fun hurry(on: Boolean) {
        hurried = on
    }

    override suspend fun awaitClosed() = closed.await()
    override fun close() {
        closed.complete(Unit)
        incoming.close()
    }
}

internal class FakeRadio(private val body: FakeBody) : BleRadio {
    override val status = MutableStateFlow(RadioStatus.Ready)
    val removedBonds = mutableListOf<String>()
    /** For every attempt whether it was to wait for the camera. */
    val attempts = mutableListOf<Boolean>()
    var connecting = 0
        private set

    override fun refresh() = Unit

    override fun scan(): Flow<SeenCamera> = flow {
        emitAll(body.advertised.filterNotNull())
        awaitCancellation()
    }

    override suspend fun connect(
        address: String,
        name: String?,
        whenAvailable: Boolean,
        timeout: Duration,
    ): BleConnection {
        connecting++
        attempts += whenAvailable
        try {
            withTimeoutOrNull(timeout) { body.on.first { it } }
                ?: throw BleException(BleException.Kind.Timeout, "not there")
        } finally {
            connecting--
        }
        return FakeConnection(body).also { body.connections += it }
    }

    override suspend fun removeBond(address: String) {
        removedBonds += address
        body.bonded = false
    }
}

internal class FakeWifi : WifiJoiner {
    class Lease : WifiLease {
        override val host = "10.0.0.1"
        override val sockets = SocketProvider { Socket() }
        override val lost = MutableStateFlow(false)
        var released = false
            private set

        override fun release() {
            released = true
        }
    }

    override var isOn = true
    val leases = mutableListOf<Lease>()
    var joined: AccessPoint? = null
    var beforeJoin: suspend () -> Unit = {}

    /** Whether the camera's access point is up without being asked for, and known well to Android. */
    var alreadyUp = false
    var quiet = true
    val rejoins = mutableListOf<AccessPoint>()
    var beforeRejoin: suspend () -> Unit = {}

    override fun joinsQuietly(accessPoint: AccessPoint) = quiet

    var forgotten = false
        private set

    override fun forget() {
        forgotten = true
    }

    override suspend fun rejoin(accessPoint: AccessPoint, mayAsk: Boolean): WifiLease {
        rejoins += accessPoint
        beforeRejoin()
        if (!alreadyUp) throw LinkException(LinkError.WifiJoinFailed)
        return Lease().also { leases += it }
    }

    override suspend fun join(accessPoint: AccessPoint): WifiLease {
        joined = accessPoint
        beforeJoin()
        return Lease().also { leases += it }
    }
}

internal class FakeLocation : LocationSource {
    override val access = MutableStateFlow(LocationAccess.Available)
    override var hasCoarse = true

    /** What looking finds, or null for nothing, which like on a phone takes half a minute to find out. */
    val fix = MutableStateFlow<GeoFix?>(null)

    /** What only the satellites find, if that is something else. */
    var preciseFix: GeoFix? = null
    var known: GeoFix? = null

    /** Each time the phone looked: whether it was with the satellites. */
    val looks = mutableListOf<Boolean>()
    val moved = MutableSharedFlow<Unit>()

    override fun last() = known

    override suspend fun current(precise: Boolean): GeoFix? {
        looks += precise
        return preciseFix?.takeIf { precise } ?: withTimeoutOrNull(30.seconds) { fix.filterNotNull().first() }
    }

    override suspend fun awaitMovement() {
        moved.first()
    }
}

internal class FakeStore(var record: PairingRecord? = null) : PairingStore {
    override fun load() = record
    override fun save(record: PairingRecord?) {
        this.record = record
    }

    override fun clientGuid() = ByteArray(16) { it.toByte() }
}
