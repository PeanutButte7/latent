package dev.rangefinder.media

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraMode
import dev.rangefinder.camera.JpegHeader
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.isTurned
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One file on the card. The object stays the same while its [file] info arrives, so the list
 * does not change, and the grid does not recompose, each time one more file is described.
 */
/** @param total how many files the card holds. @param complete whether all of them have been checked. */
class CheckedFiles(val files: List<CameraItem> = emptyList(), val total: Int = 0, val complete: Boolean = false)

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

    private val _color = MutableStateFlow<Int?>(null)

    /** Average colour as 0xRRGGBB, to show until there is a picture. Null until a thumbnail was seen. */
    val color: StateFlow<Int?> = _color.asStateFlow()

    /** The session in which the camera itself confirmed [file]. */
    @Volatile
    internal var confirmedIn: GallerySession? = null
        private set

    internal fun confirm(file: CameraFile, shape: PhotoShape?, color: Int?, session: GallerySession) {
        // First, so that the image of a new file is never turned like that of the old one.
        _shape.value = shape
        _color.value = color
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

    internal fun learnColor(rgb: Int) {
        _color.value = rgb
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
    /** True once [items] holds what was remembered from earlier. Until then an empty list means nothing. */
    val restored: Boolean = false,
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
    /** Of a JPEG, as 0xRRGGBB. */
    private val averageColor: suspend (jpeg: ByteArray) -> Int? = { null },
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

    /**
     * The files confirmed so far in the current session, newest first. Reading a full card takes minutes, and
     * the newest files, which are the ones not imported yet, are read first: there is no need to wait.
     */
    val checkedFiles: Flow<CheckedFiles> =
        combine(_state, confirmations, scheduler.session) { state, _, session ->
            if (session == null) CheckedFiles()
            else CheckedFiles(state.items.filter { it.confirmedIn === session }, state.items.size, state.indexed)
        }

    private val _layoutChanges = MutableStateFlow(0)

    /** Changes whenever the aspect ratio of any item may have. */
    val layoutChanges: StateFlow<Int> = _layoutChanges.asStateFlow()

    /** Of each rendition, the first few images, which the log describes. */
    private val described = Rendition.entries.associateWith { ConcurrentHashMap.newKeySet<MediaKey>() }

    /** Seen a thumbnail that says it is turned. Then one that says it is not can be believed. */
    @Volatile
    private var thumbnailsMarkTurned = false

    @Volatile
    private var infoOrientation = InfoOrientation.Unproven

    /** Photos whose preview was fetched, or could not be, to prove [infoOrientation]. */
    private val witnesses: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** When the gallery was asked for, until its first thumbnail has come. */
    @Volatile
    private var opened: TimeMark? = null

    private val screens = MutableStateFlow(0)

    private val _remoteOpen = MutableStateFlow(false)

    /** Whether Remote is the screen in front, which has the camera to itself. */
    val remoteOpen: StateFlow<Boolean> = _remoteOpen.asStateFlow()

    /** Imports wait for the camera, also when no library screen does. */
    private val importsWaiting = MutableStateFlow(false)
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
     * Call as soon as it is certain that Remote is or is no longer the screen in front. While it is, the
     * library leaves the camera alone: a download ends after the piece under way, and carries on from
     * there afterwards. Imports do not wait for a library screen to have arrived.
     */
    fun setRemoteOpen(open: Boolean) {
        _remoteOpen.value = open
        if (open) scheduler.release()
    }

    internal fun setImportsWaiting(waiting: Boolean) {
        importsWaiting.value = waiting
    }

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
        item.confirm(file, shapes.find(file), shapes.findColor(file), session)
        if (item.shape.value == null) learnFromInfo(item, file)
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

    /** The same if it is on the phone already, otherwise null: never bothers the camera, and never waits for it. */
    suspend fun loadIfCached(item: CameraItem, rendition: Rendition): ByteArray? {
        val file = item.file.value ?: return null
        return cacheFor(rendition).get(file.key)?.let { upright(it, item.shape.value) }
    }

    /**
     * The first step for a cell on screen. Afterwards the item's file and [CameraItem.thumbnailEdge]
     * are known, and its [CameraItem.shape] if the thumbnail tells.
     */
    suspend fun prepareThumbnail(item: CameraItem, priority: RequestPriority) {
        if (item.file.value != null && item.thumbnailEdge.value != null) return
        load(item, Rendition.Thumbnail, priority)
    }

    /**
     * Finds out which way up the photo belongs, at the cost of a preview if nothing cheaper told by the
     * time the camera gets to it. Does nothing if that is known.
     */
    suspend fun learnOrientation(item: CameraItem, priority: RequestPriority) {
        // One preview of a photo said to be turned may settle it for all the others.
        findWitness()?.let { witness ->
            try {
                fetchOrientation(witness, priority)
            } catch (_: CameraException) {
                // Then not this one.
            }
            witnesses += witness.id
        }
        fetchOrientation(item, priority)
    }

    private fun findWitness(): CameraItem? =
        if (infoOrientation != InfoOrientation.Unproven) null
        else _state.value.items.find { item ->
            item.shape.value == null && item.id !in witnesses &&
                isTurned(item.file.value?.info?.orientation ?: 1) && item.confirmedIn === scheduler.session.value
        }

    private suspend fun fetchOrientation(item: CameraItem, priority: RequestPriority) {
        if (item.shape.value != null) return
        val file = item.file.value
        if (file != null && previews.contains(file.key)) {
            load(item, Rendition.Preview, priority)
            return
        }
        scheduler.request("Orientation:${item.id}", priority) { session ->
            if (item.shape.value != null) return@request
            val confirmed = item.file.value?.takeIf { item.confirmedIn === session } ?: readInfo(item, session)
            if (item.shape.value != null || confirmed.info.kind == MediaKind.Movie) return@request
            if (confirmed.key in withoutPreview) throw CameraException.Unsupported("${confirmed.info.fileName} has no preview")
            val jpeg = previews.get(confirmed.key)
                ?: fetchPreview(session, item, confirmed).also { previews.put(confirmed.key, it) }
            learnShape(item, confirmed, Rendition.Preview, jpeg)
        }
    }

    /**
     * Fetches what is missing of [items], which scrolling on would show next, while nothing on screen
     * needs the camera: all thumbnails, then previews of those that [wantsPreview] once its thumbnail
     * was seen.
     */
    suspend fun loadAhead(items: List<CameraItem>, wantsPreview: (CameraItem) -> Boolean) {
        for (item in items) {
            if (item.thumbnailEdge.value != null) continue
            val key = item.file.value?.key
            if (key == null || !thumbnails.contains(key)) scheduler.awaitQuiet()
            skippingUnreadable { load(item, Rendition.Thumbnail, RequestPriority.Ahead) }
        }
        for (item in items) {
            val file = item.file.value ?: continue
            if (file.info.kind == MediaKind.Movie || file.key in withoutPreview || !wantsPreview(item)) continue
            if (!previews.contains(file.key)) scheduler.awaitQuiet(QUIET_FOR_PREVIEWS)
            skippingUnreadable {
                learnOrientation(item, RequestPriority.Ahead)
                if (wantsPreview(item) && !previews.contains(file.key)) load(item, Rendition.Preview, RequestPriority.Ahead)
            }
        }
    }

    /** Gets the preview of a photo ready that the viewer will probably show soon. */
    suspend fun loadNext(item: CameraItem) = skippingUnreadable {
        // Cheap if it is there, and waits for its turn behind the photo that is open.
        val known = item.file.value
        if (known == null || !previews.contains(known.key)) load(item, Rendition.Preview, RequestPriority.Nearby)
    }

    /** Originals tell which way up a photo belongs, too. [start] is the beginning of the file. */
    suspend fun learnFromOriginal(item: CameraItem, file: CameraFile, start: ByteArray) {
        val header = readJpegHeader(start)?.takeIf { it.orientation != null } ?: return
        compareInfo(file, header)
        learn(item, file, shapeOf(header, file.info))
    }

    private suspend fun learnShape(item: CameraItem, file: CameraFile, rendition: Rendition, jpeg: ByteArray) {
        val header = readJpegHeader(jpeg)
        if (rendition == Rendition.Thumbnail) {
            item.learnThumbnailEdge(maxOf(header?.width ?: 0, header?.height ?: 0))
            if (item.color.value == null) {
                averageColor(jpeg)?.let {
                    item.learnColor(it)
                    shapes.learnColor(file, it)
                }
            }
        }
        if (header == null || file.info.kind == MediaKind.Movie) return
        if (rendition == Rendition.Thumbnail && (header.orientation ?: 1) != 1) thumbnailsMarkTurned = true
        val described = described.getValue(rendition)
        if (described.size < DESCRIBED_IMAGES && described.add(file.key)) {
            log(
                "$rendition of ${file.info.fileName}: ${header.width}x${header.height}, ${jpeg.size} bytes, " +
                    "EXIF orientation ${header.orientation ?: "missing"}; the camera reports ${file.info.widthPx}x${file.info.heightPx}, " +
                    "orientation ${file.info.orientation ?: "missing"}",
            )
        }
        // A thumbnail that says it is upright may just not know better.
        if (rendition == Rendition.Preview || isTurned(header.orientation ?: 1)) compareInfo(file, header)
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

    private suspend fun learnFromInfo(item: CameraItem, file: CameraFile) {
        if (infoOrientation == InfoOrientation.Proven) shapeFromInfo(file.info)?.let { learn(item, file, it) }
    }

    private fun CameraItem.confirmsInfo(): Boolean {
        val claimed = file.value?.info?.orientation ?: return false
        return isTurned(claimed) && shape.value?.orientation == claimed
    }

    private suspend fun compareInfo(file: CameraFile, header: JpegHeader) {
        val before = infoOrientation
        val now = before.compared(file.info, header)
        if (now == before) return
        infoOrientation = now
        log(
            "Orientation in the file info is ${now.name.lowercase()}: ${file.info.fileName} is said to have " +
                "${file.info.orientation}, its image has ${header.orientation ?: "none"}",
        )
        if (now != InfoOrientation.Proven) return
        for (item in _state.value.items) if (item.shape.value == null) item.file.value?.let { learnFromInfo(item, it) }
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
                    cache.get(file.key) ?: fetchPreview(it, item, file).also { jpeg ->
                        cache.put(file.key, jpeg)
                        // Now, so that the next request knows whether it is still needed.
                        learnShape(item, file, rendition, jpeg)
                    }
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

    /** Whether [find] would return at once. */
    internal fun isConfirmed(key: MediaKey, session: GallerySession): Boolean =
        _state.value.items.any { it.confirmedIn === session && it.file.value?.key == key }

    private fun cacheFor(rendition: Rendition) =
        if (rendition == Rendition.Thumbnail) thumbnails else previews

    private fun setPhase(phase: LibraryPhase) = _state.update { it.copy(phase = phase) }

    private suspend fun followPairing() {
        link.paired.map { it?.address }.distinctUntilChanged().collectLatest { address ->
            _state.update { it.copy(items = emptyList(), indexed = false, restored = address == null) }
            if (address == null) return@collectLatest
            val started = TimeSource.Monotonic.markNow()
            // Side by side: the grid waits for both.
            val infos = coroutineScope {
                launch { shapes.load() }
                snapshots.load(address)
            }
            val known = infos.map { info ->
                val file = CameraFile(info)
                CameraItem(info.handle, file).also { item ->
                    shapes.find(file)?.let(item::learn)
                    shapes.findColor(file)?.let(item::learnColor)
                }
            }
            // Proven in an earlier session, so new photos need no preview for it either. Shapes are only
            // taken from the file info after that, so they cannot have confirmed themselves.
            if (infoOrientation == InfoOrientation.Unproven && known.any { it.confirmsInfo() }) {
                infoOrientation = InfoOrientation.Proven
            }
            // Never overwrite a list that came from the camera in the meantime.
            _state.update {
                val current = it.phase == LibraryPhase.Live || it.items.isNotEmpty()
                it.copy(items = if (current) it.items else known, restored = true)
            }
            timing("library: ${known.size} photos from last time after ${started.elapsedNow().inWholeMilliseconds} ms")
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
            // The link reports the drop next, which ends this function.
            if (camera.mode.value == CameraMode.Closed) {
                setPhase(LibraryPhase.Offline)
                awaitCancellation()
            }
            combine(remoteOpen, screens, importsWaiting) { remote, screens, imports ->
                val inRemote = remote || (screens == 0 && camera.mode.value == CameraMode.Remote)
                setPhase(if (inRemote) LibraryPhase.RemoteInUse else LibraryPhase.Opening)
                !remote && (screens > 0 || imports)
            }.first { it }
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
        // Remote came in front meanwhile, and waits for the camera.
        if (remoteOpen.value) return@coroutineScope coroutineContext.cancelChildren()

        scheduler.attach(session)
        if (remoteOpen.value) scheduler.release()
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
                skippingUnreadable { learnOrientation(it, RequestPriority.PreviewPrefetch) }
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
