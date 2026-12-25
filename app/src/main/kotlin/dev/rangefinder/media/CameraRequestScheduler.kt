package dev.rangefinder.media

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Most urgent first. The camera does one thing at a time, so this order decides what feels fast. */
enum class RequestPriority {
    /** The photo open in the viewer. */
    Viewer,
    VisibleThumbnail,
    VisiblePreview,

    /** Originals the user asked for. */
    Import,

    /** Previews next to the one in the viewer. */
    Nearby,

    /** What scrolling on will bring on screen. */
    Ahead,

    /**
     * Info and thumbnails for the whole card, which "Import new" depends on. About 150 ms a file and
     * thousands of files, so also wait for [CameraRequestScheduler.awaitQuiet] before each.
     */
    Index,

    /** Originals nobody asked for. Gives way to anything on screen, even mid-transfer. */
    AutoImport,

    /**
     * Previews of photos nobody looked at yet, to learn which way up they belong. After imports,
     * because an original tells the same.
     */
    PreviewPrefetch,
}

/** One stretch of the camera being in gallery mode. Handles are only trusted within a session. */
class GallerySession(val gallery: CameraGallery, private val alive: () -> Boolean = { true }) {
    val isAlive: Boolean get() = alive()
}

/** The gallery a request was tied to is gone. Look the file up again before retrying. */
class GalleryLostException : Exception("The camera left gallery mode")

/**
 * Runs camera requests one at a time, most urgent first, and in arrival order within a priority.
 *
 * - A request lives as long as somebody waits for it: cancel the caller and it leaves the queue.
 * - Asking twice for the same key shares one transfer, at the more urgent of the two priorities.
 * - Without a session, requests wait. They carry on when the next one is attached.
 */
