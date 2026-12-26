package dev.rangefinder.ui.settings

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rangefinder.link.GeotagWarnings
import dev.rangefinder.link.real.GeotagService

/** What the user has set in Android about the notifications of geotagging. */
internal data class Notices(
    /** False if the app may show none at all. */
    val allowed: Boolean,
    val quietIsOff: Boolean,
    val canWarn: Boolean,
)

/** Read again whenever the user comes back, as from the pages below. Android does not tell of changes. */
@Composable
internal fun rememberNotices(): Notices {
    val context = LocalContext.current
    var notices by remember(context) { mutableStateOf(context.readNotices()) }
    LifecycleResumeEffect(context) {
        notices = context.readNotices()
        onPauseOrDispose {}
    }
    return notices
}

private fun Context.readNotices(): Notices {
    val manager = getSystemService(NotificationManager::class.java)
    fun isOff(channel: String) = manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE
    return Notices(manager.areNotificationsEnabled(), isOff(GeotagService.QUIET_CHANNEL), !isOff(GeotagWarnings.CHANNEL))
}

internal fun Context.openChannelSettings(channel: String) = open(
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channel),
)

internal fun Context.openNotificationSettings() =
    open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

private fun Context.open(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // Nothing better to offer.
    }
}
