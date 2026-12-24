package dev.rangefinder.ui.common

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import dev.rangefinder.R
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.media.ImportedItem

private const val GOOGLE_PHOTOS = "com.google.android.apps.photos"

fun Context.sharePhotos(items: List<ImportedItem>) {
    if (items.isEmpty()) return
    val uris = ArrayList<Uri>(items.map { it.uri })
    val type = when {
        items.all { it.mimeType == items[0].mimeType } -> items[0].mimeType
        items.none { it.kind == MediaKind.Movie } -> "image/*"
        else -> "*/*"
    }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    // The clip data is what carries the read permission through the system's share sheet.
    val clip = ClipData.newRawUri(null, uris[0])
    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
    send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).clipData = clip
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
