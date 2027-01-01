// Android specifics learned from Fudge (Bluetooth.kt).
package dev.latent.link.real

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@SuppressLint("MissingPermission")
internal class AndroidBleConnection(
    private val device: BluetoothDevice,
    private val log: LinkLog,
) : BleConnection {
    @Volatile
    private var gatt: BluetoothGatt? = null
    private val connected = CompletableDeferred<Unit>()
    private val closed = CompletableDeferred<Unit>()
    private val released = AtomicBoolean(false)

    /** The camera changed its services: the known handles are no longer valid. */
    @Volatile
    private var servicesChanged = false

    private val queue = GattQueue(onStuck = { shutDown("$it got no answer") })
    private val incoming = Channel<GattNotification>(Channel.UNLIMITED)
    override val notifications = incoming.receiveAsFlow()

    override val isOpen get() = connected.isCompleted && !closed.isCompleted
    override val address: String get() = device.address
    override val isBonded
        get() = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)

    suspend fun open(context: Context, background: Boolean, timeout: Duration) {
        log.log(TAG, "Connecting to ${device.address.withoutIdentity()}, background=$background")
        val started = TimeSource.Monotonic.markNow()
        @Suppress("DEPRECATION") // Its replacement needs a newer Android than this app supports.
        gatt = bluetoothCall {
            device.connectGatt(context, background, callback, BluetoothDevice.TRANSPORT_LE)
        } ?: throw BleException(BleException.Kind.Unavailable, "Bluetooth is off")
        // The callback may already have reported a failure, with nothing to close yet.
        if (released.get()) gatt?.close()
        withTimeoutOrNull(timeout) { connected.await() }
            ?: throw BleException(BleException.Kind.Timeout, "Connecting timed out")

        val connectedAt = TimeSource.Monotonic.markNow()
        hurry(true)
        // The 23-byte geotag does not fit the default packet size. furble's stack negotiates by
        // itself; Fudge does not ask.
        // UNVERIFIED: that the camera accepts this. Look for "mtu" in the log.
        try {
            execute(OP_MTU, OPERATION_TIMEOUT) { it.requestMtu(MTU) }
        } catch (e: BleException) {
            if (closed.isCompleted) throw e
        }
        rediscoverServices()
        log.log(
            "timing",
            "bluetooth: connected after ${(connectedAt - started).inWholeMilliseconds} ms (background=$background), " +
                "services ${connectedAt.elapsedNow().inWholeMilliseconds} ms",
        )
    }

    override fun hurry(on: Boolean) {
        val priority = if (on) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        try {
            gatt?.requestConnectionPriority(priority)
        } catch (e: SecurityException) {
            log.log(TAG, "Connection priority: ${e.message}")
        }
    }

    override suspend fun rediscoverServices() {
        servicesChanged = false
        execute(OP_SERVICES, DISCOVERY_TIMEOUT) { it.discoverServices() }
        gatt?.services?.forEach { service ->
            log.log(TAG, "Service ${service.uuid}: ${service.characteristics.joinToString { "${it.uuid}" }}")
        }
    }

    override fun has(ref: GattRef) = find(ref) != null

    private fun find(ref: GattRef): BluetoothGattCharacteristic? =
        gatt?.getService(ref.service)?.getCharacteristic(ref.characteristic)

    private suspend fun require(ref: GattRef): BluetoothGattCharacteristic {
        if (servicesChanged) rediscoverServices()
        return find(ref) ?: throw BleException(BleException.Kind.Unsupported, "Camera has no ${ref.label}")
    }

    override suspend fun read(ref: GattRef): ByteArray {
        val characteristic = require(ref)
        return logged("Read $ref", ref) {
            execute(readOp(ref.characteristic), OPERATION_TIMEOUT) { it.readCharacteristic(characteristic) }
        }
    }

    override suspend fun write(ref: GattRef, value: ByteArray) {
        val characteristic = require(ref)
        val withResponse = characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val type = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        logged("Write $ref ${loggable(ref.characteristic, value)}", ref) {
            execute(writeOp(ref.characteristic), OPERATION_TIMEOUT) { gatt ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(characteristic, value, type) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    with(characteristic) {
                        writeType = type
                        setValue(value)
                        gatt.writeCharacteristic(this)
                    }
                }
            }
        }
    }

    override suspend fun subscribe(ref: GattRef, indicate: Boolean) {
        val characteristic = require(ref)
        fun offers(property: Int) = characteristic.properties and property != 0
        // UNVERIFIED: furble uses indications for ind1-3, Fudge asks for notifications everywhere.
        // The characteristic's own properties decide; the preference only breaks a tie.
        val canIndicate = offers(BluetoothGattCharacteristic.PROPERTY_INDICATE)
        val useIndication = canIndicate &&
            (indicate || !offers(BluetoothGattCharacteristic.PROPERTY_NOTIFY))
        val value = if (useIndication) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        val descriptor = characteristic.getDescriptor(CLIENT_CONFIGURATION)
            ?: throw BleException(BleException.Kind.Unsupported, "${ref.label} cannot be subscribed to")
        logged("Subscribe $ref ${if (useIndication) "indications" else "notifications"}", ref) {
            execute(descriptorOp(ref.characteristic), OPERATION_TIMEOUT) { gatt ->
                gatt.setCharacteristicNotification(characteristic, true) &&
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        with(descriptor) {
                            setValue(value)
                            gatt.writeDescriptor(this)
                        }
                    }
            }
        }
    }

    override suspend fun bond() {
        if (isBonded) return
        log.log(TAG, "Bonding")
        // It also refuses while bonding that the camera has asked for is already under way.
        if (!bluetoothCall { device.createBond() || device.bondState != BluetoothDevice.BOND_NONE }) {
            throw BleException(BleException.Kind.PairingRejected, "Android refused to bond")
        }
        // Polled: simpler than the broadcast and it cannot be missed.
        var started = false
        val bonded = withTimeoutOrNull(BOND_TIMEOUT) {
            while (true) {
                when (bluetoothCall { device.bondState }) {
                    BluetoothDevice.BOND_BONDED -> return@withTimeoutOrNull true
                    BluetoothDevice.BOND_BONDING -> started = true
                    else -> if (started || closed.isCompleted) return@withTimeoutOrNull false
                }
                delay(200.milliseconds)
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }
        log.log(TAG, "Bonded: ${bonded ?: "timed out"}")
        when (bonded) {
            true -> Unit
            false -> throw BleException(BleException.Kind.PairingRejected, "Bonding was rejected")
            null -> throw BleException(BleException.Kind.Timeout, "Bonding timed out")
        }
    }

    override suspend fun awaitClosed() = closed.await()

    override fun close() = shutDown("Closed by the app")

    private fun shutDown(reason: String) {
        if (!released.compareAndSet(false, true)) return
        log.log(TAG, "Disconnected: $reason")
        queue.close(reason)
        connected.completeExceptionally(BleException(BleException.Kind.Disconnected, reason))
        closed.complete(Unit)
        incoming.close()
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: SecurityException) {
            log.log(TAG, "Closing failed: ${e.message}")
        }
    }

    private suspend fun execute(
        operation: String,
        timeout: Duration,
        start: (BluetoothGatt) -> Boolean,
    ): ByteArray = queue.execute(operation, timeout) {
        val gatt = gatt ?: return@execute false
        bluetoothCall { start(gatt) }
    }

    private suspend fun logged(what: String, ref: GattRef, block: suspend () -> ByteArray): ByteArray =
        try {
            block().also { log.log(TAG, "$what: ok ${loggable(ref.characteristic, it)}") }
        } catch (e: BleException) {
            log.log(TAG, "$what: ${e.message}")
            throw e
        }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            log.log(TAG, "Connection state $newState, status $status")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                shutDown("GATT status $status")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            log.log(TAG, "mtu $mtu, status $status")
            queue.complete(OP_MTU, status)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) =
            queue.complete(OP_SERVICES, status)

        override fun onServiceChanged(gatt: BluetoothGatt) {
            log.log(TAG, "Services changed")
            servicesChanged = true
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) = queue.complete(readOp(characteristic.uuid), status, value)

        @Deprecated("Called before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            queue.complete(readOp(characteristic.uuid), status, characteristic.value ?: ByteArray(0))
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) = queue.complete(writeOp(characteristic.uuid), status)

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) = queue.complete(descriptorOp(descriptor.characteristic.uuid), status)

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            log.log(TAG, "Notified ${characteristic.uuid} ${loggable(characteristic.uuid, value)}")
            incoming.trySend(GattNotification(characteristic.uuid, value.copyOf()))
        }

        @Deprecated("Called before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            onCharacteristicChanged(gatt, characteristic, characteristic.value ?: ByteArray(0))
        }
    }

    private companion object {
        const val TAG = "ble"
        const val MTU = 517
        const val OP_MTU = "mtu"
        const val OP_SERVICES = "discover services"
        val CLIENT_CONFIGURATION: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Long enough for Android to encrypt the connection first, where that is needed. */
        val OPERATION_TIMEOUT = 10.seconds
        val DISCOVERY_TIMEOUT = 20.seconds
        val BOND_TIMEOUT = 45.seconds

        fun readOp(uuid: UUID) = "read $uuid"
        fun writeOp(uuid: UUID) = "write $uuid"
        fun descriptorOp(uuid: UUID) = "subscribe $uuid"
    }
}