class CameraRequestScheduler(
    scope: CoroutineScope,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private val lock = Any()
    private val requests = LinkedHashMap<String, Request<*>>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var running: Request<*>? = null
    private var sequence = 0L

    /** How many requests have run, for the timing log. */
    @Volatile
    var executed = 0
        private set

    @Volatile
    private var lastUrgent = timeSource.markNow()

    /** Requests somebody is looking at a placeholder for. */
    private val urgent = MutableStateFlow(0)

    private val _session = MutableStateFlow<GallerySession?>(null)
    val session: StateFlow<GallerySession?> = _session.asStateFlow()

    init {
        scope.launch {
            while (true) {
                val next = takeNext()
                if (next == null) wake.receive() else execute(next.first, next.second)
            }
        }
    }

    /**
     * Returns once nothing on screen has been waiting for the camera for [period]. What is on screen
     * is often asked for in steps, and background work must not slip in between them.
     */
    suspend fun awaitQuiet(period: Duration = QUIET) {
        while (true) {
            urgent.first { it == 0 }
            val left = period - lastUrgent.elapsedNow()
            if (!left.isPositive()) return
            delay(left)
        }
    }

    fun attach(session: GallerySession) {
        replaceSession(session)
        wake.trySend(Unit)
    }

    /** Does nothing if [session] is no longer the current one. */
    fun detach(session: GallerySession) = synchronized(lock) {
        if (_session.value === session) replaceSession(null)
    }

    /** Detaches the current session and aborts a download that is under way in it. */
    fun release() = synchronized(lock) {
        replaceSession(null)
        running?.takeIf { it.abortable }?.job?.cancel()
        Unit
    }

    private fun replaceSession(session: GallerySession?) = synchronized(lock) {
        _session.value = session
        val stale = requests.values.filter {
            it !== running && it.boundTo != null && it.boundTo !== session
        }
        stale.forEach { it.fail(GalleryLostException()) }
    }

    /**
     * @param boundTo fail with [GalleryLostException] instead of running in any other session.
     * @param abortable whether [block] may be cancelled once started. Only true for downloads:
     * small transfers are cheaper to finish, and [block] should cache what it fetched.
     * An aborted [block] may be started again from the beginning.
     */
    suspend fun <T> request(
        key: String,
        priority: RequestPriority,
        boundTo: GallerySession? = null,
        abortable: Boolean = false,
        block: suspend (GallerySession) -> T,
    ): T {
        val waiter = Waiter(priority)
        val request = synchronized(lock) {
            if (boundTo != null && boundTo !== _session.value) throw GalleryLostException()
            @Suppress("UNCHECKED_CAST")
            val shared = requests[key]?.takeIf { it.boundTo === boundTo } as Request<T>?
            val request = shared
                ?: Request(key, sequence++, boundTo, abortable, block).also { requests[key] = it }
            request.waiters += waiter
            if (request !== running) preemptFor(priority)
            request
        }
        wake.trySend(Unit)
        val isUrgent = priority <= RequestPriority.VisiblePreview
        if (isUrgent) urgent.update { it + 1 }
        try {
            return request.result.await()
        } finally {
            if (isUrgent) {
                lastUrgent = timeSource.markNow()
                urgent.update { it - 1 }
            }
            synchronized(lock) {
                request.waiters -= waiter
                if (request.waiters.isEmpty() && !request.result.isCompleted) request.abandon()
            }
        }
    }

    private fun preemptFor(priority: RequestPriority) {
        val current = running ?: return
        if (priority <= RequestPriority.VisiblePreview &&
            current.abortable &&
            current.priority() == RequestPriority.AutoImport &&
            current.preemptions < MAX_PREEMPTIONS &&
            !current.preempted
        ) {
            current.preempted = true
            current.preemptions++
            current.job?.cancel()
        }
    }

    private fun takeNext(): Pair<Request<*>, GallerySession>? = synchronized(lock) {
        val session = _session.value ?: return null
        val next = requests.values
            .filter { it.waiters.isNotEmpty() }
            .minWithOrNull(compareBy({ it.priority() }, { it.order })) ?: return null
        running = next
        next to session
    }

    private suspend fun <T> execute(request: Request<T>, session: GallerySession) {
        val outcome = supervisorScope {
            val job = async(start = CoroutineStart.LAZY) { request.block(session) }
            synchronized(lock) {
                request.job = job
                // All of these can happen between being picked and getting here.
                val released = _session.value !== session
                if (request.preempted || (request.abortable && (request.abandoned || released))) job.cancel()
            }
            try {
                Result.success(job.await())
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                Result.failure(e)
            }
        }
        synchronized(lock) {
            executed++
            running = null
            request.job = null
            val wasPreempted = request.preempted
            request.preempted = false
            outcome.fold(
                onSuccess = { request.succeed(it) },
                onFailure = { error ->
                    if (error is CameraException.Io || (error is CameraException && !session.isAlive)) detach(session)
                    val lost = _session.value !== session &&
                        (error is CameraException || error is CancellationException)
                    when {
                        request.waiters.isEmpty() -> request.fail(error)
                        // Unbound requests stay queued for the next session.
                        lost -> if (request.boundTo != null) request.fail(GalleryLostException())
                        error is CancellationException && wasPreempted -> Unit // Still queued.
                        error is CancellationException ->
                            request.fail(IllegalStateException("Camera request was cancelled", error))
                        else -> request.fail(error)
                    }
                },
            )
        }
    }

    private class Waiter(val priority: RequestPriority)

    /** Every member is guarded by [lock]. */
    private inner class Request<T>(
        val key: String,
        val order: Long,
        val boundTo: GallerySession?,
        val abortable: Boolean,
        val block: suspend (GallerySession) -> T,
    ) {
        val result = CompletableDeferred<T>()
        val waiters = mutableListOf<Waiter>()
        var job: Job? = null
        var preempted = false
        var preemptions = 0
        var abandoned = false

        fun priority() = waiters.minOfOrNull { it.priority } ?: RequestPriority.AutoImport

        fun succeed(value: T) {
            requests.remove(key, this)
            result.complete(value)
        }

        fun fail(error: Throwable) {
            requests.remove(key, this)
            result.completeExceptionally(error)
        }

        fun abandon() {
            // A small transfer already under way stays joinable: it finishes and gets cached.
            if (this === running && !abortable) return
            abandoned = true
            requests.remove(key, this)
            job?.cancel()
        }
    }

    private companion object {
        /** After this many restarts an automatic import runs through, or it would never finish. */
        const val MAX_PREEMPTIONS = 3
        val QUIET = 300.milliseconds
    }
}
