package dev.rangefinder.media

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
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

internal fun mediaImageLoader(context: Context, camera: CameraLibrary): ImageLoader =
    ImageLoader.Builder(context)
        .components {
            add(Keyer<CameraImage> { data, _ -> "camera:${data.rendition}:${data.key.value}:${data.orientation}" })
            add(
                Fetcher.Factory<CameraImage> { data, options, _ -> CameraImageFetcher(data, options, camera) },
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

/**
 * The largest centred area of a [width] x [height] image with the photo's aspect ratio. Cameras store
 * 4:3 thumbnails by convention and pad 3:2 photos with black bars, which are left out this way.
 */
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
