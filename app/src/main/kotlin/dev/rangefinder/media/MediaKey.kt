package dev.rangefinder.media

import dev.rangefinder.camera.MediaInfo
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Identity of a photo that survives reconnects, unlike its handle: file name, capture time, size.
 *
 * The time part is the camera's own wall clock. [MediaInfo.capturedAtMillis] shifts when the
 * phone changes time zone, so keying on it would lose the cache and the import history on a trip.
 */
@JvmInline
value class MediaKey(val value: String) {
    /** The same as [CameraFile.nameAndTime]. */
    internal val nameAndTime get() = value.substringBeforeLast('|')
}

/** What the camera said about a file, with the key derived from it. */
data class CameraFile(val info: MediaInfo, val key: MediaKey) {
    constructor(info: MediaInfo) : this(info, mediaKey(info))

    /** Like [key], but without the size, which the camera only reports after sending the file. */
    internal val nameAndTime by lazy { "${info.fileName}|${info.wallClock() ?: "-"}" }

    /** The same for the RAW and the JPEG of one shot. */
    internal val shot by lazy { shotOf(info.fileName, info.wallClock()?.toString() ?: "-") }
}

internal fun shotOf(fileName: String, time: String) = "${fileName.substringBeforeLast('.')}|$time"

fun mediaKey(info: MediaInfo, zone: ZoneId = ZoneId.systemDefault()): MediaKey =
    MediaKey("${info.fileName}|${info.wallClock(zone) ?: "-"}|${info.sizeBytes ?: "-"}")

internal fun MediaInfo.wallClock(zone: ZoneId = ZoneId.systemDefault()): LocalDateTime? =
    capturedAtMillis?.let {
        LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone).truncatedTo(ChronoUnit.SECONDS)
    }
