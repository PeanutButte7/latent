package dev.rangefinder.link.real

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.rangefinder.MainActivity
import dev.rangefinder.R
import dev.rangefinder.RangefinderApp
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.link.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the process and its access to the location alive while geotagging is on and a camera is
 * paired. [LinkEngine] does the work; this ends itself when it is no longer needed.
 */
class GeotagService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = (applicationContext as RangefinderApp).graph
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.link_geotag_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
        val notification = notification(textFor(graph.link.geotagging.value, graph.link.state.value))
        // Even when about to stop: Android crashes the app if a started service does not do this.
        if (!enterForeground(notification) { graph.diagnostics.log("geo", it) }) {
            stopSelf()
            return START_NOT_STICKY
        }

        val link = graph.link as? RealCameraLink
        if (link == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (watcher == null) {
            graph.diagnostics.log("geo", "Service started")
            watcher = scope.launch {
                launch {
                    combine(link.geotagging, link.state, ::textFor).distinctUntilChanged().collect {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION, notification(it))
                    }
                }
                link.geotagServiceNeeded.collectLatest { needed ->
                    if (!needed) {
                        // When Android restarts the process, the setting takes a moment to load.
                        delay(2.seconds)
                        stopSelf()
                    }
                }
            }
        }
        return START_STICKY
    }

    /** The app was swiped away. Its activity is not always told, but this service is. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        (applicationContext as RangefinderApp).graph.onAppClosed()
    }

    override fun onDestroy() {
        hasLocationType = null
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Location counts only if permitted, and not when Android restarts the service in the
     * background without the background permission. The camera link alone is always allowed.
     */
    private fun enterForeground(notification: Notification, log: (String) -> Unit): Boolean {
        val link = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val located = LinkPermissions.location.any {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
        val types = listOfNotNull(
            (link or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION).takeIf { located },
            link,
        )
        for (type in types) {
            try {
                startForeground(NOTIFICATION, notification, type)
                hasLocationType = type != link
                return true
            } catch (e: SecurityException) {
                log("Service type $type refused: ${e.message}")
            } catch (e: IllegalStateException) {
                log("Service type $type refused: ${e.message}")
            }
        }
        return false
    }

    private fun textFor(geotag: GeotagState, state: LinkState): Int = when {
        geotag is GeotagState.Active -> R.string.link_geotag_active
        state is LinkState.Blocked -> R.string.link_geotag_blocked
        state is LinkState.Bluetooth || state is LinkState.Wifi -> R.string.link_geotag_waiting_for_fix
        else -> R.string.link_geotag_waiting_for_camera
    }

    private fun notification(text: Int): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_link_geotag)
            .setContentTitle(getString(R.string.link_geotag_title))
            .setContentText(getString(text))
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()

    companion object {
        private const val CHANNEL = "geotagging"
        private const val NOTIFICATION = 4801

        /** Null while the service is not running. */
        private var hasLocationType: Boolean? = null

        /**
         * Starts the service, or restarts it to add the location type.
         * Throws [IllegalStateException] when the app is in the background.
         */
        internal fun start(context: Context, withLocation: Boolean) {
            val running = hasLocationType
            if (running == true || (running == false && !withLocation)) return
            context.startForegroundService(Intent(context, GeotagService::class.java))
        }
    }
}
