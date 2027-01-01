// Object access ported from petabyt/fudge (libfuji/lib/fuji.c: fuji_get_thumb, fuji_download_file_ex,
// fuji_xapp_config_card). Object numbering from a trace in hkr/fuji-cam-wifi-tool.
package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.CameraGallery
import dev.latent.camera.DownloadEnd
import dev.latent.camera.DownloadedPart
import dev.latent.camera.MediaHandle
import dev.latent.camera.MediaInfo
import dev.latent.camera.MediaKind
import dev.latent.camera.TransferProgress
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

/** One stay in gallery mode. The files themselves are in [FujiCatalog], which outlives it. */
internal class FujiGallery(private val catalog: FujiCatalog, private val guard: ModeGuard) : CameraGallery {
    override suspend fun handles() = guard.run { catalog.handles() }

    override suspend fun info(handle: MediaHandle) = guard.run { catalog.info(handle) }

    override suspend fun thumbnail(handle: MediaHandle) = guard.run { catalog.thumbnail(handle) }

    override suspend fun preview(handle: MediaHandle, onProgress: (TransferProgress) -> Unit) =
        guard.run { catalog.preview(handle, onProgress) }

    override suspend fun download(handle: MediaHandle, sink: OutputStream, onProgress: (TransferProgress) -> Unit) {
        guard.run { catalog.download(handle, sink, null, { false }, onProgress) }
    }

    override suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        after: DownloadedPart?,
        stop: () -> Boolean,
        onProgress: (TransferProgress) -> Unit,
    ) = guard.run { catalog.download(handle, sink, after, stop, onProgress) }

    override val added: Flow<MediaHandle> = catalog.added
}

/** Runs a block with the connection locked, if the mode it belongs to is still the current one. */
internal interface ModeGuard {
    suspend fun <T> run(block: suspend () -> T): T
}

/**
 * The files on the card. All functions need the session's lock and the camera in gallery mode.
 *
 * In the legacy dialect, and on an X100V also in XApp, the camera numbers files by position, with 1
 * the newest, so every number shifts when a photo is taken. A [MediaHandle] there counts from the
 * oldest file instead, which keeps it stable while files are added. If XApp lists handles of the
 * camera's own, those are used unchanged.
 */
internal class FujiCatalog(private val session: FujiSession, private val dialect: Dialect) {
    private val log = session.log
    private val xapp get() = dialect == Dialect.XApp

    /** Files in the order the camera lists them. When they are [numbered] only the size matters. */
    @Volatile
    private var wireIds: List<Int> = emptyList()
    private var count = -1L
    private var newestFirst: Boolean? = null

    /** The camera's ids are positions in its list, not names. */
    @Volatile
    private var numbered = !xapp

