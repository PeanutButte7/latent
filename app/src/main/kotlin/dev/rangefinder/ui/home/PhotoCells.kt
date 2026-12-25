package dev.rangefinder.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.layout.onSizeChanged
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
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.media.CameraFile
import dev.rangefinder.media.CameraImage
import dev.rangefinder.media.CameraItem
import dev.rangefinder.media.CameraLibrary
import dev.rangefinder.media.ImportedIndex
import dev.rangefinder.media.ImportedItem
import dev.rangefinder.media.ImportedThumbnail
import dev.rangefinder.media.LIKELY_ASPECT_RATIO
import dev.rangefinder.media.LetterboxCrop
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.RequestPriority
import dev.rangefinder.media.aspectRatio
import dev.rangefinder.media.displaySize
import dev.rangefinder.media.needsPreview

/** Beyond this a cell is a sliver or fills several screens. A longer panorama is shown whole inside it. */
private fun cellRatio(aspectRatio: Float) = aspectRatio.coerceIn(0.5f, 3f)

internal fun cameraAspectRatio(item: CameraItem) = cellRatio(aspectRatio(item.file.value, item.shape.value))

internal fun importedAspectRatio(item: ImportedItem): Float {
    val width = item.widthPx ?: 0
    val height = item.heightPx ?: 0
    return if (width > 0 && height > 0) cellRatio(width.toFloat() / height) else LIKELY_ASPECT_RATIO
}

/**
 * Shows the photo whole. Where the cell has the photo's shape but for the rounding, fills it, so
 * that no hairline of background is left at an edge.
 */
internal object WholePhoto : ContentScale {
    override fun computeScaleFactor(srcSize: Size, dstSize: Size): ScaleFactor {
        val x = dstSize.width / srcSize.width
        val y = dstSize.height / srcSize.height
        val whole = minOf(x, y)
        val filling = maxOf(x, y)
        val scale = if (filling < whole * 1.02f) filling else whole
        return ScaleFactor(scale, scale)
    }
}

private fun photoScale(square: Boolean) = if (square) ContentScale.Crop else WholePhoto

/** With [square] the photo is cropped to fill the cell, otherwise the cell has its shape. */
@Composable
internal fun CameraCell(
    item: CameraItem,
    library: CameraLibrary,
    imported: State<ImportedIndex?>,
    imageLoader: ImageLoader,
    square: Boolean,
    timer: GridTimer,
) {
    val file by item.file.collectAsState()
    LaunchedEffect(item) {
        try {
            library.prepareThumbnail(item)
        } catch (_: CameraException) {
            // An unreadable file keeps its placeholder.
        }
    }
    DisposableEffect(item) { onDispose { timer.onGone(item.id) } }
    val current = file
    val isImported by remember(current, imported) {
        derivedStateOf { current != null && imported.value?.find(current) != null }
    }
    CellFrame(current?.info?.fileName, current?.info?.kind, isImported) {
        if (current != null) CameraPhoto(item, current, imageLoader, square, timer)
    }
}

/**
 * The thumbnail as soon as it is known which way up it belongs, and the preview over it if the
 * cell is too large for a thumbnail. Until then the cell stays empty rather than sideways.
 */
@Composable
private fun CameraPhoto(
    item: CameraItem,
    file: CameraFile,
    imageLoader: ImageLoader,
    square: Boolean,
    timer: GridTimer,
) {
    val context = LocalContext.current
    val shape by item.shape.collectAsState()
    val thumbnailEdge by item.thumbnailEdge.collectAsState()
    var cellEdge by remember { mutableIntStateOf(0) }
    var hasThumbnail by remember(item, file.key) { mutableStateOf(false) }
    var hasPreview by remember(item, file.key) { mutableStateOf(false) }
    val isMovie = file.info.kind == MediaKind.Movie
    Box(Modifier.fillMaxSize().onSizeChanged { cellEdge = maxOf(it.width, it.height) }) {
        val sharpens = !isMovie && needsPreview(cellEdge, thumbnailEdge, shape, small = square)
        if (shape != null || isMovie) {
            val thumbnail = remember(item, file.key, shape) {
                ImageRequest.Builder(context)
                    .data(CameraImage(item, file.key, Rendition.Thumbnail, RequestPriority.VisibleThumbnail))
                    .allowHardware(false) // The crop needs to read its pixels.
                    .transformations(LetterboxCrop(displaySize(file.info, shape)))
                    .build()
            }
            AsyncImage(
                thumbnail, null, imageLoader, Modifier.fillMaxSize(), contentScale = photoScale(square),
                onSuccess = { hasThumbnail = true },
            )
        }
        if (sharpens) {
            val preview = remember(item, file.key) {
                ImageRequest.Builder(context)
                    .data(CameraImage(item, file.key, Rendition.Preview, RequestPriority.VisiblePreview))
                    .crossfade(150)
                    .build()
            }
            AsyncImage(
                preview, null, imageLoader, Modifier.fillMaxSize(), contentScale = photoScale(square),
                onSuccess = { hasPreview = true },
            )
        }
        if (hasThumbnail || hasPreview) {
            LaunchedEffect(sharpens, hasPreview) { timer.onPicture(item.id, isSharp = !sharpens || hasPreview) }
        }
    }
}

@Composable
internal fun ImportedCell(item: ImportedItem, imageLoader: ImageLoader, square: Boolean) {
    val context = LocalContext.current
    CellFrame(item.fileName, item.kind, isImported = false) {
        val thumbnail = remember(item) {
            ImageRequest.Builder(context)
                .data(ImportedThumbnail(item))
                .allowHardware(false)
                .transformations(LetterboxCrop(item.widthPx ?: 0, item.heightPx ?: 0))
                .build()
        }
        AsyncImage(thumbnail, null, imageLoader, Modifier.fillMaxSize(), contentScale = photoScale(square))
    }
}

@Composable
private fun CellFrame(
    fileName: String?,
    kind: MediaKind?,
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
            .fillMaxSize()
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
