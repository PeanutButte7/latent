package dev.rangefinder.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/** Where imported originals are written. */
interface ImportStore {
    /** Removes files that an earlier process started and never finished. */
    suspend fun removeLeftovers()

    /** Creates a file that stays invisible to other apps until published. Throws [IOException]. */
    suspend fun create(info: MediaInfo): PendingImport
}

interface PendingImport {
    /** Throws [IOException]. */
    suspend fun open(): OutputStream

    /** Makes the file visible and returns its MediaStore id. Throws [IOException]. */
    suspend fun publish(): Long

    /** Deletes the file. Does nothing the second time. */
    suspend fun discard()
}

class MediaStoreImportStore(private val resolver: ContentResolver) : ImportStore {
    override suspend fun removeLeftovers() = mediaStoreCall {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(ImportedLibrary.ALBUM_PATH))
        }
        val ids = mutableListOf<Long>()
        resolver.query(files, arrayOf(MediaStore.MediaColumns._ID), pending, null)?.use {
            while (it.moveToNext()) ids += it.getLong(0)
        }
        ids.forEach { resolver.delete(ContentUris.withAppendedId(files, it), null, null) }
    }

    override suspend fun create(info: MediaInfo): PendingImport {
        val collection =
            if (info.kind == MediaKind.Movie) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, info.fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, info.mimeType())
            put(MediaStore.MediaColumns.RELATIVE_PATH, ImportedLibrary.ALBUM_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            info.capturedAtMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        }
        val uri = mediaStoreCall { resolver.insert(collection, values) }
            ?: throw IOException("MediaStore did not accept ${info.fileName}")
        return Pending(uri, info)
    }

    private inner class Pending(private val uri: Uri, private val info: MediaInfo) : PendingImport {
        private var settled = false

        override suspend fun open(): OutputStream =
            mediaStoreCall { resolver.openOutputStream(uri, "w") } ?: throw IOException("Cannot write to $uri")

        override suspend fun publish(): Long {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                info.capturedAtMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
            }
            if (mediaStoreCall { resolver.update(uri, values, null, null) } == 0) {
                throw IOException("$uri is gone")
            }
            settled = true
            return ContentUris.parseId(uri)
        }

        override suspend fun discard() {
            if (settled) return
            settled = true
            try {
                mediaStoreCall { resolver.delete(uri, null, null) }
            } catch (_: IOException) {
                // removeLeftovers() gets it next time.
            }
        }
    }

    /**
     * Not cancellable, or a row inserted just as the caller is cancelled would be left behind.
     * MediaStore reports a full or missing volume with assorted runtime exceptions.
     */
    private suspend fun <T> mediaStoreCall(block: () -> T): T = withContext(NonCancellable + Dispatchers.IO) {
        try {
            block()
        } catch (e: RuntimeException) {
            throw IOException("MediaStore call failed", e)
        }
    }
}

internal fun MediaInfo.mimeType(): String = when (kind) {
    MediaKind.Jpeg -> "image/jpeg"
    MediaKind.Raw -> "image/x-fuji-raf"
    MediaKind.Heif -> "image/heif"
    MediaKind.Movie -> if (fileName.endsWith(".mp4", ignoreCase = true)) "video/mp4" else "video/quicktime"
    MediaKind.Other -> "application/octet-stream"
}
