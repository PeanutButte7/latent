package dev.rangefinder.media

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.DownloadEnd
import dev.rangefinder.camera.DownloadedPart
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class ImportPhase {
    Idle,
    Running,

    /** There is work, but no camera to do it with. Carries on by itself once there is. */
    Waiting,

    /** The same, because Remote has the camera. Carries on by itself as soon as Remote is closed. */
    RemoteOpen,
}

/** Progress of the file being transferred. */
data class ImportProgress(val key: MediaKey, val fraction: Float)

/**
 * Copies originals to the phone, one at a time, sharing the camera with browsing.
 *
 * A transfer makes way for anything on screen after the piece under way, and carries on where it
 * stopped: a file is never sent twice because something else came in between. While one file is being
 * sent, the phone finishes the one before and gets ready for the one after, since both take MediaStore
 * a while in which the camera would have nothing to do.
 */
/** @param checked how many of the card's [total] files have been looked at. */
class NewSoFar(
    val files: List<CameraFile> = emptyList(),
    val checked: Int = 0,
    val total: Int = 0,
    val complete: Boolean = false,
)

class ImportManager(
    private val library: CameraLibrary,
    private val scheduler: CameraRequestScheduler,
    private val store: ImportStore,
    private val ledger: ImportLedger,
    imported: Flow<ImportedIndex?>,
    autoImport: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val timing: (String) -> Unit = {},
    /** Told the MediaStore id of each photo before it counts as done. */
    private val onSaved: suspend (Long) -> Unit = {},
) {
    private val _queue = MutableStateFlow(ImportQueue())
    val queue: StateFlow<ImportQueue> = _queue.asStateFlow()

    private val _progress = MutableStateFlow<ImportProgress?>(null)
    val progress: StateFlow<ImportProgress?> = _progress.asStateFlow()

    val phase: StateFlow<ImportPhase> = combine(_queue, scheduler.session, library.remoteOpen) { queue, session, remote ->
        when {
            !queue.isActive -> ImportPhase.Idle
            remote -> ImportPhase.RemoteOpen
            session != null -> ImportPhase.Running
            else -> ImportPhase.Waiting
        }
    }.stateIn(scope, SharingStarted.Eagerly, ImportPhase.Idle)

    /** Files that were never on this phone, newest first. Empty until the whole card is known. */
    val newFiles: StateFlow<List<CameraFile>> = combine(library.confirmedFiles, imported) { items, index ->
        if (index == null) emptyList() else items.mapNotNull { it.file.value }.filter(index::isNew)
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The same while the card is still being read: what was found so far, for somebody who does not want to wait. */
    val newSoFar: StateFlow<NewSoFar> = combine(library.checkedFiles.conflate(), imported) { checked, index ->
        NewSoFar(
            files = if (index == null) emptyList() else checked.files.mapNotNull { it.file.value }.filter(index::isNew),
            checked = checked.files.size,
            total = checked.total,
            complete = checked.complete && index != null,
        )
    }.stateIn(scope, SharingStarted.Eagerly, NewSoFar())

    @Volatile
    private var transfer: Job? = null

    /** Everything queued since the app started. Auto-import offers each file only once. */
    private val offered = MutableStateFlow<Set<MediaKey>>(emptySet())

    /** Files that are on their way, or will be next. Only used by the coroutine that runs the queue. */
    private val parts = HashMap<MediaKey, Deferred<Result<Part>>>()

    /** Makes the file sent last visible while the next one is sent. */
    private var saving: Job? = null

    /** False once the camera would not carry on with a file. Then they are only sent whole. */
    private var carriesOn = true

    /** When the camera had sent all of a file, for the timing log. */
    private var lastSent: TimeMark? = null

    init {
        scope.launch {
            try {
                store.removeLeftovers()
            } catch (e: IOException) {
                log("Could not remove unfinished imports: $e")
            }
            while (true) {
                if (_queue.value.next() == null) scheduler.endHold()
                combine(_queue, scheduler.session) { queue, session ->
                    queue.hasLeftovers() || (session != null && queue.next() != null)
                }.first { it }
                discardLeftovers()
                if (scheduler.session.value == null) continue
                val entry = _queue.value.next() ?: continue
                val job = launch { import(entry) }
                transfer = job
                // Cancelled between being picked and becoming cancellable.
                if (_queue.value[entry.key]?.status?.isActive != true) job.cancel()
                job.join()
            }
        }
        scope.launch {
            combine(autoImport, newFiles) { on, files -> if (on) files else emptyList() }.collect { files ->
                val fresh = files.filter { it.key !in offered.value }
                if (fresh.isNotEmpty()) enqueue(fresh, automatic = true)
            }
        }
        scope.launch {
            // Access to the photos of other apps may come while hundreds of their originals wait here.
            imported.collect { index ->
                if (index != null) _queue.update { queue -> queue.skip { index.find(it)?.isOurs == false } }
            }
        }
        scope.launch {
            var described: String? = null
            combine(library.checkedFiles, imported, ::Pair).conflate().collect { (checked, index) ->
                if (index == null || checked.files.isEmpty()) return@collect
                val files = checked.files.mapNotNull { it.file.value }
                ledger.recordSeen(index.unrecorded(files))
                if (checked.complete) index.describeMatches(files).takeIf { it != described }?.let {
                    described = it
                    log(it)
                }
                // The card is read file by file, and every record makes others look at all of them again.
                delay(RECORD_EVERY)
            }
        }
        scope.launch { _queue.map { it.isActive }.distinctUntilChanged().collect(library::setImportsWaiting) }
    }

    fun enqueue(files: List<CameraFile>, automatic: Boolean = false) {
        offered.update { it + files.map(CameraFile::key) }
        _queue.update { it.enqueue(files, automatic) }
    }

    /** Stops the running transfer and forgets the rest. Finished files stay. */
    fun cancelAll() {
        _queue.update { it.cancelAll() }
        transfer?.cancel()
    }

    fun retryFailed() = _queue.update { it.retryFailed() }

    fun dismissFinished() = _queue.update { it.dismissFinished() }

    private suspend fun import(entry: ImportEntry) {
        val key = entry.key
        // Not necessarily the file that was expected to be next.
        if (scheduler.session.value?.let { library.isConfirmed(key, it) } != true) scheduler.endHold()
        val (item, session) = library.find(key) ?: run {
            _queue.update { it.start(key).fail(key, ImportFailure.Missing) }
            return
        }
        _queue.update { it.start(key) }
        _progress.value = ImportProgress(key, entry.received)
        try {
            val part = part(entry.file).await().getOrThrow()
            // The file after this one, which is usually still the next when this one is done.
            _queue.value.next()?.file?.takeIf { it.info.kind == MediaKind.Jpeg || it.info.kind == MediaKind.Heif }?.let(::part)
            if (download(item, session, entry.file, part)) {
                parts.remove(key)
                _queue.update { it.receive(key, 1f) }
                saving?.join()
                saving = scope.launch { save(item, entry.file, part) }
            } else {
                _queue.update { it.interrupt(key) }
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw e
        } catch (_: GalleryLostException) {
            _queue.update { it.interrupt(key) }
        } catch (e: CameraException.Unsupported) {
            log("The camera does not send ${entry.file.info.fileName}: $e")
            ledger.recordRefused(key)
            _queue.update { it.refuse(key) }
        } catch (e: IOException) {
            failed(entry.file, e)
        } catch (e: CameraException) {
            log("Could not import ${entry.file.info.fileName}: $e")
            _queue.update { it.fail(key, ImportFailure.Camera) }
        }
    }

    private fun failed(file: CameraFile, e: IOException) {
        log("Could not save ${file.info.fileName}: $e")
        _queue.update { it.fail(file.key, ImportFailure.Storage) }
    }

    /** Transfers what is missing of the file. Returns false if something more important came up. */
    private suspend fun download(item: CameraItem, session: GallerySession, file: CameraFile, part: Part): Boolean {
        val key = file.key
        while (true) {
            val automatic = _queue.value[key]?.automatic ?: false
            val priority = if (automatic) RequestPriority.AutoImport else RequestPriority.Import
            val had = part.bytes
            val end = try {
                scheduler.request("original:${item.id}", priority, boundTo = session, abortable = true) {
                    transfer(it, item, key, part)
                }
            } catch (e: CameraException) {
                if (part.bytes == 0L) throw e
                if (part.bytes == had) {
                    // Not a single piece more: do not insist on this way of doing it.
                    log("The camera did not carry on with ${file.info.fileName}: $e")
                    carriesOn = false
                    part.startOver()
                }
                // It has sent some of the file, so it does send this kind.
                throw if (e is CameraException.Unsupported) CameraException.Protocol("Could not carry on", e) else e
            } finally {
                _progress.value?.takeIf { it.key == key }?.let { now -> _queue.update { it.receive(key, now.fraction) } }
            }
            when (end) {
                DownloadEnd.Complete -> return true
                DownloadEnd.Changed -> part.startOver()
                DownloadEnd.Stopped -> {
                    if (scheduler.session.value !== session) return false
                    // The screen often asks in steps. What the user wants imported does not wait forever.
                    if (automatic) scheduler.awaitQuiet() else withTimeoutOrNull(PATIENCE) { scheduler.awaitQuiet() }
                    if (automatic && _queue.value.next()?.automatic == false) return false
                }
            }
        }
    }

    /** Runs with the camera to itself. */
    private suspend fun transfer(session: GallerySession, item: CameraItem, key: MediaKey, part: Part): DownloadEnd {
        val begun = timeSource.markNow()
        val floor = _queue.value[key]?.received ?: 0f
        part.idle = part.idle ?: lastSent?.elapsedNow()
        val sink = PartSink(part.target.open(part.bytes), part)
        try {
            val after = if (part.bytes == 0L) null else DownloadedPart(part.bytes, part.total, part.beginning.toByteArray())
            return session.gallery.download(
                item.handle, sink, after,
                stop = { scheduler.mustYield(session) && (carriesOn || scheduler.session.value !== session) },
            ) { transferred ->
                part.total = transferred.totalBytes
                val total = transferred.totalBytes ?: part.expected
                // Whole percents only: nothing shows finer steps, and every update wakes the UI.
                if (total != null && total > 0) {
                    val fraction = (transferred.bytesTransferred * 100 / total).coerceIn(0, 100) / 100f
                    _progress.value = ImportProgress(key, maxOf(floor, fraction))
                }
            }.also {
                sink.close()
                holdForNext(session, key, it)
            }
        } catch (e: Exception) {
            try {
                sink.close()
            } catch (_: IOException) {
                // The sink remembers it.
            }
            // The gallery reports every failure as the camera's, even a full phone.
            throw sink.failure ?: e
        } finally {
            part.sending += begun.elapsedNow()
            part.stints++
            lastSent = timeSource.markNow()
        }
    }

    /** Keeps previews nobody has asked to see from getting in before the rest of this file, or the next one. */
    private fun holdForNext(session: GallerySession, key: MediaKey, end: DownloadEnd) {
        val queue = _queue.value
        val next = (if (end == DownloadEnd.Complete) queue.next() else queue[key]) ?: return
        // Finding out about the next file takes requests that the hold would keep waiting.
        if (!library.isConfirmed(next.key, session)) return
        scheduler.holdFor(if (next.automatic) RequestPriority.AutoImport else RequestPriority.Import, session)
    }

    private suspend fun save(item: CameraItem, file: CameraFile, part: Part) {
        // Once visible, a late cancel must not lose the record of it.
        withContext(NonCancellable) {
            try {
                val begun = timeSource.markNow()
                val id = part.target.publish(part.bytes)
                onSaved(id)
                ledger.recordImported(file.key, id)
                _queue.update { it.finish(file.key) }
                timing(
                    "import ${file.info.fileName}: ${part.bytes} bytes, camera idle before ${part.idle.ms}, " +
                        "sent in ${part.sending.ms} and ${part.stints} parts, created in ${part.creating.ms}, saved in ${begun.elapsedNow().ms}",
                )
                library.learnFromOriginal(item, file, part.beginning.toByteArray())
            } catch (e: IOException) {
                part.target.discard()
                failed(file, e)
            }
        }
    }

    // -- Files on their way ----------------------------------------------------------------------

    /** What the phone has of a file so far. */
    private class Part(val target: PendingImport, val expected: Long?, val creating: Duration) {
        var bytes = 0L
        var total: Long? = null

        /** Tells the file from others when carrying on, and which way up the photo belongs. */
        val beginning = ByteArrayOutputStream()

        var idle: Duration? = null
        var sending = Duration.ZERO
        var stints = 0

        fun startOver() {
            bytes = 0
            total = null
            beginning.reset()
        }
    }

    /** Throws nothing itself. The [Result] fails with an [IOException]. */
    private fun part(file: CameraFile): Deferred<Result<Part>> = parts.getOrPut(file.key) {
        // In the scope of this object, so that cancelling an import never leaves a file nobody knows of.
        scope.async {
            val begun = timeSource.markNow()
            try {
                Result.success(Part(store.create(file.info), file.info.sizeBytes, begun.elapsedNow()))
            } catch (e: IOException) {
                Result.failure(e)
            }
        }
    }

    private fun ImportQueue.hasLeftovers() = parts.keys.any { this[it]?.status?.isActive != true }

    /** Deletes what there is of files that are not to be imported any more. */
    private suspend fun discardLeftovers() {
        val queue = _queue.value
        for (key in parts.keys.filter { queue[it]?.status?.isActive != true }) {
            // Null if it could not even be created.
            parts.remove(key)?.await()?.getOrNull()?.target?.discard()
        }
    }

    /** Remembers its own failure, to tell a storage problem from a camera problem. Counts for [part]. */
    private class PartSink(private val target: OutputStream, private val part: Part) : OutputStream() {
        var failure: IOException? = null
            private set

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            guard { target.write(b, off, len) }
            part.bytes += len
            val missing = BEGINNING_BYTES - part.beginning.size()
            if (missing > 0) part.beginning.write(b, off, minOf(len, missing))
        }

        override fun flush() = guard { target.flush() }
        override fun close() = guard { target.close() }

        private inline fun guard(block: () -> Unit) {
            try {
                block()
            } catch (e: IOException) {
                failure = failure ?: e
                throw e
            }
        }
    }

    private companion object {
        /** The EXIF block comes first and is at most this long. */
        const val BEGINNING_BYTES = 64 * 1024 + 4

        /** How long an import the user asked for waits for the screen to be served. */
        val PATIENCE = 1.seconds

        val RECORD_EVERY = 1.seconds

        val timeSource = TimeSource.Monotonic
        val Duration?.ms get() = if (this == null) "-" else "$inWholeMilliseconds ms"
    }
}
