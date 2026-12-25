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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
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
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.RequestPriority
import dev.rangefinder.media.aspectRatio
import dev.rangefinder.media.displaySize
import dev.rangefinder.media.needsPreview
import dev.rangefinder.ui.common.PhotoScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Beyond this a cell is a sliver or fills several screens. A longer panorama is shown whole inside it. */
private fun cellRatio(aspectRatio: Float) = aspectRatio.coerceIn(0.5f, 3f)

internal fun cameraAspectRatio(item: CameraItem) = cellRatio(aspectRatio(item.file.value, item.shape.value))

internal fun importedAspectRatio(item: ImportedItem): Float {
    val width = item.widthPx ?: 0
    val height = item.heightPx ?: 0
    return if (width > 0 && height > 0) cellRatio(width.toFloat() / height) else LIKELY_ASPECT_RATIO
}

/** With [square] the photo is cropped to fill the cell, otherwise the cell has its shape. */
@Composable
internal fun CameraCell(
    item: CameraItem,
    library: CameraLibrary,
    imported: State<ImportedIndex?>,
    imageLoader: ImageLoader,
    square: Boolean,
    timer: GridTimer,
    sheen: Sheen,
) {
    val file by item.file.collectAsState()
    val color by item.color.collectAsState()
    // 0 while the cell is only being prepared, off screen: then the camera has more urgent things to do.
    var cellEdge by remember(item) { mutableIntStateOf(0) }
    // It has a picture, or something of it could not be read, and there may never be one.
    var isSettled by remember(item) { mutableStateOf(false) }
    val isWaiting = rememberIsWaiting(item, isSettled)
    LaunchedEffect(item) {
        // With its shape known the picture loads right away, and there is nothing to find out first.
        if (item.shape.value != null) return@LaunchedEffect
        snapshotFlow { cellEdge > 0 }.collectLatest { isOnScreen ->
            ignoringUnreadable({ isSettled = true }) {
                library.prepareThumbnail(item, if (isOnScreen) RequestPriority.VisibleThumbnail else RequestPriority.Ahead)
            }
        }
    }
    DisposableEffect(item) { onDispose { timer.onGone(item.id) } }
    if (color != null) LaunchedEffect(item) { timer.onContent(item.id, CellContent.Color) }
    val current = file
    val isImported by remember(current, imported) {
        derivedStateOf { current != null && imported.value?.find(current) != null }
    }
    CellFrame(
        current?.info?.fileName,
        current?.info?.kind,
        isImported,
        Modifier.onPlaced { cellEdge = maxOf(it.size.width, it.size.height) },
        color?.let { Color(OPAQUE or it) } ?: MaterialTheme.colorScheme.surfaceContainerHighest,
        sheen.takeIf { isWaiting },
    ) {
        if (current != null) {
            CameraPhoto(item, current, library, imageLoader, square, cellEdge, timer, isWaiting) { isSettled = true }
        }
    }
}

/**
 * Whether a cell shows the sheen: not for pictures that are there in no time, as in a scroll past photos
 * that are on the phone, and until the picture has faded in over it.
 */
@Composable
private fun rememberIsWaiting(item: Any, isSettled: Boolean): Boolean {
    var isWaiting by remember(item) { mutableStateOf(false) }
    LaunchedEffect(item, isSettled) {
        delay(if (isSettled) FADE_MS.toLong() else SHEEN_AFTER_MS)
        isWaiting = !isSettled
    }
    return isWaiting
}

private const val FADE_MS = 150
private const val SHEEN_AFTER_MS = 200L

private const val OPAQUE = 0xFF shl 24

/** A file the camera cannot read keeps its placeholder. */
private suspend fun ignoringUnreadable(onUnreadable: () -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (_: CameraException) {
        onUnreadable()
    }
}

/**
 * The thumbnail as soon as it is known which way up it belongs, and the preview over it if the
 * cell is too large for a thumbnail. Until then the cell shows its colour rather than a photo sideways.
 */
