package dev.latent.ui.common

import android.content.ActivityNotFoundException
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
    val context = LocalContext.current
    val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    val panel = rememberLauncherForActivityResult(StartActivityForResult()) { if (wifi.isWifiEnabled) onReady() }
    return {
        if (wifi.isWifiEnabled) {
            onReady()
        } else {
            try {
                panel.launch(Intent(Settings.Panel.ACTION_WIFI))
            } catch (_: ActivityNotFoundException) {
                context.openSystemPage(Settings.ACTION_WIFI_SETTINGS)
            }
        }
    }
}
