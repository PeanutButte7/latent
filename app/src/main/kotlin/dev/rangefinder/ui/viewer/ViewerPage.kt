package dev.rangefinder.ui.viewer

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.media.CameraFile
import dev.rangefinder.media.CameraImage
import dev.rangefinder.media.CameraItem
import dev.rangefinder.media.FullImage
import dev.rangefinder.media.ImportedItem
import dev.rangefinder.media.ImportedThumbnail
import dev.rangefinder.media.LibraryPhase
import dev.rangefinder.media.PhotoShape
import dev.rangefinder.media.PixelBox
import dev.rangefinder.media.Rendition
import dev.rangefinder.media.RequestPriority
import dev.rangefinder.media.aspectRatio
import dev.rangefinder.media.displaySize
import dev.rangefinder.media.turnedLike
import dev.rangefinder.ui.common.PhotoScale
import dev.rangefinder.ui.common.openInPhotos
import dev.rangefinder.ui.common.rememberReduceMotion
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

/** One entry of the list the viewer pages through. */
internal sealed interface ViewerEntry {
    val id: Long

    data class OnCamera(val item: CameraItem) : ViewerEntry {
        override val id get() = item.id
    }

    data class OnPhone(val item: ImportedItem) : ViewerEntry {
        override val id get() = item.id
    }
}

/** What is known about an entry right now. */
internal data class Photo(
    val item: CameraItem?,
    val file: CameraFile?,
    /** Which way up the image from the camera belongs. Null while unknown. */
    val shape: PhotoShape?,
    /** The full image on the phone, if there is one. */
    val copy: ImportedItem?,
) {
    val fileName get() = file?.info?.fileName ?: copy?.fileName
    val kind get() = file?.info?.kind ?: copy?.kind

    /** As displayed. The camera describes a portrait photo lying on its side. */
    private val size: Pair<Int?, Int?>? = when {
        file == null -> null
        shape != null -> turnedLike(shape, file.info)
        copy?.widthPx != null -> null
        else -> file.info.widthPx to file.info.heightPx
    }
    val width get() = size?.first ?: copy?.widthPx
    val height get() = size?.second ?: copy?.heightPx

    /** For the page before any image is there. */
    val aspectRatio: Float
        get() {
            val own = copy?.widthPx?.toFloat()?.div(copy.heightPx ?: 0)?.takeIf { it > 0 && it.isFinite() }
            return own ?: aspectRatio(file, shape)
        }

    /** Another app's copy may be reduced, and says nothing about the file on the camera. */
    val sizeBytes get() = file?.info?.sizeBytes ?: copy?.takeIf { file == null || it.isOurs }?.sizeBytes
    val takenAtMillis get() = file?.info?.capturedAtMillis ?: copy?.takenAtMillis
}

@Composable
internal fun rememberPhoto(entry: ViewerEntry): Photo = when (entry) {
    is ViewerEntry.OnPhone -> remember(entry) { Photo(null, null, null, entry.item) }
    is ViewerEntry.OnCamera -> {
        val file by entry.item.file.collectAsState()
        val shape by entry.item.shape.collectAsState()
        val index by LocalAppGraph.current.media.imported.index.collectAsState()
        val copy = remember(file, index) { file?.let { index?.find(it) } }
        remember(entry, file, shape, copy) { Photo(entry.item, file, shape, copy) }
    }
}

