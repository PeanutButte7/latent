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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

/** One photo or movie in the app's album. */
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
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (kind == MediaKind.Movie) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            id,
        )
}

/** Answers "is this camera file on the phone?" for one state of the album and the ledger. */
class ImportedIndex(items: List<ImportedItem>, private val history: ImportHistory) {
    private val byId = items.associateBy { it.id }
    private val byNameAndSize = items.associateBy { originalName(it.fileName) to it.sizeBytes }

    /**
     * The phone's copy, or null. Falls back to name and exact size, which also recognises files
     * the ledger does not know, such as after clearing the app's data.
     */
    fun find(file: CameraFile): ImportedItem? {
        val name = originalName(file.info.fileName)
        return history.imported[file.key]?.let { byId[it] }?.takeIf { originalName(it.fileName) == name }
            ?: file.info.sizeBytes?.let { byNameAndSize[name to it] }
    }

    /** Never imported and worth trying. A photo deleted from the phone does not come back as new. */
    fun isNew(file: CameraFile): Boolean =
        file.info.kind != MediaKind.Other &&
            file.key !in history.imported && file.key !in history.refused && find(file) == null

    companion object {
        /** MediaStore saves a second DSCF0001.JPG as "DSCF0001 (1).JPG". */
        internal fun originalName(name: String) = name.replace(DUPLICATE_SUFFIX, "").lowercase()

        private val DUPLICATE_SUFFIX = Regex(""" \(\d+\)(?=\.[^.]+$)""")
    }
}

/** The app's own album in MediaStore. Follows changes made by other apps. */
class ImportedLibrary(
    private val resolver: ContentResolver,
    private val ledger: ImportLedger,
    scope: CoroutineScope,
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    /** Held while [items] is replaced, so that an older reading never overwrites a newer one. */
    private val reading = Mutex()
    private val _items = MutableStateFlow<List<ImportedItem>?>(null)

    /** Newest first; null until first read. */
    val items: StateFlow<List<ImportedItem>?> = _items.asStateFlow()

    /** Null until both the album and the ledger are read, when nothing can be called new yet. */
    val index: StateFlow<ImportedIndex?> = combine(_items, ledger.history) { items, history ->
        if (items == null || history == null) null else ImportedIndex(items, history)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Sizes read from the files themselves, for those the system has none for, such as RAW. */
    private val measured = HashMap<Long, Pair<Int, Int>>()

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
            while (true) {
                reading.withLock { _items.value = query() }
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
    suspend fun add(id: Long) = reading.withLock {
        val known = _items.value ?: return@withLock
        _items.value = (known.filter { it.id != id } + query(id)).sortedWith(NEWEST_FIRST)
    }

    /** The whole album, or only the photo with [id]. */
    private suspend fun query(id: Long? = null): List<ImportedItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<ImportedItem>()
        resolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(
                FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MIME_TYPE, FileColumns.MEDIA_TYPE,
                FileColumns.SIZE, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.ORIENTATION,
                FileColumns.DATE_TAKEN,
            ),
            "${FileColumns.RELATIVE_PATH} = ? AND ${FileColumns.MEDIA_TYPE} IN " +
                "(${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})" +
                if (id == null) "" else " AND ${FileColumns._ID} = $id",
            arrayOf(ALBUM_PATH),
            "${FileColumns.DATE_TAKEN} DESC, ${FileColumns.DISPLAY_NAME} DESC",
        )?.use { cursor ->
            fun long(column: Int) = if (cursor.isNull(column)) null else cursor.getLong(column)
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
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
                )
            }
        }
        items.map { item ->
            if (item.widthPx != null && item.heightPx != null || item.kind == MediaKind.Movie) return@map item
            val size = measured[item.id] ?: measure(item.uri)?.also { measured[item.id] = it }
            if (size == null) item else item.copy(widthPx = size.first, heightPx = size.second)
        }
    }

    /** As displayed. */
    private fun measure(uri: Uri): Pair<Int, Int>? = try {
        resolver.openInputStream(uri)?.use(::ExifInterface)?.let { exif ->
            val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
            when {
                width <= 0 || height <= 0 -> null
                exif.rotationDegrees % 180 == 90 -> height to width
                else -> width to height
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    companion object {
        /** MediaStore stores relative paths with the trailing slash. */
        const val ALBUM_PATH = "DCIM/Rangefinder/"

        /** The order of the query. */
        private val NEWEST_FIRST =
            compareByDescending<ImportedItem> { it.takenAtMillis ?: Long.MIN_VALUE }.thenByDescending { it.fileName }
    }
}
