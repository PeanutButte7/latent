package dev.rangefinder.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.rangefinder.MainActivity
import dev.rangefinder.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** Starts [ImportService] while imports run, and says how they ended. */
internal class ImportNotifier(
    private val context: Context,
    private val imports: ImportManager,
    scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    init {
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.library_channel_imports),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        scope.launch {
            var previous = ImportPhase.Idle
            imports.phase.collectLatest { phase ->
                when (phase) {
                    ImportPhase.Running -> {
                        notifications.cancel(RESULT_ID)
                        startService()
                    }
                    ImportPhase.RemoteOpen -> showPaused(R.string.library_import_paused_remote)
                    ImportPhase.Waiting -> {
                        // Not for the moment it takes to get the photos back from Remote.
                        delay(2.seconds)
                        if (previous != ImportPhase.Idle) showPaused(R.string.library_import_paused)
                    }
                    ImportPhase.Idle -> if (previous != ImportPhase.Idle) showResult()
                }
                previous = phase
            }
        }
    }

    private fun startService() {
        try {
            context.startForegroundService(Intent(context, ImportService::class.java))
        } catch (e: IllegalStateException) {
            // Not allowed from the background. The import still runs while the process lives.
            log("Import service not started: $e")
        }
    }

    fun progress(): Notification {
        val queue = imports.queue.value
        val fraction = queue.fraction(imports.progress.value)
        val cancel = PendingIntent.getService(
            context, 0,
            Intent(context, ImportService::class.java).setAction(ImportService.ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return base()
            .setContentTitle(context.getString(R.string.library_importing, queue.position, queue.total))
            .setProgress(100, (fraction * 100).toInt(), false)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, context.getString(R.string.library_cancel_import), cancel)
            .build()
    }

    fun showProgress() = notifications.notify(PROGRESS_ID, progress())

    private fun showPaused(title: Int) {
        val left = imports.queue.value.remaining
        notifications.notify(
            RESULT_ID,
            base()
                .setContentTitle(context.getString(title))
                .setContentText(context.resources.getQuantityString(R.plurals.library_import_left, left, left))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun showResult() {
        val queue = imports.queue.value
        val lines = queue.resultLines(context.resources)
        if (lines.isEmpty()) return notifications.cancel(RESULT_ID)
        val details = lines.drop(1).joinToString("\n")
        notifications.notify(
            RESULT_ID,
            base()
                .setContentTitle(lines.first())
                .setContentText(details.ifEmpty { null })
                .setStyle(NotificationCompat.BigTextStyle().bigText(details))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun base(): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_library_download)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
    }

    companion object {
        const val PROGRESS_ID = 4101
        private const val RESULT_ID = 4102
        private const val CHANNEL = "imports"
    }
}
