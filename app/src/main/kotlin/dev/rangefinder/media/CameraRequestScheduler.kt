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

    /** Originals nobody asked for. */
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

    /** Requests less urgent than this wait for a download that is about to be asked for. */
    private var held: RequestPriority? = null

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

    /** Ends the current session, which a download under way in it finds out from [mustYield]. */
    fun release() = replaceSession(null)

    /**
     * Announces that the next download follows in a moment, so that nothing less urgent than [priority]
     * slips in before it: a single preview would hold it up for a second. Ends when a download is asked
     * for, with the session, or with [endHold]. Call it from within the download before, as the next
     * request is picked the instant that one ends.
     */
    fun holdFor(priority: RequestPriority, session: GallerySession) = synchronized(lock) {
        if (_session.value === session) held = priority
    }

    fun endHold() {
        synchronized(lock) { held = null }
        wake.trySend(Unit)
    }

    /**
     * For a long request running in [session] to ask now and then: whether it should end early, because
     * something on screen waits for the camera or because the session is over.
     */
    fun mustYield(session: GallerySession): Boolean = synchronized(lock) {
        _session.value !== session || requests.values.any {
            it !== running && it.waiters.isNotEmpty() && it.priority() <= RequestPriority.VisiblePreview
        }
    }

    private fun replaceSession(session: GallerySession?) = synchronized(lock) {
        _session.value = session
        held = null
        val stale = requests.values.filter {
            it !== running && it.boundTo != null && it.boundTo !== session
        }
        stale.forEach { it.fail(GalleryLostException()) }
    }

    /**
     * @param boundTo fail with [GalleryLostException] instead of running in any other session.
     * @param abortable whether [block] is cancelled along with its last caller once started. Only true
     * for downloads: small transfers are cheaper to finish, and [block] should cache what it fetched.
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
            if (abortable) held = null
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

    private fun takeNext(): Pair<Request<*>, GallerySession>? = synchronized(lock) {
        val session = _session.value ?: return null
        val limit = held ?: RequestPriority.entries.last()
        val next = requests.values
            .filter { it.waiters.isNotEmpty() && it.priority() <= limit }
            .minWithOrNull(compareBy({ it.priority() }, { it.order })) ?: return null
        running = next
        next to session
    }

    private suspend fun <T> execute(request: Request<T>, session: GallerySession) {
        val outcome = supervisorScope {
            val job = async(start = CoroutineStart.LAZY) { request.block(session) }
            synchronized(lock) {
                request.job = job
                // This can happen between being picked and getting here.
                if (request.abortable && request.abandoned) job.cancel()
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
        val QUIET = 300.milliseconds
    }
}
