// Object access ported from petabyt/fudge (libfuji/lib/fuji.c: fuji_get_thumb, fuji_download_file_ex,
// fuji_xapp_config_card). Object numbering from a trace in hkr/fuji-cam-wifi-tool.
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.TransferProgress
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One stay in gallery mode. The files themselves are in [FujiCatalog], which outlives it. */
internal class FujiGallery(private val catalog: FujiCatalog, private val guard: ModeGuard) : CameraGallery {
    override suspend fun handles() = guard.run { catalog.handles() }

    override suspend fun info(handle: MediaHandle) = guard.run { catalog.info(handle) }

    override suspend fun thumbnail(handle: MediaHandle) = guard.run { catalog.thumbnail(handle) }

    override suspend fun preview(handle: MediaHandle, onProgress: (TransferProgress) -> Unit) =
        guard.run { catalog.preview(handle, onProgress) }

    override suspend fun download(handle: MediaHandle, sink: OutputStream, onProgress: (TransferProgress) -> Unit) =
        guard.run { catalog.download(handle, sink, onProgress) }

    override val added: Flow<MediaHandle> = catalog.added
}

/** Runs a block with the connection locked, if the mode it belongs to is still the current one. */
internal interface ModeGuard {
    suspend fun <T> run(block: suspend () -> T): T
}

/**
 * The files on the card. All functions need the session's lock and the camera in gallery mode.
 *
 * In the legacy dialect the camera numbers files by position, with 1 the newest, so every number
 * shifts when a photo is taken. A [MediaHandle] there counts from the oldest file instead, which
 * keeps it stable while files are added. In XApp the camera's own handles are used unchanged.
 */
internal class FujiCatalog(private val session: FujiSession, private val dialect: Dialect) {
    private val log = session.log
    private val xapp get() = dialect == Dialect.XApp

    /** Files in the order the camera lists them. For legacy only the size matters. */
    private var wireIds: List<Int> = emptyList()
    private var count = -1L
    private var newestFirst: Boolean? = null

    private val infos = HashMap<MediaHandle, MediaInfo>()
    private val sizes = HashMap<MediaHandle, Long>()

    /** Newer bodies never answer GetThumb unless object info was read for the same file just before. */
    private var lastInfo: Int? = null

    private val _added = MutableSharedFlow<MediaHandle>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val added: SharedFlow<MediaHandle> = _added.asSharedFlow()

    // ---- Listing --------------------------------------------------------------------------------

    /** Call after entering gallery mode. */
    suspend fun onEnter() {
        lastInfo = null
        count = -1
        sync(announce = false)
    }

    /** Catches up with the object count from the camera's events. */
    suspend fun sync(announce: Boolean = true) {
        val reported = session.props[Prop.OBJECT_COUNT] ?: session.props[Prop.OBJECT_COUNT_2] ?: return
        if (reported == count) return
        val before = wireIds
        val ids = (if (xapp) readHandles() else null) ?: (1..reported.toInt().coerceIn(0, MAX_OBJECTS)).toList()
        count = reported
        wireIds = ids
        val fresh = if (xapp) ids - before.toSet() else (before.size + 1..ids.size).toList()
        val gone = if (xapp) !ids.containsAll(before) else ids.size < before.size
        log("card: ${ids.size} files, ${fresh.size} new")
        if (gone) {
            // Deleted on the camera. Legacy positions no longer say which file is which.
            infos.clear()
            sizes.clear()
        }
        if (announce) fresh.forEach { _added.tryEmit(MediaHandle(it)) }
    }

    private suspend fun readHandles(): List<Int>? {
        session.getInt(Prop.FILTERED_COUNT)
        val payload = session.attempt { session.getProp(Prop.FILTERED_HANDLES) } ?: return null
        // UNVERIFIED: D621 is taken to be a 32-bit count and that many 32-bit handles, as in fudge. If
        // the trace shows it failing or empty, files are addressed as 1..n like in the older dialect.
        return try {
            LeReader(payload).run { List(i32().coerceIn(0, MAX_OBJECTS)) { i32() } }.ifEmpty { null }
        } catch (e: MalformedPacket) {
            log("unreadable handle list (${e.message}): ${hexDump(payload)}")
            null
        }
    }

    suspend fun handles(): List<MediaHandle> {
        sync()
        val inCameraOrder = if (xapp) wireIds.map(::MediaHandle) else wireIds.asReversed().map(::MediaHandle)
        // For legacy the ordinals above already assume newest first; a camera that counts the other
        // way round only changes which file each ordinal stands for, see [wireId].
        val newestFirst = isNewestFirst()
        return if (xapp && !newestFirst) inCameraOrder.asReversed() else inCameraOrder
    }

