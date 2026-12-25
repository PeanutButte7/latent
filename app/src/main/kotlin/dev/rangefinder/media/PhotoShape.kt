package dev.rangefinder.media

import dev.rangefinder.camera.JpegHeader
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.isTurned
import dev.rangefinder.camera.readJpegHeader
import dev.rangefinder.camera.withOrientation
import kotlin.math.abs

/**
 * Which way up a photo belongs, as learned from one of its renditions. The camera's own file info
 * cannot be trusted for this: it describes the pixels as stored, and the X100V stores portrait
 * photos lying on their side.
 */
data class PhotoShape(
    /** EXIF orientation that turns the stored pixels upright, 1..8. */
    val orientation: Int,
    /** Size of the rendition it was learned from, as displayed. */
    val width: Int,
    val height: Int,
) {
    val isPortrait get() = height > width
}

/** Before anything is known about a photo: this camera's owner mostly shoots portrait. */
const val LIKELY_ASPECT_RATIO = 2f / 3f

/**
 * What a thumbnail reveals. Null if it lies down without a word about it: then it is either a
 * landscape photo or a portrait one on its side. An orientation of 1 on such a thumbnail counts as
 * no word either, unless the camera is known to mark the ones that are ([marksTurned]).
 */
internal fun shapeFromThumbnail(header: JpegHeader, info: MediaInfo, marksTurned: Boolean = false): PhotoShape? {
    val orientation = header.orientation ?: 1
    val lying = orientation == 1 && header.height <= header.width
    if (lying && !(marksTurned && header.orientation == 1)) return null
    val shape = shapeOf(header, info)
    // The camera may pad thumbnails to 4:3, so trust only which way round they are.
    val (photoWidth, photoHeight) = turnedLike(shape, info) ?: return shape
    val (width, height) = croppedSize(shape.width, shape.height, photoWidth, photoHeight)
    return shape.copy(width = width, height = height)
}

/**
 * What the camera's info about a file reveals. Null if it says nothing, or that the photo is upright,
 * which may be all it ever says. Only to be believed once a preview has confirmed one: [InfoOrientation].
 */
internal fun shapeFromInfo(info: MediaInfo): PhotoShape? {
    val orientation = info.orientation ?: return null
    if (info.kind == MediaKind.Movie) return null
    val width = info.widthPx?.takeIf { it > 0 } ?: 3
    val height = info.heightPx?.takeIf { it > 0 } ?: 2
    return if (isTurned(orientation)) PhotoShape(orientation, minOf(width, height), maxOf(width, height))
    else PhotoShape(orientation, width, height)
}

/**
 * Whether the orientation in a file's info can be believed. A camera may leave it out, or always say
 * "upright", so it counts from the moment a preview agreed with it about a turned photo.
 *
 * UNVERIFIED: whether an X100V fills it in. The lines "Orientation in the file info" in the log tell.
 * If it does not, or gets it wrong, orientations are learned from previews, a second for each photo.
 */
internal enum class InfoOrientation {
    Unproven, Proven, Wrong;

    /** After seeing a preview or original with [header] of the photo that [info] describes. */
    fun compared(info: MediaInfo, header: JpegHeader): InfoOrientation {
        val claimed = info.orientation ?: return this
        val actual = header.orientation ?: 1
        return when {
            // Turned already, so that there is nothing left for its header to say.
            isTurned(claimed) && actual == 1 && header.height > header.width -> this
            claimed != actual -> Wrong
            this == Unproven && isTurned(actual) -> Proven
            else -> this
        }
    }
}

/** What a preview or an original reveals: they carry an orientation if they need one. */
internal fun shapeOf(header: JpegHeader, info: MediaInfo): PhotoShape {
    val orientation = header.orientation ?: 1
    val known = header.width > 0 && header.height > 0
    // Without an image size, assume the info describes the pixels as stored.
    val width = if (known) header.width else info.widthPx?.takeIf { it > 0 } ?: 3
    val height = if (known) header.height else info.heightPx?.takeIf { it > 0 } ?: 2
    return if (isTurned(orientation)) PhotoShape(orientation, height, width) else PhotoShape(orientation, width, height)
}

/** The size the camera reported, the way round the photo is displayed. Null if it reported none. */
internal fun turnedLike(shape: PhotoShape, info: MediaInfo): Pair<Int, Int>? {
    val width = info.widthPx?.takeIf { it > 0 } ?: return null
    val height = info.heightPx?.takeIf { it > 0 } ?: return null
    return if ((height > width) != shape.isPortrait) height to width else width to height
}

/** Size as displayed, or null while it is unknown whether the photo is portrait or landscape. */
fun displaySize(info: MediaInfo, shape: PhotoShape?): Pair<Int, Int>? {
    if (shape == null) {
        val width = info.widthPx ?: 0
        val height = info.heightPx ?: 0
        // A portrait size cannot be a photo on its side, but a landscape one can. Movies are not turned.
        val certain = width > 0 && height > 0 && (height > width || info.kind == MediaKind.Movie)
        return if (certain) width to height else null
    }
    val seen = shape.width to shape.height
    val reported = turnedLike(shape, info) ?: return seen
    // Rounded to fewer pixels, a preview is a little off. A real difference means the info is wrong.
    val difference = ratio(reported) / ratio(seen)
    return if (abs(difference - 1) < 0.02f) reported else seen
}

/** The best guess at any moment, for laying out a cell before its image is there. */
fun aspectRatio(file: CameraFile?, shape: PhotoShape?): Float =
    file?.let { displaySize(it.info, shape) }?.let(::ratio)
        ?: if (file?.info?.kind == MediaKind.Movie) 16f / 9f else LIKELY_ASPECT_RATIO

private fun ratio(size: Pair<Int, Int>) = size.first.toFloat() / size.second

/**
 * Whether a cell needs the preview, which takes a second to fetch, or the thumbnail will do. Sizes
 * are long edges in pixels; [thumbnail] is null until it was fetched, and 0 if there is none. In a
 * [small] cell any thumbnail is sharp enough.
 */
fun needsPreview(cell: Int, thumbnail: Int?, shape: PhotoShape?, small: Boolean = false): Boolean = when {
    thumbnail == null || cell <= 0 -> false
    shape == null -> true // Also the only way left to find out which way up it belongs.
    small && thumbnail > 0 -> false
    else -> thumbnail * MAX_ENLARGEMENT < cell
}

/** More than this looks soft next to a photo shown at its own size. */
private const val MAX_ENLARGEMENT = 1.25f

/**
 * Makes sure decoders turn [jpeg] upright, by telling them what was learned from another rendition
 * if this one does not say it itself.
 */
internal fun upright(jpeg: ByteArray, shape: PhotoShape?): ByteArray {
    if (shape == null || shape.orientation == 1) return jpeg
    val header = readJpegHeader(jpeg) ?: return jpeg
    val saysItself = (header.orientation ?: 1) != 1
    val alreadyTurned = isTurned(shape.orientation) && (header.height > header.width) == shape.isPortrait
    return if (saysItself || alreadyTurned) jpeg else withOrientation(jpeg, shape.orientation)
}
