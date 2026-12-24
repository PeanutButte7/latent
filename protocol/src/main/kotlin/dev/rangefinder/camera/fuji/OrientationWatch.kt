// Property names from gphoto/libgphoto2 (camlibs/ptp2/ptp.h).
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.cameraOrientation
import dev.rangefinder.camera.readJpegHeader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Finds out from what the camera says all the time how it is being held.
 *
 * Nobody has documented which part of that follows the camera, so everything that might is written
 * to the log each time it changes, as `orientation candidate <what>=<value>`. Turning a camera once
 * with live view on shows which it is. Only the [Source]s also turn the picture.
 */
internal class OrientationWatch(private val log: (String) -> Unit, private val trust: Trust) {
    /** What is believed, the best first. */
    enum class Source {
        // UNVERIFIED: that live-view frames carry an EXIF orientation which follows the camera.
        LiveViewExif,

        // UNVERIFIED: that D109 can be read, follows the camera, and has one of the values in [read].
        DetectedRotation,
    }

    /**
     * Sources that have said "turned" at least once. Until then "landscape" may well be a value that
     * never changes, or a switch in a menu, and must not outweigh what the photos say. Kept by the
     * connector, so that it outlives a session.
     */
    class Trust {
        private val sources = mutableSetOf<Source>()

        @Synchronized
        fun add(source: Source) = sources.add(source)

        @Synchronized
        operator fun contains(source: Source) = source in sources
    }

    private val _orientation = MutableStateFlow<CameraOrientation?>(null)

    /** Null while no trusted source has said anything. */
    val orientation: StateFlow<CameraOrientation?> = _orientation.asStateFlow()

    private val seen = HashMap<String, String>()
    private val said = HashMap<Source, CameraOrientation>()
    private val headerChanges = HashMap<Int, Int>()

    /** [body] is the packet around [jpeg], without its length field. */
    @Synchronized
    fun onFrame(jpeg: ByteArray, body: ByteArray) {
        val header = readJpegHeader(jpeg)
        val exif = header?.orientation?.takeIf { it in 1..8 }
        if (note("live-view EXIF", "$exif")) believe(Source.LiveViewExif, cameraOrientation(exif))
        // A camera might also turn the picture itself, or say so by its shape.
        if (header != null && header.width > 0) note("live-view size", "${header.width}x${header.height}")
        for (at in 0 until minOf(body.size - jpeg.size, MAX_HEADER)) {
            // Bytes 4 to 7 count frames.
            val changes = headerChanges[at] ?: 0
            if (at in 4..7 || changes > MAX_CHANGES) continue
            if (!note("live-view header[$at]", "%02x".format(body[at]))) continue
            headerChanges[at] = changes + 1
            if (changes == MAX_CHANGES) log("orientation candidate live-view header[$at] changes all the time: ignored")
        }
    }

    /** Values the camera has listed or was asked for. */
    @Synchronized
    fun onProperties(props: Map<Int, Long>) {
        for ((code, value) in props) {
            if (code in EXPLAINED || !note(hex(code), hex(value))) continue
            if (code == Prop.DETECT_IMAGE_ROTATION) believe(Source.DetectedRotation, read(value))
        }
    }

    /** What the camera says about the photo it has just taken. Not live, but known to be true. */
    @Synchronized
    fun onPhoto(what: String, value: String) = log("orientation candidate photo $what=$value")

    /** True if [value] is new. */
    private fun note(what: String, value: String): Boolean {
        if (seen.put(what, value) == value) return false
        log("orientation candidate $what=$value")
        return true
    }

    private fun believe(source: Source, orientation: CameraOrientation?) {
        if (orientation == null) said -= source else said[source] = orientation
        if (orientation != null && orientation != CameraOrientation.Landscape && trust.add(source)) {
            log("orientation: from now on taken from $source")
        }
        _orientation.value = Source.entries.firstOrNull { it in trust && it in said }?.let(said::getValue)
    }

    companion object {
        /** Read one by one, since the X100V does not list them. The last two are probably mere settings. */
        val POLLED = listOf(Prop.DETECT_IMAGE_ROTATION, Prop.AUTO_IMAGE_ROTATION, Prop.EVF_AUTO_ROTATE)

        /**
         * Listed values with a known meaning that has nothing to do with it. All others are candidates;
         * on an X100V those are D17C (focus point), D241 (image shape), D246 and D028.
         */
        private val EXPLAINED = setOf(
            Prop.WHITE_BALANCE, Prop.F_NUMBER, Prop.FOCUS_MODE, Prop.FLASH_MODE, Prop.EXPOSURE_TIME, Prop.EXPOSURE_MODE,
            Prop.EXPOSURE_BIAS, Prop.SELF_TIMER, Prop.FILM_SIMULATION, Prop.DYNAMIC_RANGE, Prop.IMAGE_QUALITY, Prop.ISO,
            Prop.MOVIE_ISO, Prop.RELEASE_MODE, Prop.AF_STATUS, Prop.APERTURE_STEPS, Prop.SHUTTER_STEPS, Prop.EVENTS,
            Prop.DEVICE_ERROR, Prop.OBJECT_COUNT, Prop.COMPRESS_SMALL, Prop.CORRECT_FILE_SIZE, Prop.SHOTS_REMAINING,
            Prop.MOVIE_TIME_REMAINING, Prop.SHUTTER_SPEED, Prop.BATTERY, Prop.STORAGE_ID, Prop.OBJECT_COUNT_2,
            Prop.FILTERED_COUNT, Prop.CAMERA_STATE, Prop.CLIENT_STATE,
        )
        private const val MAX_HEADER = 32
        private const val MAX_CHANGES = 12

        /**
         * UNVERIFIED: an EXIF orientation or an angle, the two ways in which other cameras put it. 1 is
         * also what a switch would say; it only counts once the same property has said "turned".
         */
        fun read(rotation: Long): CameraOrientation? = when (rotation) {
            0L, 1L -> CameraOrientation.Landscape
            6L, 90L -> CameraOrientation.TurnedRight
            8L, 270L -> CameraOrientation.TurnedLeft
            else -> null
        }
    }
}

/** The EXIF orientation among an object's keywords, such as `Orientation:8`. Seen in fudge (libfuji/module.c). */
internal fun orientationKeyword(keywords: String): Int? =
    Regex("""Orientation:\s*(\d+)""").find(keywords)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..8 }
