package dev.rangefinder.link.real

import android.Manifest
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
import androidx.core.content.edit
import dev.rangefinder.MainActivity
import dev.rangefinder.R
import dev.rangefinder.RangefinderApp
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.GeotagWait
import dev.rangefinder.link.LinkPermissions
import dev.rangefinder.link.problem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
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
        createChannels(this)
        val notification = notification(graph.link.geotagging.value)
        // Null when Android restarts the service by itself, which it may do at any time.
        val startedOnScreen = intent?.getBooleanExtra(ON_SCREEN, false) == true
        // Even when about to stop: Android crashes the app if a started service does not do this.
        if (!enterForeground(notification, startedOnScreen) { graph.diagnostics.log("geo", it) }) {
            onRefused()
            stopSelf()
            return START_NOT_STICKY
        }

        val link = graph.link as? RealCameraLink
        if (link == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (watcher == null) {
            graph.diagnostics.log("geo", "Service started, $status, ${if (intent == null) "by Android" else "by the app"}")
            watcher = scope.launch {
                launch {
                    combine(link.geotagging, graph.settings.geotagNotification) { state, shown ->
                        isHidden = !shown
                        // One that is hidden always says the same: an update would bring back what the user swiped away.
                        shown to if (shown) textFor(state) else 0
                    }.distinctUntilChanged().collect {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION, notification(link.geotagging.value))
                    }
                }
                link.geotagServiceNeeded.collectLatest { needed ->
                    if (!needed) {
                        // When Android restarts the process, the setting takes a moment to load and to arrive.
                        graph.settings.geotagging.first()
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
        if (status != ServiceStatus.Refused) _running.value = ServiceStatus.Stopped
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Location counts only if permitted, and only from the screen or with the background permission.
     * Android 14 refuses it otherwise; before that it agrees, and then says nothing about locations that
     * never come. The camera link alone is always allowed.
     */
    private fun enterForeground(notification: Notification, startedOnScreen: Boolean, log: (String) -> Unit): Boolean {
        val link = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        val located = granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            (startedOnScreen || granted(LinkPermissions.backgroundLocation))
        val types = listOfNotNull(
            (link or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION).takeIf { located },
            link,
        )
        for (type in types) {
            try {
                startForeground(NOTIFICATION, notification, type)
                _running.value = if (type == link) ServiceStatus.WithoutLocation else ServiceStatus.WithLocation
                return true
            } catch (e: SecurityException) {
                log("Service type $type refused: ${e.message}")
            } catch (e: IllegalStateException) {
                log("Service type $type refused: ${e.message}")
            }
        }
        return false
    }

    private fun textFor(state: GeotagState): Int = when (state) {
        GeotagState.Off -> R.string.link_geotag_waiting_for_camera
        is GeotagState.Active -> R.string.link_geotag_active
        is GeotagState.Waiting -> when (state.reason) {
            GeotagWait.Camera -> R.string.link_geotag_waiting_for_camera
            GeotagWait.Wifi -> R.string.link_geotag_wifi
            GeotagWait.Request -> R.string.link_geotag_waiting_for_request
            GeotagWait.Fix -> R.string.link_geotag_waiting_for_fix
            else -> state.reason.problem
        }
    }

    /** Whether the user wants to see as little as possible of it. In a file of its own: Android gives no time to read the settings. */
    private var isHidden: Boolean
        get() = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getBoolean(HIDDEN, false)
        set(value) = getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit { putBoolean(HIDDEN, value) }

    private fun notification(state: GeotagState): Notification {
        val hidden = isHidden
        return Notification.Builder(this, if (hidden) QUIET_CHANNEL else CHANNEL)
            .setSmallIcon(R.drawable.ic_link_geotag)
            .setContentTitle(getString(R.string.link_geotag_title))
            .setContentText(if (hidden) null else getString(textFor(state)))
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setCategory(Notification.CATEGORY_SERVICE)
            // Without it, Android 13 and later lets the user swipe it away while the service goes on.
            .setOngoing(!hidden)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        private const val CHANNEL = "geotagging"
        private const val NOTIFICATION = 4801

        private const val PREFERENCES = "geotag_service"
        private const val HIDDEN = "hidden"
        private const val ON_SCREEN = "on_screen"

        /**
         * For those who do not want to see it. Android raises the lowest importance to low the first time a
         * foreground service uses it (NotificationManagerService, the same from Android 12 to 16), so by itself
         * this only makes the notification silent, short and possible to swipe away. But once it has been
         * shown the user can switch this channel off for good, and the service goes on without one.
         */
        const val QUIET_CHANNEL = "geotagging_quiet"

        /** Both exist from the start, as an importance cannot be changed later. Does nothing the second time. */
        fun createChannels(context: Context) {
            fun channel(id: String, name: Int, importance: Int) =
                NotificationChannel(id, context.getString(name), importance).apply { setShowBadge(false) }
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                listOf(
                    channel(CHANNEL, R.string.link_geotag_channel, NotificationManager.IMPORTANCE_LOW),
                    channel(QUIET_CHANNEL, R.string.link_geotag_quiet_channel, NotificationManager.IMPORTANCE_MIN),
                ),
            )
        }

        private val _running = MutableStateFlow(ServiceStatus.Stopped)
        internal val running: StateFlow<ServiceStatus> = _running.asStateFlow()
        private val status get() = _running.value

        /** Android did not allow the service. One that runs already is not affected. */
        internal fun onRefused() {
            if (status == ServiceStatus.Stopped) _running.value = ServiceStatus.Refused
        }

        /**
         * Starts the service, or restarts it to add the location type.
         * Throws [IllegalStateException] when the app is in the background.
         */
        internal fun start(context: Context, withLocation: Boolean, onScreen: Boolean) {
            if (status == ServiceStatus.WithLocation || (status == ServiceStatus.WithoutLocation && !withLocation)) return
            context.startForegroundService(Intent(context, GeotagService::class.java).putExtra(ON_SCREEN, onScreen))
        }
    }
}
