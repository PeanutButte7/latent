package dev.rangefinder.media

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import dev.rangefinder.RangefinderApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Keeps the process alive and awake during imports. The work itself is in [ImportManager]. */
class ImportService : Service() {
    private val scope = MainScope()
    private var updates: Job? = null
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Rangefinder:import")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val media = (applicationContext as RangefinderApp).graph.media
        // Required after every start, even if the work ended in the meantime.
        try {
            ServiceCompat.startForeground(
                this,
                ImportNotifier.PROGRESS_ID,
                media.importNotifier.progress(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: IllegalStateException) {
            // Moved to the background just now, or the daily limit for this type is used up.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) media.imports.cancelAll()

        updates?.cancel()
        updates = scope.launch {
            combine(media.imports.phase, media.imports.queue, media.imports.progress) { phase, _, _ -> phase }
                .conflate()
                .collect { phase ->
                    if (phase == ImportPhase.Running) {
                        // Renewed as long as there is progress, so a hung transfer cannot drain the battery.
                        wakeLock.acquire(AWAKE.inWholeMilliseconds)
                        media.importNotifier.showProgress()
                        delay(500.milliseconds) // The system drops faster updates.
                    } else {
                        ServiceCompat.stopForeground(this@ImportService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        // Does nothing if another start is already on its way.
                        stopSelf(startId)
                    }
                }
        }
        return START_NOT_STICKY
    }

    /** The system's daily limit for this service type. The import runs on while the process lives. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
    }

    companion object {
        const val ACTION_CANCEL = "dev.rangefinder.media.CANCEL_IMPORTS"
        private val AWAKE = 3.minutes
    }
}
