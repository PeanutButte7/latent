package dev.rangefinder.link

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import dev.rangefinder.MainActivity
import dev.rangefinder.R
import dev.rangefinder.RangefinderApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Shows what [GeotagWatchdog] has to say as a notification that can be heard, on a channel of its own.
 * It alerts once for each problem and goes away when that is over.
 */
internal class GeotagWarnings(
    private val context: Context,
    states: StateFlow<GeotagState>,
    enabled: Flow<Boolean>,
    scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java) }
    private val alarms by lazy { context.getSystemService(AlarmManager::class.java) }
    private var watchdog = GeotagWatchdog()

    private var shown: GeotagWait? = null

    /** One from an earlier life of the app may still be there. */
    private var mayBeShown = true
    private var alarmIsSet = false
    private var wasOn = false
    private val wakeUps = MutableStateFlow(0)

    init {
        scope.launch {
            combine(states, enabled, wakeUps) { state, on, _ -> state to on }.collectLatest { (state, on) ->
                if (!on) {
                    watchdog = GeotagWatchdog()
                    setAlarm(null)
                    // Off from the start: nothing to take back, and an app that starts has better things to do.
                    if (wasOn) clear()
                    return@collectLatest
                }
                wasOn = true
                tell(watchdog.check(state, now()), state)
                val left = watchdog.changesIn(state, now())
                setAlarm(left)
                if (left == null) return@collectLatest
                // For as long as the phone is awake; the alarm is for when it is not.
                delay(left)
                tell(watchdog.check(state, now()), state)
                setAlarm(null)
            }
        }
    }

    private fun now() = System.currentTimeMillis()

    /** The alarm went off. */
    fun wake() {
        alarmIsSet = false
        wakeUps.update { it + 1 }
    }

    private fun tell(problem: GeotagWait?, state: GeotagState) {
        when {
            // Just started and nothing known yet: what an earlier life of the app said may well still hold.
            problem == null -> if (shown != null || state !is GeotagState.Waiting) clear()
            problem != shown -> show(problem)
        }
    }

    private fun clear() {
        if (!mayBeShown) return
        if (shown != null) log("Warning taken back: $shown")
        notifications.cancel(NOTIFICATION)
        shown = null
        mayBeShown = false
    }

    private fun show(problem: GeotagWait) {
        log("Warning: $problem")
        createChannel(context)
        // Another problem is to be heard as well. The same one after a restart is not.
        if (shown != null) notifications.cancel(NOTIFICATION)
        val text = context.getString(problem.problem)
        notifications.notify(
            NOTIFICATION,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_link_geotag)
                .setContentTitle(context.getString(R.string.link_geotag_problem_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 0, whereToFix(problem), PendingIntent.FLAG_IMMUTABLE))
                .setCategory(Notification.CATEGORY_ERROR)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build(),
        )
        shown = problem
        mayBeShown = true
    }

    private fun whereToFix(problem: GeotagWait): Intent =
        if (problem == GeotagWait.LocationOff) Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        else Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_GEOTAGGING)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Only ever set while something is wrong and not yet reported. Null takes it back. */
    private fun setAlarm(afterMillis: Long?) {
        if (afterMillis == null && !alarmIsSet) return
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, GeotagWarningReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        if (afterMillis == null) alarms.cancel(intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + afterMillis, intent)
        alarmIsSet = afterMillis != null
    }

    companion object {
        const val CHANNEL = "geotagging_problems"
        private const val NOTIFICATION = 4802

        /** Before the settings can lead to it. Does nothing the second time. */
        fun createChannel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL, context.getString(R.string.link_geotag_problem_channel), NotificationManager.IMPORTANCE_HIGH,
            ).apply { enableVibration(true) },
        )
    }
}

class GeotagWarningReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        (context.applicationContext as RangefinderApp).graph.geotagWarnings.wake()
}
