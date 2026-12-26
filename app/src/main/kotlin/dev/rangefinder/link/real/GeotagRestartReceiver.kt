package dev.rangefinder.link.real

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.rangefinder.RangefinderApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * Brings geotagging back after the phone has restarted or the app was updated: two of the few moments
 * at which Android lets an app start such a service without being opened.
 *
 * Having the process is enough, since [RealCameraLink] starts the service as soon as it has read that
 * geotagging is on. This keeps the process until then.
 */
class GeotagRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val graph = (context.applicationContext as RangefinderApp).graph
        val pending = goAsync()
        graph.scope.launch {
            try {
                if (!graph.settings.geotagging.first() || graph.link.paired.value == null) return@launch
                graph.diagnostics.log("geo", "Started by ${intent.action}")
                withTimeoutOrNull(8.seconds) { GeotagService.running.first { it != ServiceStatus.Stopped } }
            } finally {
                pending.finish()
            }
        }
    }
}
