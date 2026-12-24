package dev.rangefinder.media

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One file on the card. The object stays the same while its [file] info arrives, so the list
 * does not change, and the grid does not recompose, each time one more file is described.
 */
class CameraItem internal constructor(val handle: MediaHandle, known: CameraFile? = null) {
    /** Stable within the list, and what the viewer route carries. */
    val id: Long get() = handle.value.toLong()

    private val _file = MutableStateFlow(known)

    /** Null until loaded. May be left over from an earlier connection until checked again. */
    val file: StateFlow<CameraFile?> = _file.asStateFlow()

    /** The session in which the camera itself confirmed [file]. */
    @Volatile
    internal var confirmedIn: GallerySession? = null
        private set

    internal fun confirm(file: CameraFile, session: GallerySession) {
        _file.value = file
        confirmedIn = session
    }
}

enum class LibraryPhase {
    /** No Wi-Fi link. */
    Offline,

    /** Linked, and waiting for the camera to list its files. */
    Opening,

    /** Linked, but remote shooting has the camera. */
    RemoteInUse,

    /** The camera refused to open its gallery. Tried again on its own, or with [CameraLibrary.retry]. */
    OpenFailed,
    Live,
}

data class CameraLibraryState(
    val phase: LibraryPhase = LibraryPhase.Offline,
    /** Newest first. Kept after the link drops, so what is cached can still be looked at. */
    val items: List<CameraItem> = emptyList(),
    /** True once every file's info was confirmed in this session. */
    val indexed: Boolean = false,
)

enum class Rendition { Thumbnail, Preview }

