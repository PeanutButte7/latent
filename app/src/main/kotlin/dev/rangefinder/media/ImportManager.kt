package dev.rangefinder.media

import dev.rangefinder.camera.CameraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

enum class ImportPhase {
    Idle,
    Running,

    /** There is work, but no camera to do it with. Carries on by itself once there is. */
    Waiting,
}

/** Progress of the file being transferred. */
data class ImportProgress(val key: MediaKey, val fraction: Float)

/** Copies originals to the phone, one at a time, sharing the camera with browsing. */
class ImportManager(
    private val library: CameraLibrary,
    private val scheduler: CameraRequestScheduler,
    private val store: ImportStore,
    private val ledger: ImportLedger,
    imported: Flow<ImportedIndex?>,
    autoImport: Flow<Boolean>,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private val _queue = MutableStateFlow(ImportQueue())
    val queue: StateFlow<ImportQueue> = _queue.asStateFlow()

    private val _progress = MutableStateFlow<ImportProgress?>(null)
    val progress: StateFlow<ImportProgress?> = _progress.asStateFlow()

    val phase: StateFlow<ImportPhase> = combine(_queue, scheduler.session) { queue, session ->
        when {
            !queue.isActive -> ImportPhase.Idle
            session != null -> ImportPhase.Running
            else -> ImportPhase.Waiting
        }
    }.stateIn(scope, SharingStarted.Eagerly, ImportPhase.Idle)

    /** Files this phone has never imported, newest first. Empty until the whole card is known. */
    val newFiles: StateFlow<List<CameraFile>> = combine(library.confirmedFiles, imported) { items, index ->
        if (index == null) emptyList() else items.mapNotNull { it.file.value }.filter(index::isNew)
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    @Volatile
    private var transfer: Job? = null

    /** Everything queued since the app started. Auto-import offers each file only once. */
    private val offered = MutableStateFlow<Set<MediaKey>>(emptySet())

    init {
        scope.launch {
            try {
                store.removeLeftovers()
            } catch (e: IOException) {
                log("Could not remove unfinished imports: $e")
            }
            while (true) {
                scheduler.session.first { it != null }
                val entry = _queue.first { it.next() != null }.next() ?: continue
                val job = launch { import(entry) }
                transfer = job
                // Cancelled between being picked and becoming cancellable.
                if (_queue.value[entry.key]?.status?.isActive != true) job.cancel()
                job.join()
                _progress.value = null
            }
        }
        scope.launch {
            combine(autoImport, newFiles) { on, files -> if (on) files else emptyList() }.collect { files ->
                val fresh = files.filter { it.key !in offered.value }
                if (fresh.isNotEmpty()) enqueue(fresh, automatic = true)
            }
        }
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
        val (item, session) = library.find(key) ?: run {
            _queue.update { it.start(key).fail(key, ImportFailure.Missing) }
            return
        }
        _queue.update { it.start(key) }
        try {
            val id = download(item, session, entry)
            // Once published, a late cancel must not lose the record of it.
            withContext(NonCancellable) { ledger.recordImported(key, id) }
            _queue.update { it.finish(key) }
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
            log("Could not save ${entry.file.info.fileName}: $e")
            _queue.update { it.fail(key, ImportFailure.Storage) }
        } catch (e: CameraException) {
            log("Could not import ${entry.file.info.fileName}: $e")
            _queue.update { it.fail(key, ImportFailure.Camera) }
        }
    }

    private suspend fun download(item: CameraItem, session: GallerySession, entry: ImportEntry): Long {
        val info = entry.file.info
        val priority = if (entry.automatic) RequestPriority.AutoImport else RequestPriority.Import
        var pending: PendingImport? = null
        try {
            scheduler.request("original:${item.id}", priority, boundTo = session, abortable = true) {
                // May run again from the start if browsing interrupted it.
                val target = store.create(info)
                pending = target
                try {
                    val start = ByteArrayOutputStream()
                    val sink = GuardedSink(target.open(), start)
                    try {
                        it.gallery.download(item.handle, sink) { transferred ->
                            val total = transferred.totalBytes ?: info.sizeBytes
                            if (total != null && total > 0) report(entry.key, transferred.bytesTransferred, total)
                        }
                        sink.close()
                        library.learnFromOriginal(item, entry.file, start.toByteArray())
                    } catch (e: Exception) {
                        try {
                            sink.close()
                        } catch (_: IOException) {
                            // The sink remembers it.
                        }
                        // The gallery reports every failure as the camera's, even a full phone.
                        throw sink.failure ?: e
                    }
                } catch (e: Exception) {
                    withContext(NonCancellable) { target.discard() }
                    throw e
                }
            }
            return withContext(NonCancellable) { pending!!.publish() }
        } catch (e: Exception) {
            withContext(NonCancellable) { pending?.discard() }
            throw e
        }
    }

    /** Whole percents only: nothing shows finer steps, and every update wakes the UI. */
    private fun report(key: MediaKey, done: Long, total: Long) {
        _progress.value = ImportProgress(key, (done * 100 / total).coerceIn(0, 100) / 100f)
    }

    /**
     * Remembers its own failure, to tell a storage problem from a camera problem. Copies the
     * beginning of the file to [start].
     */
    private class GuardedSink(private val target: OutputStream, private val start: ByteArrayOutputStream) :
        OutputStream() {
        var failure: IOException? = null
            private set

        override fun write(b: Int) = guard { target.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            guard { target.write(b, off, len) }
            val missing = START_BYTES - start.size()
            if (missing > 0) start.write(b, off, minOf(len, missing))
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
        const val START_BYTES = 64 * 1024 + 4
    }
}
