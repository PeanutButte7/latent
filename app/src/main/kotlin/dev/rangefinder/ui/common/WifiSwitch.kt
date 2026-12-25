package dev.rangefinder.ui.common

import android.content.Intent
import android.net.wifi.WifiManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Has the user turn on the phone's Wi-Fi, which apps may not do themselves, and calls [onReady] once
 * it is on, so that connecting takes one tap and not two.
 */
@Composable
internal fun rememberWifiSwitch(onReady: () -> Unit): () -> Unit {
    val wifi = LocalContext.current.applicationContext.getSystemService(WifiManager::class.java)
    val panel = rememberLauncherForActivityResult(StartActivityForResult()) { if (wifi.isWifiEnabled) onReady() }
    return { if (wifi.isWifiEnabled) onReady() else panel.launch(Intent(Settings.Panel.ACTION_WIFI)) }
}
