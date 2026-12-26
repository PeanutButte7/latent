package dev.rangefinder.ui.viewer

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.RequestPriority
import dev.rangefinder.media.ShotDetails
import dev.rangefinder.media.readShotDetails
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoSheet(photo: Photo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val shot by rememberShotDetails(photo)
    ModalBottomSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Line(R.string.viewer_info_name, photo.fileName)
            Line(R.string.viewer_info_date, photo.takenAtMillis?.let(::formatDate))
            val width = photo.width
            val height = photo.height
            if (width != null && height != null) {
                Line(R.string.viewer_info_dimensions, stringResource(R.string.viewer_info_dimensions_value, width, height))
            }
            Line(R.string.viewer_info_size, photo.sizeBytes?.let { Formatter.formatShortFileSize(context, it) })
            photo.copy?.let { copy ->
                // Of a photo on the camera, the copy here may be a smaller one that another app fetched.
                val dimensions = if (photo.file == null || copy.widthPx == null || copy.heightPx == null) null
                else stringResource(R.string.viewer_info_dimensions_value, copy.widthPx, copy.heightPx)
                val size = if (photo.file == null) null else Formatter.formatShortFileSize(context, copy.sizeBytes)
                Line(R.string.viewer_info_folder, listOfNotNull(copy.folder.trimEnd('/').ifEmpty { null }, dimensions, size).joinToString("\n"))
            }
            Line(
                R.string.viewer_info_exposure,
                shot?.run { listOfNotNull(shutterSpeed, aperture, iso, exposureCompensation, focalLength) }
                    ?.joinToString("  "),
            )
        }
    }
}

/** Leaves out what is not known. */
@Composable
private fun Line(label: Int, value: String?) {
    if (value.isNullOrEmpty()) return
    ListItem(
        overlineContent = { Text(stringResource(label)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) { Text(value) }
}

/** From the full image if it is on the phone, otherwise from the camera's preview. */
@Composable
private fun rememberShotDetails(photo: Photo) = LocalAppGraph.current.media.camera.let { camera ->
    val resolver = LocalContext.current.contentResolver
    produceState<ShotDetails?>(null, photo) {
        value = when {
            photo.kind == MediaKind.Movie -> null
            photo.copy != null -> readShotDetails { resolver.openInputStream(photo.copy.uri) }
            photo.item != null -> try {
                val preview = camera.load(photo.item, Rendition.Preview, RequestPriority.Viewer)
                readShotDetails { preview.inputStream() }
            } catch (_: CameraException) {
                null
            }
            else -> null
        }
    }
}

private fun formatDate(millis: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
