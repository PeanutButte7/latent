package dev.rangefinder.ui.common

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.rangefinder.R
import dev.rangefinder.media.ImportedItem

private const val GOOGLE_PHOTOS = "com.google.android.apps.photos"

fun Context.sharePhoto(item: ImportedItem) {
    val send = Intent(Intent.ACTION_SEND).setType(item.mimeType).putExtra(Intent.EXTRA_STREAM, item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The clip data is what carries the read permission through the system's share sheet.
    send.clipData = ClipData.newRawUri(null, item.uri)
    startActivity(Intent.createChooser(send, null))
}

/** Google Photos if it is installed, otherwise whatever shows this kind of file. */
fun Context.openInPhotos(item: ImportedItem) {
    val view = Intent(Intent.ACTION_VIEW)
        .setDataAndType(item.uri, item.mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(Intent(view).setPackage(GOOGLE_PHOTOS))
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(view)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.viewer_no_app, Toast.LENGTH_SHORT).show()
        }
    }
}
