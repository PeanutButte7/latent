package dev.rangefinder.link.real

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.rangefinder.RangefinderApp
import dev.rangefinder.link.ReleaseAlarm
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Android stops the app's own timers soon after it leaves the screen; this wakes it up again. */
class ReleaseWifiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as RangefinderApp).graph
        val pending = goAsync()
        graph.scope.launch {
            try {
                // Android allows a receiver about ten.
                withTimeoutOrNull(8.seconds) { graph.wifiKeeper.release() }
            } finally {
                pending.finish()
            }
        }
    }
}

internal class AndroidReleaseAlarm(private val context: Context) : ReleaseAlarm {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val intent: PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, ReleaseWifiReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )

    override fun set(after: Duration) = alarms.setAndAllowWhileIdle(
        AlarmManager.ELAPSED_REALTIME_WAKEUP,
        SystemClock.elapsedRealtime() + after.inWholeMilliseconds,
        intent,
    )

    override fun cancel() = alarms.cancel(intent)
}
