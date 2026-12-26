package dev.rangefinder.media

import android.content.ContentResolver
import android.content.ContentUris
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import androidx.exifinterface.media.ExifInterface
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** One photo or movie on the phone that is, or may be, from the camera. */
data class ImportedItem(
    /** MediaStore id. */
    val id: Long,
    val fileName: String,
    val mimeType: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    /** As displayed, that is after applying the orientation. */
    val widthPx: Int?,
    val heightPx: Int?,
    val takenAtMillis: Long?,
    /** Where it lives, with a trailing slash. */
    val folder: String = ImportedLibrary.ALBUM_PATH,
    val modifiedAtSeconds: Long = 0,
) {
    /** In this app's album. Otherwise another app brought it here, and it is not this app's to change or delete. */
    val isOurs get() = folder == ImportedLibrary.ALBUM_PATH

    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (kind == MediaKind.Movie) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            id,
        )
}

/**
 * The camera's photos on the phone, whichever app brought them. Follows changes made by other apps.
 *
 * Without the permission to read all photos MediaStore only tells of those this app saved itself, and with
 * access to selected photos also of those. Nothing here depends on which it is.
 */
class ImportedLibrary(
    private val resolver: ContentResolver,
    private val ledger: ImportLedger,
    factsFile: File,
    scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    /** Held while [photos] is replaced, so that an older reading never overwrites a newer one. */
    private val reading = Mutex()

    /** Everything whose name could be a camera's. */
    private val photos = MutableStateFlow<List<ImportedItem>?>(null)

    /** The same, made searchable. */
    private val phone = MutableStateFlow<PhoneIndex?>(null)

    private val facts = PhotoFactsCache(factsFile)

    /** Those from the camera, see [fromCamera]. Newest first; null until first read. */
    val items: StateFlow<List<ImportedItem>?> = combine(photos, ledger.history) { photos, history ->
        if (photos == null || history == null) null else fromCamera(photos, history)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Null until both the phone's photos and the ledger are read, when nothing can be called new yet. */
    val index: StateFlow<ImportedIndex?> = combine(phone, ledger.history) { phone, history ->
        if (phone == null || history == null) null else ImportedIndex(phone, history)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    init {
        scope.launch {
            // Lives as long as the process, like this object. Before the first query, so that no change
            // is missed, but not on the main thread, which is busy with the first frame.
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
            ledger.load()
            facts.load()
            while (true) {
                read()
                changes.receive()
                delay(200.milliseconds) // Changes come in bursts.
                changes.tryReceive()
            }
        }
    }

    fun refresh() {
        changes.trySend(Unit)
    }

    /** Lists a photo that was just imported, without waiting for the system to report the change. */
    suspend fun add(id: Long) {
        val added = query(id)
        learn(added.filter(facts::isMissing))
        reading.withLock { photos.value?.let { known -> publish(known.filter { it.id != id } + added) } }
    }

    private suspend fun read() {
        val begun = TimeSource.Monotonic.markNow()
        val before = phone.value
        var queried = Duration.ZERO
        val unknown = reading.withLock {
            val found = query()
            queried = begun.elapsedNow()
            publish(found)
            found.filter(facts::isMissing)
        }
        if (unknown.isNotEmpty()) {
            // Can take seconds the first time. Not under the lock, for which a finished import would have to wait.
            learn(unknown)
            reading.withLock { publish(photos.value.orEmpty()) }
        }
        val now = phone.value ?: return
        if (now === before) return
        val elsewhere = now.items.filter { !it.isOurs }
        val folders = elsewhere.groupingBy { it.folder }.eachCount().entries.sortedByDescending { it.value }.take(3)
        log(
            "Indexed ${now.items.size} phone photos named like a camera's in ${begun.elapsedNow().inWholeMilliseconds} ms: " +
                "query ${queried.inWholeMilliseconds} ms, ${unknown.size} opened for their date or size. " +
                "${elsewhere.size} outside our album, ${elsewhere.count { CameraFileNames.isDefault(it.fileName) }} of them DSCF or _DSF" +
                folders.joinToString("") { ", ${it.value} in ${it.key}" },
        )
    }

    /** Only while holding [reading]. */
    private fun publish(found: List<ImportedItem>) {
        val sorted = found.map { facts.complete(it) }.sortedWith(NEWEST_FIRST)
        photos.value = sorted
        val unread = sorted.filter(facts::isMissing).mapTo(HashSet()) { it.id }
        if (sorted != phone.value?.items || unread != phone.value?.unread) phone.value = PhoneIndex(sorted, unread)
    }

    private suspend fun learn(items: List<ImportedItem>) {
        if (items.isNotEmpty()) facts.learn(withContext(Dispatchers.IO) { items.associateWith { readFacts(it.uri) } })
    }

    /** All photos that could be a camera's, or only the one with [id]. */
    private suspend fun query(id: Long? = null): List<ImportedItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<ImportedItem>()
        resolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(
                FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MIME_TYPE, FileColumns.MEDIA_TYPE,
                FileColumns.SIZE, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.ORIENTATION,
                FileColumns.DATE_TAKEN, FileColumns.RELATIVE_PATH, FileColumns.DATE_MODIFIED,
            ),
            // Leaves out most of a phone's own photos and screenshots before they cost anything.
            "(${FileColumns.RELATIVE_PATH} = ?" +
                CameraFileNames.sqlPatterns.joinToString("") { " OR ${FileColumns.DISPLAY_NAME} LIKE ?" } +
                ") AND ${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})" +
                if (id == null) "" else " AND ${FileColumns._ID} = $id",
            arrayOf(ALBUM_PATH, *CameraFileNames.sqlPatterns.toTypedArray()),
            null,
        )?.use { cursor ->
            fun long(column: Int) = if (cursor.isNull(column)) null else cursor.getLong(column)
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                val folder = cursor.getString(9).orEmpty()
                if (folder != ALBUM_PATH && !CameraFileNames.isPossible(name)) continue
                val mimeType = cursor.getString(2).orEmpty()
                val sideways = (long(7) ?: 0L) % 180L == 90L
                val width = long(5)?.toInt()?.takeIf { it > 0 }
                val height = long(6)?.toInt()?.takeIf { it > 0 }
                items += ImportedItem(
                    id = cursor.getLong(0),
                    fileName = name,
                    mimeType = mimeType,
                    kind = when {
                        cursor.getInt(3) == FileColumns.MEDIA_TYPE_VIDEO -> MediaKind.Movie
                        name.endsWith(".raf", ignoreCase = true) -> MediaKind.Raw
                        mimeType == "image/heif" || mimeType == "image/heic" -> MediaKind.Heif
                        else -> MediaKind.Jpeg
                    },
                    sizeBytes = long(4) ?: 0,
                    widthPx = if (sideways) height else width,
                    heightPx = if (sideways) width else height,
                    takenAtMillis = long(8),
                    folder = folder,
                    modifiedAtSeconds = long(10) ?: 0,
                )
            }
        }
        items
    }

    /** Null if the file cannot be read. */
    private fun readFacts(uri: Uri): PhotoFacts? = try {
        resolver.openInputStream(uri)?.use(::ExifInterface)?.let { exif ->
            val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 }
            val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 }
            val sideways = exif.rotationDegrees % 180 == 90
            PhotoFacts(
                taken = parseExifDate(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)),
                widthPx = if (sideways) height else width,
                heightPx = if (sideways) width else height,
            )
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // Files of other apps can be anything, or be taken away at any moment.
        null
    }

    companion object {
        /** MediaStore stores relative paths with the trailing slash. */
        const val ALBUM_PATH = "DCIM/Rangefinder/"

        private val NEWEST_FIRST =
            compareByDescending<ImportedItem> { it.takenAtMillis ?: Long.MIN_VALUE }.thenByDescending { it.fileName }
    }
}
