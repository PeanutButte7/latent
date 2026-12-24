package dev.rangefinder.media

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okio.Buffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Coil model for an image on the camera. [priority] is not part of what makes two of them equal. */
class CameraImage(
    val item: CameraItem,
    val key: MediaKey,
    val rendition: Rendition,
    val priority: RequestPriority,
) {
    /** A thumbnail may not say which way up it belongs, so the decoded image depends on this. */
    internal val orientation = if (rendition == Rendition.Thumbnail) item.shape.value?.orientation else null

    override fun equals(other: Any?) =
        other is CameraImage && other.item === item && other.key == key && other.rendition == rendition &&
            other.orientation == orientation

    override fun hashCode() = 31 * key.hashCode() + rendition.hashCode()
}

/** Coil model for a small image of an imported photo or movie, from the system's own cache. */
data class ImportedThumbnail(val item: ImportedItem)

internal fun mediaImageLoader(context: Context, camera: CameraLibrary): ImageLoader =
    ImageLoader.Builder(context)
        .components {
            add(Keyer<CameraImage> { data, _ -> "camera:${data.rendition}:${data.key.value}:${data.orientation}" })
            add(
                Fetcher.Factory<CameraImage> { data, options, _ -> CameraImageFetcher(data, options, camera) },
            )
            add(
                Keyer<ImportedThumbnail> { data, _ -> "imported:${data.item.id}:${data.item.sizeBytes}" },
            )
            add(
                Fetcher.Factory<ImportedThumbnail> { data, options, _ -> ImportedThumbnailFetcher(data.item, options) },
            )
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
        // Camera images have their own cache, and everything else is already on the phone.
        .diskCache(null)
        .build()

private class CameraImageFetcher(
    private val data: CameraImage,
    private val options: Options,
    private val camera: CameraLibrary,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val jpeg = camera.load(data.item, data.rendition, data.priority)
        return SourceFetchResult(
            source = ImageSource(Buffer().write(jpeg), options.fileSystem),
            mimeType = "image/jpeg",
            dataSource = DataSource.DISK,
        )
    }
}

private class ImportedThumbnailFetcher(
    private val item: ImportedItem,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val signal = CancellationSignal()
        val onCancel = currentCoroutineContext()[Job]?.invokeOnCompletion { signal.cancel() }
        try {
            val bitmap = options.context.contentResolver.loadThumbnail(item.uri, Size(EDGE, EDGE), signal)
            ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
        } finally {
            onCancel?.dispose()
        }
    }

    private companion object {
        /** The largest size the system keeps ready-made. */
        const val EDGE = 512
    }
}

/**
 * Cuts a thumbnail down to the shape of the photo. Cameras store 4:3 thumbnails by convention
 * and pad 3:2 photos with black bars, which would show until the preview arrives.
 */
class LetterboxCrop(private val photoWidth: Int, private val photoHeight: Int) : Transformation() {
    /** [size] is as displayed, or null if unknown. */
    constructor(size: Pair<Int, Int>?) : this(size?.first ?: 0, size?.second ?: 0)

    override val cacheKey = "letterbox:$photoWidth:$photoHeight"

    override suspend fun transform(input: Bitmap, size: coil3.size.Size): Bitmap {
        val (width, height) = croppedSize(input.width, input.height, photoWidth, photoHeight)
        if (width == input.width && height == input.height) return input
        return Bitmap.createBitmap(input, (input.width - width) / 2, (input.height - height) / 2, width, height)
    }
}

/** The largest centred area of a [width] x [height] image with the photo's aspect ratio. */
internal fun croppedSize(width: Int, height: Int, photoWidth: Int, photoHeight: Int): Pair<Int, Int> {
    if (photoWidth <= 0 || photoHeight <= 0) return width to height
    // One lies on its side: this is not letterboxing, and cropping would lose most of the image.
    if ((width >= height) != (photoWidth >= photoHeight)) return width to height
    val actual = width.toFloat() / height
    val wanted = photoWidth.toFloat() / photoHeight
    return when {
        abs(actual - wanted) < 0.02f * wanted -> width to height
        actual > wanted -> (height * wanted).roundToInt().coerceIn(1, width) to height
        else -> width to (width / wanted).roundToInt().coerceIn(1, height)
    }
}