    /**
     * UNVERIFIED: that the camera lists the newest file first. A trace of an X30 shows it, and fudge
     * relies on it. Rather than trust it, the dates of the first and last file are compared once.
     */
    private suspend fun isNewestFirst(): Boolean {
        newestFirst?.let { return it }
        if (wireIds.size < 2) return true
        val first = session.attempt { readInfo(wireIds.first()) }
        val last = session.attempt { readInfo(wireIds.last()) }
        if (first == null || last == null) return true
        val order = compareValuesBy(first, last, { it.dateCreated }, { it.fileName })
        log("card order: first ${first.fileName} ${first.dateCreated}, last ${last.fileName} ${last.dateCreated}")
        return (order >= 0).also { newestFirst = it }
    }

    private suspend fun wireId(handle: MediaHandle): Int {
        val known = if (xapp) handle.value in wireIds else handle.value in 1..wireIds.size
        if (!known) throw CameraException.Rejected(Rc.INVALID_OBJECT_HANDLE, "No such file on the card")
        return if (xapp || !isNewestFirst()) handle.value else wireIds.size - handle.value + 1
    }

    // ---- Info and thumbnails --------------------------------------------------------------------

    suspend fun info(handle: MediaHandle): MediaInfo {
        infos[handle]?.let { return it }
        return remember(handle, readInfo(wireId(handle)))
    }

    private suspend fun readInfo(wire: Int): ObjectInfo {
        val payload = session.request(Op.GET_OBJECT_INFO, wire).data
        val info = try {
            parseObjectInfo(payload)
        } catch (e: MalformedPacket) {
            log("unreadable object info: ${hexDump(payload)}")
            throw CameraException.Protocol("The camera sent unreadable file information", e)
        }
        lastInfo = wire
        return info
    }

    private fun remember(handle: MediaHandle, info: ObjectInfo): MediaInfo {
        val known = infos[handle]
        if (known != null && known.fileName != info.fileName) {
            // Someone deleted a file on the camera and the count has not caught up yet.
            log("file ${handle.value} was ${known.fileName}, now ${info.fileName}: forgetting the card's contents")
            infos.clear()
            sizes.clear()
            throw CameraException.Protocol("The files on the card have changed")
        }
        return MediaInfo(
            handle = handle,
            fileName = info.fileName,
            kind = mediaKind(info),
            // The size in this mode is capped or that of a preview, so only report one we measured.
            sizeBytes = sizes[handle],
            // UNVERIFIED: whether width and height are the original's or the preview's while browsing.
            // Compare GetObjectInfo for a full-size JPEG with 6240 x 4160.
            widthPx = info.width.takeIf { it > 0 },
            heightPx = info.height.takeIf { it > 0 },
            capturedAtMillis = parseCameraDate(info.dateCreated),
        ).also { infos[handle] = it }
    }

    suspend fun thumbnail(handle: MediaHandle): ByteArray {
        val wire = wireId(handle)
        if (lastInfo != wire || handle !in infos) remember(handle, readInfo(wire))
        val data = session.request(Op.GET_THUMB, wire).data
        return data.takeIf { it.size >= MIN_THUMBNAIL }?.let(::jpegFrom)
            ?: throw CameraException.Unsupported("The camera has no thumbnail for this file")
    }

    // ---- Content --------------------------------------------------------------------------------

    suspend fun preview(handle: MediaHandle, onProgress: (TransferProgress) -> Unit): ByteArray {
        val wire = wireId(handle)
        if (info(handle).kind == MediaKind.Movie) throw CameraException.Unsupported("Movies have no preview")
        return transfer(resetCompression = true) {
            if (!session.trySetProp(Prop.COMPRESS_SMALL, 1, 2)) {
                throw CameraException.Unsupported("The camera does not offer previews")
            }
            // Without this, the size is wrong and the end of the preview would be cut off.
            if (!xapp) session.trySetProp(Prop.CORRECT_FILE_SIZE, 1, 2)
            val size = readInfo(wire).size
            // UNVERIFIED: whether the camera makes previews of RAW files. If not, it either refuses or
            // serves the RAW itself; the size and the JPEG check keep that from being downloaded.
            if (size.isKnownSize() && size > MAX_PREVIEW) {
                throw CameraException.Unsupported("The camera has no preview for this file")
            }
            val out = ByteArrayOutputStream(if (size.isKnownSize()) size.toInt() else 1 shl 20)
            read(wire, size.takeIf { it.isKnownSize() }, onProgress) { chunk ->
                if (out.size() == 0 && jpegFrom(chunk, within = 0) == null) {
                    throw CameraException.Unsupported("The camera has no preview for this file")
                }
                if (out.size() + chunk.size > MAX_PREVIEW) throw CameraException.Protocol("The preview does not end")
                out.write(chunk)
            }
            out.toByteArray()
        }
    }