/** What is on the camera's card, and the only way the app reads images from it. */
class CameraLibrary(
    private val link: CameraLink,
    private val scheduler: CameraRequestScheduler,
    private val thumbnails: RenditionCache,
    private val previews: RenditionCache,
    private val snapshots: CameraSnapshots,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val timing: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(CameraLibraryState())
    val state: StateFlow<CameraLibraryState> = _state.asStateFlow()

    /** Counts confirmed files, for observers that derive something from all of them. */
    private val confirmations = MutableStateFlow(0)

    /** Every file confirmed in the current session; empty until the whole card is indexed. */
    val confirmedFiles: Flow<List<CameraItem>> =
        combine(_state, confirmations, scheduler.session) { state, _, session ->
            if (!state.indexed || session == null) emptyList()
            else state.items.filter { it.confirmedIn === session }
        }

    /** When the gallery was asked for, until its first thumbnail has come. */
    @Volatile
    private var opened: TimeMark? = null

    private val screens = MutableStateFlow(0)
    private val retries = Channel<Unit>(Channel.CONFLATED)
    private val withoutPreview: MutableSet<MediaKey> = ConcurrentHashMap.newKeySet()

    init {
        scope.launch { followPairing() }
        scope.launch {
            link.state.map { (it as? LinkState.Wifi)?.camera }.distinctUntilChanged().collectLatest { camera ->
                if (camera != null) {
                    serve(camera)
                } else {
                    scheduler.session.value?.let(scheduler::detach)
                    setPhase(LibraryPhase.Offline)
                }
            }
        }
    }

    /**
     * Call while a library screen is resumed. The library only takes the camera into gallery mode
     * then, so that it never pulls it away from the Remote screen.
     */
    fun onScreenResumed() = screens.update { it + 1 }
    fun onScreenPaused() = screens.update { it - 1 }

    /**
     * Stops using the camera at once, so that Remote does not have to wait for a transfer to end.
     * Imports start the interrupted file again when a library screen is back.
     */
    fun releaseCamera() = scheduler.release()

    fun retry() {
        retries.trySend(Unit)
    }

    /** Loads the item's info unless this session already has. Waits while there is no gallery. */
    suspend fun loadInfo(item: CameraItem, priority: RequestPriority): CameraFile {
        val current = scheduler.session.value
        if (current != null && item.confirmedIn === current) item.file.value?.let { return it }
        return scheduler.request("info:${item.id}", priority) { session ->
            CameraFile(session.gallery.info(item.handle)).also {
                item.confirm(it, session)
                confirmations.update { count -> count + 1 }
            }
        }
    }

    /**
     * JPEG bytes of the item, from disk if they were ever fetched before. Without a gallery and
     * a cached copy this waits, so a cell on screen fills in by itself after a reconnect.
     */
    suspend fun load(item: CameraItem, rendition: Rendition, priority: RequestPriority): ByteArray {
        val cache = cacheFor(rendition)
        item.file.value?.let { known -> cache.get(known.key)?.let { return it } }
        while (true) {
            val file = loadInfo(item, priority)
            cache.get(file.key)?.let { return it }
            if (rendition == Rendition.Preview && (file.info.kind == MediaKind.Movie || file.key in withoutPreview)) {
                throw CameraException.Unsupported("${file.info.fileName} has no preview")
            }
            val session = item.confirmedIn ?: continue
            try {
                return scheduler.request("$rendition:${item.id}", priority, boundTo = session) {
                    fetch(it, item, file, rendition).also { jpeg -> cache.put(file.key, jpeg) }
                }
            } catch (_: GalleryLostException) {
                // The handle may mean another file now: confirm it again first.
            }
        }
    }

    private suspend fun fetch(
        session: GallerySession,
        item: CameraItem,
        file: CameraFile,
        rendition: Rendition,
    ): ByteArray {
        if (rendition == Rendition.Thumbnail) {
            return session.gallery.thumbnail(item.handle).also {
                opened?.let { timing("gallery: first new thumbnail after ${it.elapsedNow().inWholeMilliseconds} ms") }
                opened = null
            }
        }
        try {
            return session.gallery.preview(item.handle)
        } catch (e: CameraException.Unsupported) {
            withoutPreview += file.key
            throw e
        }
    }

    /**
     * Finds [key] on the card. Waits until the file is confirmed, and returns null once the whole
     * card was read without finding it.
     */
    suspend fun find(key: MediaKey): Pair<CameraItem, GallerySession>? {
        var found: Pair<CameraItem, GallerySession>? = null
        combine(_state, confirmations, scheduler.session) { state, _, session ->
            val item = state.items.find {
                session != null && it.confirmedIn === session && it.file.value?.key == key
            }
            if (item != null && session != null) found = item to session
            item != null || (state.phase == LibraryPhase.Live && state.indexed && session != null)
        }.first { it }
        return found
    }

    private fun cacheFor(rendition: Rendition) =
        if (rendition == Rendition.Thumbnail) thumbnails else previews

    private fun setPhase(phase: LibraryPhase) = _state.update { it.copy(phase = phase) }

    private suspend fun followPairing() {
        link.paired.map { it?.address }.distinctUntilChanged().collectLatest { address ->
            _state.update { it.copy(items = emptyList(), indexed = false) }
            if (address == null) return@collectLatest
            val known = snapshots.load(address).map { CameraItem(it.handle, CameraFile(it)) }
            // Never overwrite a list that came from the camera in the meantime.
            _state.update { if (it.phase == LibraryPhase.Live || it.items.isNotEmpty()) it else it.copy(items = known) }
        }
    }

    /** Runs for as long as [camera] is the current one. */
    private suspend fun serve(camera: Camera) = coroutineScope {
        launch {
            combine(camera.mode, camera.disconnected, ::Pair).collect {
                scheduler.session.value?.let { if (!it.isAlive) scheduler.detach(it) }
            }
        }
        var failures = 0
        while (true) {
            setPhase(
                when (camera.mode.value) {
                    CameraMode.Remote -> LibraryPhase.RemoteInUse
                    CameraMode.Closed -> LibraryPhase.Offline
                    else -> LibraryPhase.Opening
                },
            )
            // Closed: the link reports the drop next, which ends this function.
            if (camera.mode.value == CameraMode.Closed) awaitCancellation()
            screens.first { it > 0 }
            setPhase(LibraryPhase.Opening)
            try {
                browse(camera)
                failures = 0
            } catch (e: CameraException) {
                log("Opening the gallery failed: $e")
                // Once may be bad luck, and is not worth a message that then goes away by itself.
                if (failures == 0 && camera.disconnected.value == null) {
                    failures++
                    delay(FIRST_RETRY)
                    continue
                }
                setPhase(LibraryPhase.OpenFailed)
                withTimeoutOrNull((1 shl failures++.coerceAtMost(4)).seconds) { retries.receive() }
            }
        }
    }

    /** Opens the gallery and keeps the list current until something else takes the camera. */
    private suspend fun browse(camera: Camera) = coroutineScope {
        val started = TimeSource.Monotonic.markNow()
        val gallery = camera.openGallery()
        val session = GallerySession(gallery) {
            camera.disconnected.value == null && camera.mode.value == CameraMode.Gallery
        }
        // Listen before listing, or a photo taken in between is missed.
        val added = Channel<MediaHandle>(Channel.UNLIMITED)
        launch(start = CoroutineStart.UNDISPATCHED) { gallery.added.collect { added.send(it) } }
        val handles = gallery.handles()

        scheduler.attach(session)
        _state.update { old ->
            // Handles usually still mean the same file. Showing what we knew avoids a blank grid;
            // indexing corrects it if the card was changed.
            val known = old.items.associateBy { it.handle }
            CameraLibraryState(LibraryPhase.Live, handles.map { known[it] ?: CameraItem(it) }, indexed = false)
        }
        log("Gallery open with ${handles.size} files")
        opened = started
        timing("gallery: ${handles.size} files listed after ${started.elapsedNow().inWholeMilliseconds} ms")

        launch {
            for (handle in added) {
                _state.update { state ->
                    if (state.items.any { it.handle == handle }) state
                    else state.copy(items = listOf(CameraItem(handle)) + state.items)
                }
            }
        }
        launch { _state.map { it.items }.distinctUntilChanged().collectLatest { index(it, session) } }

        scheduler.session.first { it !== session }
        coroutineContext.cancelChildren()
    }

    private suspend fun index(items: List<CameraItem>, session: GallerySession) {
        for (item in items) {
            if (item.confirmedIn !== session) skippingUnreadable { loadInfo(item, RequestPriority.Index) }
        }
        _state.update { it.copy(indexed = true) }
        link.paired.value?.let { camera -> snapshots.save(camera.address, items.mapNotNull { it.file.value?.info }) }
        for (item in items) {
            val key = item.file.value?.key ?: continue
            if (!thumbnails.contains(key)) {
                skippingUnreadable { load(item, Rendition.Thumbnail, RequestPriority.ThumbnailPrefetch) }
            }
        }
    }

    /** One bad file must not stop the rest. A lost link does not surface here; it only waits. */
    private suspend fun skippingUnreadable(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CameraException) {
            log("Skipped a file: $e")
        }
    }

    private companion object {
        val FIRST_RETRY = 250.milliseconds
    }
}
