package dev.rangefinder.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.transformations
import dev.rangefinder.R
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.media.CameraFile
import dev.rangefinder.media.CameraImage
import dev.rangefinder.media.CameraItem
import dev.rangefinder.media.CameraLibrary
import dev.rangefinder.media.ImportedIndex
import dev.rangefinder.media.ImportedItem
import dev.rangefinder.media.ImportedThumbnail
import dev.rangefinder.media.LetterboxCrop
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.RequestPriority

/** The shape of most photos from this camera, until the real one is known. */
private const val DEFAULT_ASPECT_RATIO = 1.5f

internal fun aspectRatio(width: Int?, height: Int?): Float =
    // Panoramas would otherwise become a sliver or fill several screens.
    if (width == null || height == null || width <= 0 || height <= 0) DEFAULT_ASPECT_RATIO
    else (width.toFloat() / height).coerceIn(0.5f, 3f)

internal fun aspectRatio(info: MediaInfo?) = aspectRatio(info?.widthPx, info?.heightPx)

@Composable
internal fun CameraCell(
    item: CameraItem,
    square: Boolean,
    library: CameraLibrary,
    imported: State<ImportedIndex?>,
    imageLoader: ImageLoader,
) {
    val file by item.file.collectAsState()
    LaunchedEffect(item) {
        if (item.file.value != null) return@LaunchedEffect
        try {
            library.loadInfo(item, RequestPriority.VisibleThumbnail)
        } catch (_: CameraException) {
            // An unreadable file keeps its placeholder.
        }
    }
    val current = file
    val isImported by remember(current, imported) {
        derivedStateOf { current != null && imported.value?.find(current) != null }
    }
    CellFrame(current?.info?.fileName, current?.info?.kind, square, aspectRatio(current?.info), isImported) {
        if (current != null) CameraPhoto(item, current, imageLoader)
    }
}

/** The thumbnail at once, and the preview over it when it arrives. */
@Composable
private fun CameraPhoto(item: CameraItem, file: CameraFile, imageLoader: ImageLoader) {
    val context = LocalContext.current
    val thumbnail = remember(item, file.key) {
        ImageRequest.Builder(context)
            .data(CameraImage(item, file.key, Rendition.Thumbnail, RequestPriority.VisibleThumbnail))
            .allowHardware(false) // The crop needs to read its pixels.
            .transformations(LetterboxCrop(file.info.widthPx ?: 0, file.info.heightPx ?: 0))
            .build()
    }
    AsyncImage(thumbnail, null, imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    if (file.info.kind != MediaKind.Movie) {
        val preview = remember(item, file.key) {
            ImageRequest.Builder(context)
                .data(CameraImage(item, file.key, Rendition.Preview, RequestPriority.VisiblePreview))
                .crossfade(150)
                .build()
        }
        AsyncImage(preview, null, imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun ImportedCell(item: ImportedItem, square: Boolean, imageLoader: ImageLoader) {
    CellFrame(item.fileName, item.kind, square, aspectRatio(item.widthPx, item.heightPx), isImported = false) {
        val model = remember(item) { ImportedThumbnail(item) }
        AsyncImage(model, null, imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun CellFrame(
    fileName: String?,
    kind: MediaKind?,
    square: Boolean,
    aspectRatio: Float,
    isImported: Boolean,
    photo: @Composable BoxScope.() -> Unit,
) {
    val description = listOfNotNull(
        fileName ?: stringResource(R.string.library_cell_loading),
        if (kind == MediaKind.Raw) stringResource(R.string.library_badge_raw) else null,
        if (kind == MediaKind.Movie) stringResource(R.string.library_badge_movie) else null,
        if (isImported) stringResource(R.string.library_badge_imported) else null,
    ).joinToString()
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(if (square) 1f else aspectRatio)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics { contentDescription = description },
    ) {
        photo()
        Row(
            Modifier.align(Alignment.BottomEnd).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (kind == MediaKind.Raw) Badge(R.drawable.ic_library_raw)
            if (kind == MediaKind.Movie) Badge(R.drawable.ic_library_movie)
            if (isImported) Badge(R.drawable.ic_library_imported)
        }
    }
}

@Composable
private fun Badge(@DrawableRes icon: Int) {
    Icon(
        painterResource(icon),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), CircleShape)
            .padding(3.dp)
            .size(16.dp),
    )
}
