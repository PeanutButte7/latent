package dev.latent.ui.pairing

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** Whether Bluetooth is switched on, kept up to date. */
@Composable
internal fun rememberBluetoothOn(): Boolean {
    val context = LocalContext.current
    var on by remember(context) { mutableStateOf(context.isBluetoothOn()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                on = context.isBluetoothOn()
            }
        }
        // Exported, because on some phones the Bluetooth app sends this and not the system process. Only they may.
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        on = context.isBluetoothOn()
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}

/** Without an adapter there is nothing to switch on: an emulator, where only the demo runs. */
private fun Context.isBluetoothOn(): Boolean =
    getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled ?: true
