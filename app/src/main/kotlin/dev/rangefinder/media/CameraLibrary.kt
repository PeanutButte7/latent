package dev.rangefinder.media

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.readJpegHeader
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
import java.util.concurrent.atomic.AtomicInteger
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

    private val _shape = MutableStateFlow<PhotoShape?>(null)

    /** Which way up the photo belongs. Null until learned: do not show a thumbnail before that. */
    val shape: StateFlow<PhotoShape?> = _shape.asStateFlow()

    private val _thumbnailEdge = MutableStateFlow<Int?>(null)

    /** Long edge of the thumbnail in pixels. Null until it was loaded, 0 if there is none. */
    val thumbnailEdge: StateFlow<Int?> = _thumbnailEdge.asStateFlow()

    /** The session in which the camera itself confirmed [file]. */
    @Volatile
    internal var confirmedIn: GallerySession? = null
        private set

    internal fun confirm(file: CameraFile, shape: PhotoShape?, session: GallerySession) {
        // First, so that the image of a new file is never turned like that of the old one.
        _shape.value = shape
        _file.value = file
        confirmedIn = session
    }

    /** [file] turned out to be still true in [session], without asking for this item itself. */
    internal fun trust(session: GallerySession) {
        confirmedIn = session
    }

    internal fun learn(shape: PhotoShape) {
        _shape.value = shape
    }

    internal fun learnThumbnailEdge(pixels: Int) {
        _thumbnailEdge.value = pixels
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
    private val shapes: PhotoShapes,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    internal val timing: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(CameraLibraryState())
    val state: StateFlow<CameraLibraryState> = _state.asStateFlow()

    /** How many requests the camera has answered or refused, for the timing log. */
    internal val requestCount: Int get() = scheduler.executed

    /** Counts confirmed files, for observers that derive something from all of them. */
    private val confirmations = MutableStateFlow(0)

    /** Every file confirmed in the current session; empty until the whole card is indexed. */
    val confirmedFiles: Flow<List<CameraItem>> =
        combine(_state, confirmations, scheduler.session) { state, _, session ->
            if (!state.indexed || session == null) emptyList()
            else state.items.filter { it.confirmedIn === session }
        }

    private val _layoutChanges = MutableStateFlow(0)

    /** Changes whenever the aspect ratio of any item may have. */
    val layoutChanges: StateFlow<Int> = _layoutChanges.asStateFlow()

    /** Of each rendition, how many more to describe in the log. */
    private val toDescribe = Rendition.entries.associateWith { AtomicInteger(DESCRIBED_IMAGES) }

    /** Seen a thumbnail that says it is turned. Then one that says it is not can be believed. */
    @Volatile
    private var thumbnailsMarkTurned = false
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
        return scheduler.request("info:${item.id}", priority) { session -> readInfo(item, session) }
    }

    private suspend fun readInfo(item: CameraItem, session: GallerySession): CameraFile {
        val file = CameraFile(session.gallery.info(item.handle))
        val changed = item.file.value != file
        item.confirm(file, shapes.find(file), session)
        if (changed) _layoutChanges.update { it + 1 }
        confirmations.update { it + 1 }
        return file
    }

    /**
     * JPEG bytes of the item, from disk if they were ever fetched before. Without a gallery and
     * a cached copy this waits, so a cell on screen fills in by itself after a reconnect.
     *
     * [CameraItem.shape] is up to date when this returns, and the JPEG's EXIF orientation agrees
     * with it, also where the camera left it out.
     */
    suspend fun load(item: CameraItem, rendition: Rendition, priority: RequestPriority): ByteArray {
        val jpeg = loadStored(item, rendition, priority)
        val file = item.file.value ?: return jpeg
        learnShape(item, file, rendition, jpeg)
        return upright(jpeg, item.shape.value)
    }

    /**
     * The first step for a cell on screen. Afterwards the item's file and [CameraItem.thumbnailEdge]
     * are known, and its [CameraItem.shape] if the thumbnail tells.
     */
    suspend fun prepareThumbnail(item: CameraItem) {
        if (item.file.value != null && item.thumbnailEdge.value != null) return
        load(item, Rendition.Thumbnail, RequestPriority.VisibleThumbnail)
    }

    /** Originals tell which way up a photo belongs, too. [start] is the beginning of the file. */
    suspend fun learnFromOriginal(item: CameraItem, file: CameraFile, start: ByteArray) {
        readJpegHeader(start)?.takeIf { it.orientation != null }?.let { learn(item, file, shapeOf(it, file.info)) }
    }

    private suspend fun learnShape(item: CameraItem, file: CameraFile, rendition: Rendition, jpeg: ByteArray) {
        val header = readJpegHeader(jpeg)
        if (rendition == Rendition.Thumbnail) item.learnThumbnailEdge(maxOf(header?.width ?: 0, header?.height ?: 0))
        if (header == null || file.info.kind == MediaKind.Movie) return
        if (rendition == Rendition.Thumbnail && (header.orientation ?: 1) != 1) thumbnailsMarkTurned = true
        if (toDescribe.getValue(rendition).getAndUpdate { (it - 1).coerceAtLeast(0) } > 0) {
            log(
                "$rendition of ${file.info.fileName}: ${header.width}x${header.height}, ${jpeg.size} bytes, " +
                    "EXIF orientation ${header.orientation ?: "missing"}; the camera reports ${file.info.widthPx}x${file.info.heightPx}",
            )
        }
        val known = item.shape.value
        val shape = when (rendition) {
            Rendition.Thumbnail -> {
                if (known != null) return
                shapeFromThumbnail(header, file.info, thumbnailsMarkTurned) ?: return
            }
            Rendition.Preview -> shapeOf(header, file.info).also {
                // Without a word about its orientation it is no better than what is known.
                if (header.orientation == null && known != null && known.orientation != 1 && !it.isPortrait) return
            }
        }
        learn(item, file, shape)
    }

    private suspend fun learn(item: CameraItem, file: CameraFile, shape: PhotoShape) {
        if (item.file.value?.nameAndTime == file.nameAndTime) item.learn(shape)
        if (!shapes.learn(file, shape)) return
        // The RAW next to a JPEG may have no preview of its own to learn from.
        for (other in _state.value.items) {
            val otherFile = other.file.value ?: continue
            if (other !== item && other.shape.value == null && otherFile.shot == file.shot) {
                shapes.find(otherFile)?.let(other::learn)
            }
        }
        _layoutChanges.update { it + 1 }
    }

    /** The bytes as the camera sent them. */
    private suspend fun loadStored(item: CameraItem, rendition: Rendition, priority: RequestPriority): ByteArray {
        val cache = cacheFor(rendition)
        item.file.value?.let { known -> cache.get(known.key)?.let { return it } }
        if (rendition == Rendition.Thumbnail) return loadThumbnail(item, priority)
        while (true) {
            val file = loadInfo(item, priority)
            cache.get(file.key)?.let { return it }
            if (file.info.kind == MediaKind.Movie || file.key in withoutPreview) {
                throw CameraException.Unsupported("${file.info.fileName} has no preview")
            }
            val session = item.confirmedIn ?: continue
            try {
                return scheduler.request("$rendition:${item.id}", priority, boundTo = session) {
                    fetchPreview(it, item, file).also { jpeg -> cache.put(file.key, jpeg) }
                }
            } catch (_: GalleryLostException) {
                // The handle may mean another file now: confirm it again first.
            }
        }
    }

    /**
     * Fetches the thumbnail and the info together. The camera reads the info for every thumbnail
     * anyway, and asking for it first would cost another 140 ms before anything shows.
     */
    private suspend fun loadThumbnail(item: CameraItem, priority: RequestPriority): ByteArray =
        scheduler.request("Thumbnail:${item.id}", priority) { session ->
            suspend fun describe() =
                item.file.value?.takeIf { item.confirmedIn === session } ?: readInfo(item, session)
            try {
                val jpeg = session.gallery.thumbnail(item.handle)
                opened?.let { timing("gallery: first new thumbnail after ${it.elapsedNow().inWholeMilliseconds} ms") }
                opened = null
                thumbnails.put(describe().key, jpeg)
                jpeg
            } catch (e: CameraException.Unsupported) {
                item.learnThumbnailEdge(0)
                describe()
                throw e
            }
        }

    private suspend fun fetchPreview(session: GallerySession, item: CameraItem, file: CameraFile): ByteArray {
        try {
            return session.gallery.preview(item.handle)
        } catch (e: CameraException.Unsupported) {
            withoutPreview += file.key
            if (item.shape.value == null) log("No preview of ${file.info.fileName}: its orientation stays unknown")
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
            shapes.load()
            val known = snapshots.load(address).map { info ->
                val file = CameraFile(info)
                CameraItem(info.handle, file).also { item -> shapes.find(file)?.let(item::learn) }
            }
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
        shapes.load()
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
        launch {
            // Along the way, because reading a full card takes minutes and may not get to its end.
            confirmations.collect {
                delay(SNAPSHOT_INTERVAL)
                saveSnapshot()
            }
        }
        launch { _state.map { it.items }.distinctUntilChanged().collectLatest { index(it, session) } }

        scheduler.session.first { it !== session }
        coroutineContext.cancelChildren()
    }

    private suspend fun index(items: List<CameraItem>, session: GallerySession) {
        if (!trustKnown(items, session)) return
        for (item in items) {
            if (item.confirmedIn === session) continue
            scheduler.awaitQuiet()
            // The thumbnail comes with it at next to no extra cost.
            skippingUnreadable { load(item, Rendition.Thumbnail, RequestPriority.Index) }
        }
        _state.update { it.copy(indexed = true) }
        saveSnapshot()
        for (item in items) {
            val key = item.file.value?.key ?: continue
            if (!thumbnails.contains(key)) {
                scheduler.awaitQuiet()
                skippingUnreadable { load(item, Rendition.Thumbnail, RequestPriority.Index) }
            }
        }
        // Newest first and bounded: these are large, and only save time for photos looked at soon.
        items.asSequence()
            .filter { it.shape.value == null && it.file.value?.info?.kind != MediaKind.Movie }
            .take(MAX_PREFETCHED_PREVIEWS)
            .forEach {
                scheduler.awaitQuiet(QUIET_FOR_PREVIEWS)
                skippingUnreadable { load(it, Rendition.Preview, RequestPriority.PreviewPrefetch) }
            }
    }

    /**
     * Checks with a single request whether what an earlier session found out still holds. Handles
     * count from the oldest file, so the newest file known only still has the same handle if no
     * file before it was removed. Returns false after starting over with an unknown card.
     */
    private suspend fun trustKnown(items: List<CameraItem>, session: GallerySession): Boolean {
        val known = items.filter { it.file.value != null && it.confirmedIn !== session }
        val newest = known.firstOrNull() ?: return true
        val expected = newest.file.value?.nameAndTime
        val actual = try {
            scheduler.request("info:${newest.id}", RequestPriority.VisibleThumbnail, boundTo = session) {
                CameraFile(it.gallery.info(newest.handle))
            }
        } catch (e: CameraException) {
            log("Could not compare the card with last time: $e")
            null
        } catch (_: GalleryLostException) {
            return false // The session is over, and so is this.
        }
        if (actual?.nameAndTime == expected) {
            known.forEach { it.trust(session) }
            confirmations.update { it + 1 }
            return true
        }
        log("The card has changed since last time: starting over")
        _state.update { state ->
            state.copy(items = state.items.map { if (it.confirmedIn === session) it else CameraItem(it.handle) })
        }
        return false
    }

    private suspend fun saveSnapshot() {
        val camera = link.paired.value ?: return
        snapshots.save(camera.address, _state.value.items.mapNotNull { it.file.value?.info })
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
        const val DESCRIBED_IMAGES = 8
        const val MAX_PREFETCHED_PREVIEWS = 60
        val QUIET_FOR_PREVIEWS = 3.seconds
        val SNAPSHOT_INTERVAL = 10.seconds
        val FIRST_RETRY = 250.milliseconds
    }
}
