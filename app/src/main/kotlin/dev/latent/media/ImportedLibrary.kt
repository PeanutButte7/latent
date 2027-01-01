package dev.latent.media

import android.content.ContentResolver
import android.content.ContentUris
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import dev.latent.camera.MediaKind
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
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (kind == MediaKind.Movie) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            id,
        )
}

/**
 * Answers "did this app import this camera file, and is it still here?" for one state of the album and the ledger.
 *
 * @param imported see [ImportLedger.imported].
 */
class ImportedIndex(items: List<ImportedItem>, private val imported: Map<MediaKey, Long>) {
    private val byId = items.associateBy { it.id }
    private val byNameAndTime = buildMap {
        for ((key, id) in imported) byId[id]?.let { put(key.nameAndTime, it) }
    }

    /** The phone's copy, or null. */
    fun find(file: CameraFile): ImportedItem? {
        val copy = imported[file.key]?.let(byId::get)
            // The camera only knows a file's size once it has sent it, so the key may have changed since. Without a time
            // the name alone would be left, and the camera's numbers repeat.
            ?: if (file.info.capturedAtMillis == null) null else byNameAndTime[file.nameAndTime]
        // Ids are given out anew when the media database is rebuilt, so the name has to be right as well.
        return copy?.takeIf { originalName(it.fileName) == originalName(file.info.fileName) }
    }

    private companion object {
        val duplicateSuffix = Regex("""( \(\d+\))+(?=\.[^.]+$)""")

        /** A second DSCF0001.JPG is saved as "DSCF0001 (1).JPG", and a third as "DSCF0001 (1) (1).JPG". */
        fun originalName(name: String) = name.replace(duplicateSuffix, "").lowercase()
    }
}

/**
 * The app's own album, to recognise what is already imported. Follows changes made by other apps, such as deleting a
 * photo. MediaStore tells an app about the files it saved itself without any permission, and nothing here needs more.
 */
class ImportedLibrary(
    private val resolver: ContentResolver,
    private val ledger: ImportLedger,
    scope: CoroutineScope,
) {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    /** Held while [items] is replaced, so that an older reading never overwrites a newer one. */
    private val reading = Mutex()

    /** Null until first read. */
    private val items = MutableStateFlow<List<ImportedItem>?>(null)

    /** Null until both the album and the ledger are read. */
    val index: StateFlow<ImportedIndex?> = combine(items, ledger.imported) { items, imported ->
        if (items == null || imported == null) null else ImportedIndex(items, imported)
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
            while (true) {
                reading.withLock { items.value = query() ?: items.value.orEmpty() }
                changes.receive()
                delay(200.milliseconds) // Changes come in bursts.
                changes.tryReceive()
            }
        }
    }

    fun refresh() {
        changes.trySend(Unit)
    }

    /** Adds a photo that was just imported, without waiting for the system to report the change. */
    suspend fun add(id: Long) = reading.withLock {
        val known = items.value ?: return@withLock
        items.value = known.filter { it.id != id } + query(id).orEmpty()
    }

    /**
     * The whole album, or only the photo with [id]. Null if it cannot be read: MediaStore throws assorted
     * runtime exceptions while the storage is not there, as in the first moments after the phone starts.
     */
    private suspend fun query(id: Long? = null): List<ImportedItem>? = withContext(Dispatchers.IO) {
        try {
            read(id)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun read(id: Long?): List<ImportedItem> {
        val found = mutableListOf<ImportedItem>()
        resolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(
                FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MIME_TYPE, FileColumns.MEDIA_TYPE,
                FileColumns.SIZE, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.ORIENTATION,
            ),
            "${FileColumns.RELATIVE_PATH} = ? AND ${FileColumns.MEDIA_TYPE} IN " +
                "(${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})" +
                if (id == null) "" else " AND ${FileColumns._ID} = $id",
            arrayOf(ALBUM_PATH),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                val mimeType = cursor.getString(2).orEmpty()
                // What is missing reads as 0.
                val sideways = cursor.getInt(7) % 180 == 90
                val width = cursor.getInt(5).takeIf { it > 0 }
                val height = cursor.getInt(6).takeIf { it > 0 }
                found += ImportedItem(
                    id = cursor.getLong(0),
                    fileName = name,
                    mimeType = mimeType,
                    kind = when {
                        cursor.getInt(3) == FileColumns.MEDIA_TYPE_VIDEO -> MediaKind.Movie
                        name.endsWith(".raf", ignoreCase = true) -> MediaKind.Raw
                        mimeType == "image/heif" || mimeType == "image/heic" -> MediaKind.Heif
                        else -> MediaKind.Jpeg
                    },
                    sizeBytes = cursor.getLong(4),
                    widthPx = if (sideways) height else width,
                    heightPx = if (sideways) width else height,
                )
            }
        }
        return found
    }

    companion object {
        /** MediaStore stores relative paths with the trailing slash. */
        const val ALBUM_PATH = "DCIM/Latent/"
    }
}