    suspend fun download(handle: MediaHandle, sink: OutputStream, onProgress: (TransferProgress) -> Unit) {
        val wire = wireId(handle)
        val kind = info(handle).kind
        var written = 0L
        try {
            transfer(resetCompression = xapp) {
                val correctSize = if (xapp) {
                    session.trySetProp(Prop.COMPRESS_SMALL, 2, 2)
                } else {
                    session.trySetProp(Prop.CORRECT_FILE_SIZE, 1, 2)
                }
                val info = readInfo(wire)
                remember(handle, info)
                if (!xapp && kind != MediaKind.Jpeg) session.trySetProp(Prop.CORRECT_FILE_SIZE, 0, 2)
                val total = info.size.takeIf { correctSize && it.isKnownSize() }
                read(wire, total, onProgress) { chunk ->
                    if (written == 0L && kind == MediaKind.Raw && jpegFrom(chunk, within = 0) != null) {
                        throw CameraException.Unsupported("The camera only offers a JPEG of this RAW file")
                    }
                    sink.write(chunk)
                    written += chunk.size
                }
            }
        } catch (e: CameraException.Rejected) {
            // UNVERIFIED: bodies are said to refuse RAW and movie originals over Wi-Fi, but not with
            // which code. Any refusal before the first byte is taken to mean that.
            if (written == 0L && kind != MediaKind.Jpeg) {
                throw CameraException.Unsupported("The camera does not send this kind of file over Wi-Fi (${e.message})")
            }
            throw e
        }
        sizes[handle] = written
        infos.computeIfPresent(handle) { _, info -> info.copy(sizeBytes = written) }
    }

    /** Reads an object in chunks, so that cancelling takes effect after at most one of them. */
    private suspend fun read(
        wire: Int,
        total: Long?,
        onProgress: (TransferProgress) -> Unit,
        onChunk: (ByteArray) -> Unit,
    ) {
        var offset = 0L
        var reported = 0L
        while (total == null || offset < total) {
            // Offsets are 32 bits on the wire.
            if (offset > 0xFFFF_FFFFL - CHUNK) throw CameraException.Unsupported("The file is too large to transfer")
            val wanted = minOf(CHUNK.toLong(), (total ?: Long.MAX_VALUE) - offset).toInt()
            val chunk = session.request(Op.GET_PARTIAL_OBJECT, wire, offset.toInt(), wanted) { received, _ ->
                val now = offset + received
                if (now - reported >= PROGRESS_STEP) {
                    reported = now
                    onProgress(TransferProgress(now, total))
                }
            }.data
            if (chunk.isEmpty()) {
                if (total != null || offset == 0L) throw CameraException.Protocol("The camera stopped sending at $offset of $total")
                return
            }
            onChunk(chunk)
            offset += chunk.size
            if (offset != reported) {
                reported = offset
                onProgress(TransferProgress(offset, total ?: offset.takeIf { chunk.size < wanted }))
            }
            if (total == null && chunk.size < wanted) return
        }
    }

    /** Runs [block] between event polls and puts the size properties back whatever happens. */
    private suspend fun <T> transfer(resetCompression: Boolean, block: suspend () -> T): T {
        var completed = false
        try {
            session.pollEvents()
            return block().also { completed = true }
        } finally {
            withContext(NonCancellable) {
                try {
                    // After an interrupted transfer cameras ignore object requests until they have
                    // been polled a few times.
                    repeat(if (completed) 1 else 4) { session.pollEvents() }
                    if (resetCompression) session.trySetProp(Prop.COMPRESS_SMALL, 0, 2)
                    if (!xapp) session.trySetProp(Prop.CORRECT_FILE_SIZE, 0, 2)
                } catch (e: CameraException) {
                    log("cleaning up after a transfer: ${e.message}")
                }
                lastInfo = null
            }
        }
    }

    private companion object {
        const val CHUNK = 0x100000
        const val PROGRESS_STEP = 64 * 1024
        const val MIN_THUMBNAIL = 100
        const val MAX_PREVIEW = 8 * 1024 * 1024
        const val MAX_OBJECTS = 100_000

        fun Long.isKnownSize() = this in 1 until 0xFFFF_FFFFL
    }
}

internal fun mediaKind(info: ObjectInfo): MediaKind = when (info.fileName.substringAfterLast('.', "").uppercase()) {
    "JPG", "JPEG" -> MediaKind.Jpeg
    "RAF" -> MediaKind.Raw
    "HIF", "HEIF", "HEIC" -> MediaKind.Heif
    "MOV", "MP4", "AVI" -> MediaKind.Movie
    else -> when (info.format) {
        0x3801, 0x3808 -> MediaKind.Jpeg
        0xB103 -> MediaKind.Raw
        0x300A, 0x300B, 0x300D, 0xB982 -> MediaKind.Movie
        else -> MediaKind.Other
    }
}

private val cameraDate = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

/** The camera's wall-clock time, read in the phone's zone. */
internal fun parseCameraDate(text: String, zone: ZoneId = ZoneId.systemDefault()): Long? = try {
    LocalDateTime.parse(text.take(15), cameraDate).atZone(zone).toInstant().toEpochMilli()
} catch (_: DateTimeException) {
    null
}