@Composable
private fun CameraPhoto(
    item: CameraItem,
    file: CameraFile,
    library: CameraLibrary,
    imageLoader: ImageLoader,
    square: Boolean,
    cellEdge: Int,
    timer: GridTimer,
    /** Long enough for the picture to fade in rather than appear at once. */
    hasWaited: Boolean,
    /** There is a picture now, or one could not be had. */
    onSettled: () -> Unit,
) {
    val context = LocalContext.current
    val shape by item.shape.collectAsState()
    val thumbnailEdge by item.thumbnailEdge.collectAsState()
    var hasThumbnail by remember(item, file.key) { mutableStateOf(false) }
    var hasPreview by remember(item, file.key) { mutableStateOf(false) }
    val isMovie = file.info.kind == MediaKind.Movie
    val wantsPreview = !isMovie && needsPreview(cellEdge, thumbnailEdge, shape, small = square)
    if (wantsPreview && shape == null) {
        LaunchedEffect(item) {
            ignoringUnreadable(onSettled) { library.learnOrientation(item, RequestPriority.VisiblePreview) }
            // An image that does not even say its size: there is nothing more to try.
            if (item.shape.value == null) onSettled()
        }
    }
    Box(Modifier.fillMaxSize()) {
        val sharpens = wantsPreview && shape != null
        if (shape != null || isMovie) {
            val thumbnail = remember(item, file.key, shape) {
                ImageRequest.Builder(context)
                    .data(CameraImage(item, file.key, Rendition.Thumbnail, RequestPriority.VisibleThumbnail))
                    // UNVERIFIED on a phone: in graphics memory from the start, as is the default, may be
                    // cheaper to draw. On the emulator that made decoding 40% dearer and flings no smoother.
                    // Leave this out and compare `dumpsys gfxinfo` for a fling at 3 columns.
                    .allowHardware(false)
                    // Decided once: a scroll past photos that are on the phone has no use for fades.
                    .crossfade(if (hasWaited) FADE_MS else 0)
                    .build()
            }
            val scale = remember(file, shape, square) { PhotoScale(displaySize(file.info, shape), square) }
            AsyncImage(
                thumbnail, null, imageLoader, Modifier.fillMaxSize(), contentScale = scale,
                onSuccess = {
                    hasThumbnail = true
                    onSettled()
                },
                onError = { if (!sharpens) onSettled() },
            )
        }
        if (sharpens) {
            val preview = remember(item, file.key) {
                ImageRequest.Builder(context)
                    .data(CameraImage(item, file.key, Rendition.Preview, RequestPriority.VisiblePreview))
                    .crossfade(FADE_MS)
                    .build()
            }
            AsyncImage(
                preview, null, imageLoader, Modifier.fillMaxSize(), contentScale = PhotoScale(null, square),
                onSuccess = {
                    hasPreview = true
                    onSettled()
                },
                onError = { onSettled() },
            )
        }
        if (hasThumbnail || hasPreview) {
            LaunchedEffect(sharpens, hasPreview) {
                timer.onContent(item.id, if (sharpens && !hasPreview) CellContent.Picture else CellContent.Sharpest)
            }
        }
    }
}

@Composable
internal fun ImportedCell(item: ImportedItem, imageLoader: ImageLoader, square: Boolean, sheen: Sheen) {
    val context = LocalContext.current
    var isSettled by remember(item) { mutableStateOf(false) }
    val isWaiting = rememberIsWaiting(item, isSettled)
    CellFrame(item.fileName, item.kind, isImported = false, sheen = sheen.takeIf { isWaiting }) {
        val thumbnail = remember(item) {
            ImageRequest.Builder(context)
                .data(ImportedThumbnail(item))
                .crossfade(FADE_MS)
                .build()
        }
        val scale = PhotoScale(item.widthPx?.let { width -> item.heightPx?.let { width to it } }, square)
        AsyncImage(
            thumbnail, null, imageLoader, Modifier.fillMaxSize(), contentScale = scale,
            onSuccess = { isSettled = true },
            onError = { isSettled = true },
        )
    }
}

@Composable
private fun CellFrame(
    fileName: String?,
    kind: MediaKind?,
    isImported: Boolean,
    modifier: Modifier = Modifier,
    placeholder: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    /** Passes over the placeholder while the cell waits; null if it does not. */
    sheen: Sheen? = null,
    photo: @Composable BoxScope.() -> Unit,
) {
    val description = listOfNotNull(
        fileName ?: stringResource(R.string.library_cell_loading),
        if (kind == MediaKind.Raw) stringResource(R.string.library_badge_raw) else null,
        if (kind == MediaKind.Movie) stringResource(R.string.library_badge_movie) else null,
        if (isImported) stringResource(R.string.library_badge_imported) else null,
    ).joinToString()
    Box(
        modifier
            .fillMaxSize()
            .background(placeholder)
            .then(if (sheen != null) Modifier.sheen(sheen, placeholder) else Modifier)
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
