package dev.rangefinder.link.real

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.rangefinder.RangefinderApp
import dev.rangefinder.link.ReleaseAlarm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

/**
 * Talks to the system in the background: the first [cancel] comes while the app starts, when the main
 * thread has a first frame to draw. One call at a time, so that the last one wins.
 */
internal class AndroidReleaseAlarm(private val context: Context, private val scope: CoroutineScope) : ReleaseAlarm {
    private val inOrder = Dispatchers.IO.limitedParallelism(1)
    private val alarms by lazy { context.getSystemService(AlarmManager::class.java) }
    private val intent: PendingIntent by lazy {
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ReleaseWifiReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun set(after: Duration) {
        val time = SystemClock.elapsedRealtime() + after.inWholeMilliseconds
        scope.launch(inOrder) { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, time, intent) }
    }

    override fun cancel() {
        scope.launch(inOrder) { alarms.cancel(intent) }
    }
}
