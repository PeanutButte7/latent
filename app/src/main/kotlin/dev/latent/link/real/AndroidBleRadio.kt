// Android specifics learned from Fudge (Bluetooth.kt).
package dev.latent.link.real

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Permissions are checked through [AndroidAccess]; a late revocation surfaces as [BleException]. */
@SuppressLint("MissingPermission")
internal class AndroidBleRadio(
    private val context: Context,
    scope: CoroutineScope,
    private val access: AndroidAccess,
    private val log: LinkLog,
) : BleRadio {
    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _status = MutableStateFlow(currentStatus())
    override val status: StateFlow<RadioStatus> = _status.asStateFlow()

    /**
     * Devices as scanned. Unlike ones made from an address string they know their address type,
     * without which connecting to an unbonded camera with a random address fails.
     */
    private val scanned = ConcurrentHashMap<String, BluetoothDevice>()

    init {
        // Exported, because the Bluetooth app that sends this is not part of the system process.
        // Only the system may send it.
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = refresh()
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        scope.launch { access.changes.collect { refresh() } }
    }

    private fun currentStatus() = when {
        !access.bluetooth -> RadioStatus.MissingPermission
        adapter?.isEnabled != true -> RadioStatus.BluetoothOff
        else -> RadioStatus.Ready
    }

    override fun refresh() {
        val current = currentStatus()
        if (current != RadioStatus.Ready) scanned.clear()
        _status.value = current
    }

    override fun scan(): Flow<SeenCamera> = scan(ScanSettings.SCAN_MODE_LOW_LATENCY)

    private fun scan(mode: Int): Flow<SeenCamera> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner ?: throw unavailable("Bluetooth is off")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                result.toSeenCamera()?.let { trySend(it) }
            }

            override fun onBatchScanResults(results: List<ScanResult>) {
                results.forEach { result -> result.toSeenCamera()?.let { trySend(it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                close(unavailable("Scan failed with code $errorCode"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(mode).build()
        bluetoothCall { scanner.startScan(scanFilters, settings, callback) }
        log.log(TAG, "Scan started")
        awaitClose {
            try {
                scanner.stopScan(callback)
                log.log(TAG, "Scan stopped")
            } catch (e: IllegalStateException) {
                log.log(TAG, "Scan ended with Bluetooth: ${e.message}")
            } catch (e: SecurityException) {
                log.log(TAG, "Scan ended with its permission: ${e.message}")
            }
        }
    }

    private fun ScanResult.toSeenCamera(): SeenCamera? {
        val record = scanRecord ?: return null
        val advertisement = FujiAdvertisement.parse(
            manufacturerData = record.getManufacturerSpecificData(Fuji.COMPANY_ID),
            services = record.serviceUuids.orEmpty().map { it.uuid },
        ) ?: return null
        scanned[device.address] = device
        val name = record.deviceName ?: runCatching { device.name }.getOrNull()
        return SeenCamera(device.address, name, rssi, advertisement)
    }

    override suspend fun connect(
        address: String,
        name: String?,
        whenAvailable: Boolean,
        timeout: Duration,
    ): BleConnection {
        val adapter = adapter ?: throw unavailable("No Bluetooth")
        val known = bluetoothCall { knownDevice(adapter, address, name) }
        // A background connection only works for devices whose address type Android knows.
        val device = known
            ?: if (whenAvailable) scanFor(address, name, timeout) else adapter.getRemoteDevice(address)
        // A camera that was just seen answers a direct connection, which is much quicker.
        val background = whenAvailable && known != null
        val connection = AndroidBleConnection(device, log)
        try {
            connection.open(context, background, if (background) timeout else minOf(timeout, DIRECT_TIMEOUT))
            return connection
        } catch (e: Throwable) {
            connection.close()
            if (!background) scanned.remove(device.address)
            throw e
        }
    }

    private fun knownDevice(adapter: BluetoothAdapter, address: String, name: String?): BluetoothDevice? {
        val bonded = adapter.bondedDevices.orEmpty()
        // UNVERIFIED: a secure camera may advertise under a private address that Android replaces
        // by its permanent one after bonding, so fall back to the name. Compare the address in
        // "Found" log lines before pairing with the one after restarting the phone.
        return bonded.firstOrNull { it.address == address }
            ?: scanned[address]
            ?: bonded.firstOrNull { name != null && it.name == name }
            ?: adapter.getRemoteDevice(address).takeIf { it.type != BluetoothDevice.DEVICE_TYPE_UNKNOWN }
    }

    private suspend fun scanFor(address: String, name: String?, timeout: Duration): BluetoothDevice {
        log.log(TAG, "Android does not know ${address.withoutIdentity()}; scanning for it")
        val seen = withTimeoutOrNull(timeout) {
            scan(ScanSettings.SCAN_MODE_LOW_POWER).first {
                it.address == address || (name != null && it.name == name)
            }
        } ?: throw BleException(BleException.Kind.Timeout, "Camera not seen")
        return scanned[seen.address] ?: throw unavailable("Bluetooth was turned off")
    }

    override suspend fun removeBond(address: String) {
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull() ?: return
        try {
            if (device.bondState == BluetoothDevice.BOND_NONE) return
            log.log(TAG, "Removing the bond with ${address.withoutIdentity()}")
            // Not public, but the only way short of sending the user to the Bluetooth settings.
            device.javaClass.getMethod("removeBond").invoke(device)
            withTimeoutOrNull(5.seconds) {
                while (device.bondState != BluetoothDevice.BOND_NONE) delay(200.milliseconds)
            } ?: log.log(TAG, "Bond still there; remove it in the Bluetooth settings")
        } catch (e: ReflectiveOperationException) {
            log.log(TAG, "Could not remove the bond: $e")
        } catch (e: SecurityException) {
            log.log(TAG, "Could not remove the bond: $e")
        }
    }

    private companion object {
        const val TAG = "ble"
        val DIRECT_TIMEOUT = 15.seconds

        val scanFilters: List<ScanFilter> = buildList {
            // Any payload; some phones reject a filter with an empty one.
            add(
                ScanFilter.Builder()
                    .setManufacturerData(Fuji.COMPANY_ID, byteArrayOf(0), byteArrayOf(0))
                    .build(),
            )
            Fuji.advertisedServices.forEach {
                add(ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build())
            }
        }
    }
}

private fun unavailable(message: String, cause: Throwable? = null) =
    BleException(BleException.Kind.Unavailable, message, cause)

/** Turns what Android throws for a revoked permission or a dead stack into a [BleException]. */
internal inline fun <T> bluetoothCall(block: () -> T): T = try {
    block()
} catch (e: SecurityException) {
    throw BleException(BleException.Kind.Unavailable, "Permission missing", e)
} catch (e: IllegalStateException) {
    throw BleException(BleException.Kind.Unavailable, "Bluetooth is off", e)
}
