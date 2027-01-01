package dev.latent.ui.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import dev.latent.BuildConfig
import dev.latent.R
import dev.latent.diag.DiagnosticsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** All but the end of a Bluetooth address, which is enough to tell two cameras apart. */
private val ADDRESS_START = Regex("\\b(?:[0-9A-Fa-f]{2}:){4}(?=[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}\\b)")

/** The text file shared from Settings: a header about app and phone, then the log. People post it in public. */
internal fun diagnosticsReport(
    log: String,
    created: LocalDateTime,
    appVersion: String,
    androidVersion: String,
    phoneModel: String,
): String = buildString {
    appendLine("Latent diagnostics")
    appendLine("Created: ${created.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))}")
    appendLine("App: $appVersion")
    appendLine("Android: $androidVersion")
    appendLine("Phone: $phoneModel")
    appendLine()
    appendLine(log.replace(ADDRESS_START, "xx:xx:xx:xx:").ifBlank { "The log is empty." })
}

internal val appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

/** Writes the report to the cache directory and returns a share sheet intent for it. */
internal suspend fun DiagnosticsLog.createShareIntent(context: Context): Intent = withContext(Dispatchers.IO) {
    val report = diagnosticsReport(
        log = dump(),
        created = LocalDateTime.now(ZoneId.systemDefault()),
        appVersion = appVersion,
        androidVersion = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        phoneModel = "${Build.MANUFACTURER} ${Build.MODEL}",
    )
    // The directory name must match res/xml/file_paths.xml.
    val file = File(context.cacheDir, "diagnostics/latent-log.txt")
    file.parentFile?.mkdirs()
    file.writeText(report)

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.settings_log_subject))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The share sheet itself reads the file through the clip data, for its preview.
    send.clipData = ClipData.newRawUri(null, uri)
    Intent.createChooser(send, null)
}