    /** Files announced since the card was last listed. */
    private val announced = AtomicInteger()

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
        val wasNumbered = numbered
        count = reported
        wireIds = ids
        numbered = !xapp || ids == (1..ids.size).toList()
        announced.set(0)
        val fresh = if (numbered) (before.size + 1..ids.size).toList() else ids - before.toSet()
        val gone = numbered != wasNumbered || if (numbered) ids.size < before.size else !ids.toSet().containsAll(before)
        log("card: ${ids.size} files, ${fresh.size} new")
        if (gone) {
            // Deleted on the camera. Positions no longer say which file is which.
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
            LeReader(payload).run { List(i32().coerceIn(0, MAX_OBJECTS)) { i32() } }.distinct().ifEmpty { null }
        } catch (e: MalformedPacket) {
            log("unreadable handle list (${e.message}): ${hexDump(payload)}")
            null
        }
    }

    suspend fun handles(): List<MediaHandle> {
        sync()
        val inCameraOrder = (if (numbered) wireIds.asReversed() else wireIds).map(::MediaHandle)
        // For numbered files the ordinals above already assume newest first; a camera that counts the other
        // way round only changes which file each ordinal stands for, see [wireId].
        val newestFirst = isNewestFirst()
        return if (!numbered && !newestFirst) inCameraOrder.asReversed() else inCameraOrder
    }

    /**
     * UNVERIFIED: that the camera lists the newest file first. A trace of an X30 shows it, and fudge
     * relies on it. Rather than trust it, the dates of the first and last file are compared once.
     */
    private suspend fun isNewestFirst(): Boolean {
        newestFirst?.let { return it }
        if (wireIds.size < 2) return true
        // The newest last: its thumbnail is usually wanted next, and needs its info read just before.
        val last: ObjectInfo?
        val first: ObjectInfo?
        try {
            last = session.attempt { readInfo(wireIds.last()) }
            first = session.attempt { readInfo(wireIds.first()) }
        } catch (e: CameraException.Protocol) {
            session.ensureOpen()
            // One unreadable file must not hide all the others, nor be read again for each of them.
            newestFirst = true
            return true
        }
        if (first == null || last == null) return true
        val order = compareValuesBy(first, last, { it.dateCreated }, { it.fileName })
        log("card order: first ${first.fileName} ${first.dateCreated}, last ${last.fileName} ${last.dateCreated}")
        val newestFirst = order >= 0
        this.newestFirst = newestFirst
        // These cost a round trip each, so do not read them again for the grid.
        remember(handleAt(0, newestFirst), first)
        remember(handleAt(wireIds.lastIndex, newestFirst), last)
        return newestFirst
    }

    private fun handleAt(index: Int, newestFirst: Boolean) =
        MediaHandle(if (numbered && newestFirst) wireIds.size - index else wireIds[index])

    /**
     * The handle a file will have once the card is listed again, from the event that announces it.
     *
     * UNVERIFIED: for numbered files the event carries some other id (149 on a card of 1631), so the
     * new file is taken to be the next in line. If "Open last photo" shows the wrong one, this is why.
     */
    fun nameNewFile(event: CameraEvent): MediaHandle? = when {
        !numbered -> event.params.firstOrNull()?.takeIf { it != 0 }?.let(::MediaHandle)
        // An empty card does not show which kind of camera this is.
        wireIds.isEmpty() -> null
        else -> MediaHandle(wireIds.size + announced.incrementAndGet())
    }

    private suspend fun wireId(handle: MediaHandle): Int {
        val known = if (numbered) handle.value in 1..wireIds.size else handle.value in wireIds
        if (!known) throw CameraException.Rejected(Rc.INVALID_OBJECT_HANDLE, "No such file on the card")
        return if (!numbered || !isNewestFirst()) handle.value else wireIds.size - handle.value + 1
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
            orientation = orientationKeyword(info.keywords),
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
        if (infos[handle]?.kind == MediaKind.Movie) throw CameraException.Unsupported("Movies have no preview")
        return transfer(resetCompression = true, isWhole = { true }) {
            if (!session.trySetProp(Prop.COMPRESS_SMALL, 1, 2)) {
                throw CameraException.Unsupported("The camera does not offer previews")
            }
            // Without this, the size is wrong and the end of the preview would be cut off.
            if (!xapp) session.trySetProp(Prop.CORRECT_FILE_SIZE, 1, 2)
            val info = readInfo(wire)
            // Not asked before the transfer, because every info costs 140 ms.
            if (mediaKind(info) == MediaKind.Movie) throw CameraException.Unsupported("Movies have no preview")
            val size = info.size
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

    suspend fun download(
        handle: MediaHandle,
        sink: OutputStream,
        after: DownloadedPart?,
        stop: () -> Boolean,
        onProgress: (TransferProgress) -> Unit,
    ): DownloadEnd {
        val started = TimeSource.Monotonic.markNow()
        val wire = wireId(handle)
        val known = info(handle)
        val kind = known.kind
        val from = after?.bytes ?: 0L
        var written = from
        var setUp = Duration.ZERO
        var writing = Duration.ZERO
        var reading = Duration.ZERO
        val end = try {
            transfer(resetCompression = xapp, isWhole = { it == DownloadEnd.Complete }) {
                val correctSize = if (xapp) {
                    session.trySetProp(Prop.COMPRESS_SMALL, 2, 2)
                } else {
                    session.trySetProp(Prop.CORRECT_FILE_SIZE, 1, 2)
                }
                val info = readInfo(wire)
                remember(handle, info)
                if (!xapp && kind != MediaKind.Jpeg) session.trySetProp(Prop.CORRECT_FILE_SIZE, 0, 2)
                val total = info.size.takeIf { correctSize && it.isKnownSize() }
                if (after != null && !isSameFile(wire, total, after)) return@transfer DownloadEnd.Changed
                setUp = started.elapsedNow()
                val whole: Boolean
                reading = measureTime {
                    whole = read(wire, total, onProgress, from, stop) { chunk ->
                        if (written == 0L && kind == MediaKind.Raw && jpegFrom(chunk, within = 0) != null) {
                            throw CameraException.Unsupported("The camera only offers a JPEG of this RAW file")
                        }
                        writing += measureTime { sink.write(chunk) }
                        written += chunk.size
                    }
                } - writing
                if (whole) DownloadEnd.Complete else DownloadEnd.Stopped
            }
        } catch (e: CameraException.Rejected) {
            // UNVERIFIED: bodies are said to refuse RAW and movie originals over Wi-Fi, but not with
            // which code. Any refusal before the first byte is taken to mean that.
            if (written == 0L && kind != MediaKind.Jpeg) {
                throw CameraException.Unsupported("The camera does not send this kind of file over Wi-Fi (${e.message})")
            }
            throw e
        }
        val total = started.elapsedNow()
        session.timing(
            "download ${known.fileName}: ${end.name.lowercase()}, ${written - from} bytes from $from in ${total.inWholeMilliseconds} ms, " +
                "before the first ${setUp.inWholeMilliseconds}, camera ${reading.inWholeMilliseconds}, " +
                "writing ${writing.inWholeMilliseconds}, after the last ${(total - setUp - reading - writing).inWholeMilliseconds}, " +
                "in pieces of $pieceBytes",
        )
        if (end == DownloadEnd.Complete) {
            sizes[handle] = written
            infos.computeIfPresent(handle) { _, info -> info.copy(sizeBytes = written) }
        }
        return end
    }

    /** Handles may have come to mean another file since [part] was read. */
    private suspend fun isSameFile(wire: Int, total: Long?, part: DownloadedPart): Boolean {
        if (total != part.totalBytes || total != null && part.bytes > total) {
            log("not carrying on at ${part.bytes}: the file had ${part.totalBytes} bytes, now $total")
            return false
        }
        // UNVERIFIED: that the camera reads from any offset, also going back and then skipping ahead. The
        // "download" timing lines show it: one ending "stopped", the next "complete" from where it stopped.
        // If the camera only reads in order it refuses here, and imports go back to sending files whole.
        val (beginning, took) = measureTimedValue { session.request(Op.GET_PARTIAL_OBJECT, wire, 0, part.beginning.size).data }
        val same = beginning.contentEquals(part.beginning)
        log("carrying on at ${part.bytes} of $total: ${if (same) "same" else "different"} beginning, checked in ${took.inWholeMilliseconds} ms")
        return same
    }

    private val pieceBytes = session.config.partialReadBytes

    /**
     * Reads an object in pieces, so that cancelling takes effect after at most one of them. Returns
     * false if it was [stop]ped between two.
     */
    private suspend fun read(
        wire: Int,
        total: Long?,
        onProgress: (TransferProgress) -> Unit,
        from: Long = 0,
        stop: () -> Boolean = { false },
        onChunk: (ByteArray) -> Unit,
    ): Boolean {
        var offset = from
        var reported = from
        while (total == null || offset < total) {
            // Offsets are 32 bits on the wire.
            if (offset > 0xFFFF_FFFFL - pieceBytes) throw CameraException.Unsupported("The file is too large to transfer")
            val wanted = minOf(pieceBytes.toLong(), (total ?: Long.MAX_VALUE) - offset).toInt()
            val chunk = session.request(Op.GET_PARTIAL_OBJECT, wire, offset.toInt(), wanted) { received, _ ->
                val now = offset + received
                if (now - reported >= PROGRESS_STEP) {
                    reported = now
                    onProgress(TransferProgress(now, total))
                }
            }.data
            if (chunk.isEmpty()) {
                if (total != null || offset == 0L) throw CameraException.Protocol("The camera stopped sending at $offset of $total")
                return true
            }
            onChunk(chunk)
            offset += chunk.size
            if (offset != reported) {
                reported = offset
                onProgress(TransferProgress(offset, total ?: offset.takeIf { chunk.size < wanted }))
            }
            if (total == null && chunk.size < wanted) return true
            if (offset != total && stop()) return false
        }
        return true
    }

    /** Runs [block] between event polls and puts the size properties back whatever happens. */
    private suspend fun <T> transfer(resetCompression: Boolean, isWhole: (T) -> Boolean, block: suspend () -> T): T {
        var completed = false
        try {
            session.pollEvents()
            return block().also { completed = isWhole(it) }
        } finally {
            withContext(NonCancellable) {
                try {
                    // After an interrupted transfer cameras ignore object requests until they have
                    // been polled a few times.
                    // UNVERIFIED: whether that also goes for one that ends between two pieces. If the time
                    // "after the last" in the timing line of a stopped download is long, try with one poll.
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