@Composable
internal fun ViewerPage(
    photo: Photo,
    isCurrent: Boolean,
    /** Whether swiping on in the same direction leads to this page. */
    isNext: Boolean,
    dismiss: DismissState,
    onZoomedChange: (Boolean) -> Unit,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
) {
    val media = LocalAppGraph.current.media
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val zoom = remember(scope, decay) { ZoomState(scope, decay) }
    val reduceMotion by rememberUpdatedState(rememberReduceMotion())
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnZoomedChange by rememberUpdatedState(onZoomedChange)

    // Neighbours are loaded ahead at a low priority. Asking again moves this one to the front.
    LaunchedEffect(photo.item, photo.copy == null, isCurrent) {
        val item = photo.item ?: return@LaunchedEffect
        val priority = if (isCurrent) RequestPriority.Viewer else RequestPriority.Nearby
        try {
            // Loading the preview reads the info as well if it has to, which costs the camera 140 ms.
            if (isCurrent && photo.copy == null) media.camera.load(item, Rendition.Preview, priority)
            else if (item.file.value == null) media.camera.loadInfo(item, priority)
        } catch (_: CameraException) {
            // The page keeps the best image it has.
        }
    }
    LaunchedEffect(isCurrent) {
        if (isCurrent) snapshotFlow { zoom.isZoomed }.collect { currentOnZoomedChange(it) } else zoom.reset()
    }

    val name = photo.fileName ?: stringResource(R.string.library_cell_loading)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(zoom, dismiss) {
                photoGestures(zoom, dismiss, { reduceMotion }, { currentOnTap() }, { currentOnDismiss() })
            }
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        val container = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // The decoded image knows its shape best.
        var decodedRatio by remember(photo.item, photo.copy?.id) { mutableFloatStateOf(0f) }
        val ratio = decodedRatio.takeIf { it > 0 } ?: photo.aspectRatio
        val fitted =
            if (container.width / container.height > ratio) Size(container.height * ratio, container.height)
            else Size(container.width, container.width / ratio)
        SideEffect {
            zoom.container = container
            zoom.content = fitted
            // Up to twice the photo's own pixels, but always enough to be worth a pinch.
            zoom.maxScale = ((photo.width ?: 0) * 2 / fitted.width).coerceIn(4f, 12f)
        }
        val size = with(LocalDensity.current) { fitted.width.toDp() to fitted.height.toDp() }
        val detail = rememberDetail(photo.copy, zoom)
        var hasImage by remember(photo.item, photo.copy?.id) { mutableStateOf(false) }
        Box(
            Modifier
                .requiredSize(size.first, size.second)
                .graphicsLayer {
                    // The one place where gestures become visible.
                    val shrink = if (reduceMotion) 1f else 1f - 0.15f * dismiss.progress
                    scaleX = zoom.scale * shrink
                    scaleY = zoom.scale * shrink
                    translationX = zoom.placement.offset.x
                    translationY = zoom.placement.offset.y + dismiss.offset
                }
                .drawWithContent {
                    drawContent()
                    detail.value?.let {
                        drawImage(
                            it.image,
                            dstOffset = IntOffset(
                                (it.part.left * this.size.width).roundToInt(),
                                (it.part.top * this.size.height).roundToInt(),
                            ),
                            dstSize = IntSize(
                                (it.part.width * this.size.width).roundToInt(),
                                (it.part.height * this.size.height).roundToInt(),
                            ),
                        )
                    }
                },
        ) {
            PhotoLayers(photo, isNext, onImage = { hasImage = true }, onSharpImage = { decodedRatio = it })
        }
        val library by media.camera.state.collectAsState()
        if (!hasImage && photo.copy == null && library.phase == LibraryPhase.Offline) {
            Text(
                stringResource(R.string.library_connect_hint),
                Modifier.padding(32.dp),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        if (photo.kind == MediaKind.Movie && photo.copy != null) {
            val context = LocalContext.current
            FilledTonalIconButton(
                onClick = { context.openInPhotos(photo.copy) },
                modifier = Modifier.size(IconButtonDefaults.largeContainerSize()),
            ) {
                Icon(painterResource(R.drawable.ic_library_movie), stringResource(R.string.viewer_open_photos))
            }
        }
    }
}

/** From blurry to sharp, each over the last: thumbnail, preview, and the full image if imported. */
@Composable
private fun PhotoLayers(
    photo: Photo,
    isNext: Boolean,
    onImage: () -> Unit,
    onSharpImage: (aspectRatio: Float) -> Unit,
) {
    val context = LocalContext.current
    val loader = LocalAppGraph.current.media.imageLoader
    val onSharp: (AsyncImagePainter.State.Success) -> Unit = {
        val image = it.result.image
        onImage()
        if (image.width > 0 && image.height > 0) onSharpImage(image.width.toFloat() / image.height)
    }
    val fill = Modifier.fillMaxSize()
    val item = photo.item
    val file = photo.file
    if (item != null && file != null && (photo.shape != null || file.info.kind == MediaKind.Movie)) {
        // Not before it is known which way up it belongs.
        val thumbnail = remember(item, file.key, photo.shape) {
            ImageRequest.Builder(context)
                .data(CameraImage(item, file.key, Rendition.Thumbnail, RequestPriority.VisibleThumbnail))
                .build()
        }
        val scale = remember(file, photo.shape) { PhotoScale(displaySize(file.info, photo.shape)) }
        AsyncImage(thumbnail, null, loader, fill, contentScale = scale, onSuccess = { onImage() })
    }
    if (item != null && file != null) {
        // RAW copies are the exception: the phone may not be able to open them.
        val replaced = photo.copy != null && photo.copy.kind != MediaKind.Raw
        if (file.info.kind != MediaKind.Movie && !replaced) {
            val preview = remember(item, file.key) {
                // Once this is the current page, it asks again with more urgency.
                val priority = if (isNext) RequestPriority.Nearby else RequestPriority.Ahead
                ImageRequest.Builder(context)
                    .data(CameraImage(item, file.key, Rendition.Preview, priority))
                    .crossfade(150)
                    .build()
            }
            AsyncImage(preview, null, loader, fill, contentScale = ContentScale.Fit, onSuccess = onSharp)
        }
    }
    val copy = photo.copy ?: return
    if (item == null) {
        val thumbnail = remember(copy) { ImportedThumbnail(copy) }
        AsyncImage(thumbnail, null, loader, fill, contentScale = ContentScale.Fit, onSuccess = { onImage() })
    }
    if (copy.kind != MediaKind.Movie) {
        // Decoded to the size of the screen; zooming in adds detail on top.
        val full = remember(copy) { ImageRequest.Builder(context).data(copy.uri).crossfade(150).build() }
        AsyncImage(full, null, loader, fill, contentScale = ContentScale.Fit, onSuccess = onSharp)
    }
}

/** A sharper piece of the photo, drawn over the part of it that is on screen. */
internal class Detail(val image: ImageBitmap, val part: Rect)

/** Decodes the visible part at screen resolution once the photo rests in a zoomed position. */
@Composable
private fun rememberDetail(copy: ImportedItem?, zoom: ZoomState) =
    remember(copy?.id, zoom) { mutableStateOf<Detail?>(null) }.also { detail ->
        val resolver = LocalContext.current.contentResolver
        LaunchedEffect(copy?.id, zoom) {
            if (copy == null || copy.kind == MediaKind.Movie) return@LaunchedEffect
            snapshotFlow { zoom.isZoomed }.first { it } // Most photos are never zoomed into.
            val full = FullImage.open(resolver, copy.uri) ?: return@LaunchedEffect
            try {
                snapshotFlow { zoom.placement }.collectLatest { placement ->
                    if (!zoom.isZoomed) {
                        detail.value = null
                        return@collectLatest
                    }
                    delay(120.milliseconds) // Starts over with every movement, so only runs at rest.
                    val part = visiblePart(placement, zoom.container, zoom.content, margin = 0.1f)
                    val region = PixelBox(
                        (part.left * full.width).toInt(), (part.top * full.height).toInt(),
                        (part.right * full.width).toInt(), (part.bottom * full.height).toInt(),
                    )
                    val sample = sampleSize(full.width / (zoom.content.width * placement.scale), region)
                    full.decode(region, sample)?.let { detail.value = Detail(it.asImageBitmap(), part) }
                }
                awaitCancellation()
            } finally {
                full.close()
            }
        }
    }

/**
 * The strongest reduction that still gives each screen pixel one of its own. [pixelsPerPixel] is
 * how many photo pixels fall on a screen pixel. Never decodes more than [MAX_DETAIL_PIXELS].
 */
internal fun sampleSize(pixelsPerPixel: Float, region: PixelBox): Int {
    val pixels = (region.right - region.left).toLong() * (region.bottom - region.top)
    var sample = 1
    while (sample * 2 <= pixelsPerPixel || pixels / (sample.toLong() * sample) > MAX_DETAIL_PIXELS) sample *= 2
    return sample
}

private const val MAX_DETAIL_PIXELS = 12_000_000L
