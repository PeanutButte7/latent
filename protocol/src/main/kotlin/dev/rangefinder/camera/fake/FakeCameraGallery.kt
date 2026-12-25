package dev.rangefinder.camera.fake

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.DownloadEnd
import dev.rangefinder.camera.DownloadedPart
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.ORIENTATION_BYTES
import dev.rangefinder.camera.TransferProgress
import dev.rangefinder.camera.withOrientation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class FakeCameraGallery(private val camera: FakeCamera) : CameraGallery {
    override val added: Flow<MediaHandle> = camera.card.added.asSharedFlow()

    override suspend fun handles(): List<MediaHandle> = camera.transaction(CameraMode.Gallery) {
        delay(120.milliseconds)
        val handles = camera.card.handlesNewestFirst()
        // The first time, the dates of both ends are compared to find out which end is the newest.
        if (camera.described.isEmpty() && handles.size > 1) {
            describe(handles.last())
            describe(handles.first())
        }
        handles
    }

    override suspend fun info(handle: MediaHandle): MediaInfo = camera.transaction(CameraMode.Gallery) {
        describe(handle)
        val info = camera.card.file(handle).info
        if (camera.infoTellsOrientation) info.copy(orientation = camera.card.file(handle).orientation) else info
    }

    override suspend fun thumbnail(handle: MediaHandle): ByteArray = camera.transaction(CameraMode.Gallery) {
        describe(handle, again = camera.lastDescribed != handle)
        val started = camera.timeSource.markNow()
        val file = camera.card.file(handle)
        val plain = file.render(longEdge = 640, grain = 0, quality = 75)
        val jpeg = if (file.storage == Storage.TurnedSilently) plain else file.tagged(plain)
        started.delayUntil(20.milliseconds)
        jpeg
    }

    override suspend fun preview(
        handle: MediaHandle,
        onProgress: (TransferProgress) -> Unit,
    ): ByteArray = camera.transaction(CameraMode.Gallery) {
        val file = camera.card.file(handle)
        if (file.info.kind == MediaKind.Movie) throw CameraException.Unsupported("Movies have no preview")
        val started = camera.timeSource.markNow()
        val jpeg = file.tagged(file.render(longEdge = 1600, grain = 4, quality = 85))
        for (step in 1..PREVIEW_STEPS) {
            started.delayUntil(1.seconds * step / PREVIEW_STEPS)
            camera.ensureOpen()
            onProgress(TransferProgress(jpeg.size.toLong() * step / PREVIEW_STEPS, jpeg.size.toLong()))
        }
        jpeg
    }

    /**
     * JPEGs only: RAW and movies throw [CameraException.Unsupported].
     *
     * The image is really 3120x2080, half of what [MediaInfo] claims, to keep the pixel buffer
     * within a phone's heap. Its byte count matches [MediaInfo.sizeBytes] exactly.
     */
    override suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        onProgress: (TransferProgress) -> Unit,
    ) {
        download(handle, sink, after = null, stop = { false }, onProgress)
    }

    override suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        after: DownloadedPart?,
        stop: () -> Boolean,
        onProgress: (TransferProgress) -> Unit,
    ): DownloadEnd = camera.transaction(CameraMode.Gallery) {
        val file = camera.card.file(handle)
        if (file.info.kind != MediaKind.Jpeg) {
            throw CameraException.Unsupported("${file.info.fileName} cannot be sent over Wi-Fi")
        }
        // Carrying on is not free: the camera is asked again what file this is.
        if (after != null) describe(handle, again = true)
        val started = camera.timeSource.markNow()
        val jpeg = original(file)
        val total = jpeg.size
        if (after != null) {
            val same = after.totalBytes == total.toLong() && after.bytes in 0..total &&
                after.beginning.contentEquals(jpeg.copyOf(after.beginning.size))
            if (!same) return@transaction DownloadEnd.Changed
        }

        val from = after?.bytes?.toInt() ?: 0
        var sent = from
        while (sent < total) {
            // Like the real one, a piece is only handed on once all of it is there.
            val count = minOf(CHUNK_BYTES, total - sent)
            for (received in STEP_BYTES..count + STEP_BYTES step STEP_BYTES) {
                val now = sent + minOf(received, count)
                camera.originals.bytesPerSecond?.let { started.delayUntil(1.seconds * (now - from) / it) }
                camera.ensureOpen()
                if (received < count) onProgress(TransferProgress(now.toLong(), total.toLong()))
            }
            sink.write(jpeg, sent, count)
            sent += count
            onProgress(TransferProgress(sent.toLong(), total.toLong()))
            if (sent < total && stop()) return@transaction DownloadEnd.Stopped
        }
        DownloadEnd.Complete
    }

    /** The original sent last, for when the rest of it is asked for. */
    private var rendered: Pair<MediaHandle, ByteArray>? = null
    private val placeholder by lazy { camera.render(Scene(1), 624, 416, grain = 0, quality = 75) }

    private fun original(file: FakeFile): ByteArray {
        rendered?.let { (handle, jpeg) -> if (handle == file.info.handle) return jpeg }
        val total = file.info.sizeBytes!!.toInt()
        val tag = if (file.storage == Storage.Upright) 0 else ORIENTATION_BYTES
        val picture =
            if (camera.originals.sizeBytes != null) placeholder
            else QUALITIES.firstNotNullOf { quality ->
                file.render(longEdge = 3120, grain = 9, quality = quality).takeIf { it.size <= total - tag - 4 }
            }
        return file.tagged(picture.paddedTo(total - tag)).also { rendered = file.info.handle to it }
    }

    /**
     * The slow part of nearly everything: on the X100V each file's info takes this long to read. It is
     * remembered, but a thumbnail needs it read [again] unless it was the last thing read.
     */
    private suspend fun describe(handle: MediaHandle, again: Boolean = false) {
        camera.card.file(handle)
        if (!camera.described.add(handle) && !again) return
        delay(140.milliseconds)
        camera.lastDescribed = handle
    }

    /** The pixels as stored, without saying which way up they belong. */
    private fun FakeFile.render(longEdge: Int, grain: Int, quality: Int): ByteArray {
        val width = info.widthPx!!
        val height = info.heightPx!!
        val scale = longEdge.toDouble() / maxOf(width, height)
        return camera.render(
            scene, (width * scale).roundToInt(), (height * scale).roundToInt(), grain, quality, orientation,
        )
    }

    private fun FakeFile.tagged(jpeg: ByteArray) =
        if (storage == Storage.Upright) jpeg else withOrientation(jpeg, orientation)

    private companion object {
        const val PREVIEW_STEPS = 7
        const val CHUNK_BYTES = 1024 * 1024
        const val STEP_BYTES = 64 * 1024
        val QUALITIES = listOf(92, 80, 60, 30)
    }
}

/** Grows a JPEG to exactly [total] bytes with comment segments after the SOI marker. */
internal fun ByteArray.paddedTo(total: Int): ByteArray {
    var missing = total - size
    require(missing == 0 || missing >= MIN_SEGMENT) { "Cannot pad $size bytes to $total" }
    val out = ByteArrayOutputStream(total)
    out.write(this, 0, 2)
    while (missing > 0) {
        var segment = minOf(missing, MAX_SEGMENT)
        // Never leave a remainder too small to be a segment of its own.
        if (missing - segment in 1 until MIN_SEGMENT) segment -= MIN_SEGMENT
        val length = segment - 2
        out.write(0xFF)
        out.write(0xFE)
        out.write(length shr 8)
        out.write(length and 0xFF)
        out.write(ByteArray(segment - MIN_SEGMENT))
        missing -= segment
    }
    out.write(this, 2, size - 2)
    return out.toByteArray()
}

/** Marker plus length field. */
private const val MIN_SEGMENT = 4
private const val MAX_SEGMENT = 0xFFFF + 2
