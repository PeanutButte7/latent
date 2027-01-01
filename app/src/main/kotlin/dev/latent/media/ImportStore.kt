package dev.latent.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import dev.latent.camera.MediaInfo
import dev.latent.camera.MediaKind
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
    /** Opens the file for writing after its first [from] bytes. Throws [IOException], also if there are fewer. */
    suspend fun open(from: Long): OutputStream

    /**
     * Makes the file visible and returns its MediaStore id. Throws [IOException], also if it does not
     * have [size] bytes.
     */
    suspend fun publish(size: Long): Long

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

        override suspend fun open(from: Long): OutputStream = mediaStoreCall {
            val file = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot write to $uri")
            try {
                if (file.statSize < from) throw IOException("$uri has ${file.statSize} bytes instead of $from")
                Os.ftruncate(file.fileDescriptor, from)
                Os.lseek(file.fileDescriptor, from, OsConstants.SEEK_SET)
            } catch (e: Exception) {
                file.close()
                throw if (e is ErrnoException) IOException("Cannot write to $uri", e) else e
            }
            ParcelFileDescriptor.AutoCloseOutputStream(file)
        }

        override suspend fun publish(size: Long): Long {
            val written = mediaStoreCall { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }
            if (written != size) throw IOException("$uri has $written bytes instead of $size")
            mediaStoreCall { show() }
            settled = true
            return ContentUris.parseId(uri)
        }

        /**
         * In DCIM, MediaStore counts on from a camera's file name that is taken, for example by a file from before
         * the app was reinstalled: a second DSCF0001.JPG would become DSCF0002.JPG, the name of another photo, and
         * a second DSCF9999.JPG would fail. So that one is called "DSCF0001 (1).JPG" here, which MediaStore then
         * goes on making unique in the same way.
         */
        private fun show() {
            val stem = info.fileName.substringBeforeLast('.')
            val taken = try {
                show(info.fileName)
                savedName()?.startsWith(stem, ignoreCase = true) == false
            } catch (_: IllegalStateException) {
                true
            }
            if (taken) show("$stem (1)${info.fileName.removePrefix(stem)}")
        }

        private fun show(name: String) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                info.capturedAtMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
            }
            if (resolver.update(uri, values, null, null) == 0) throw IOException("$uri is gone")
        }

        private fun savedName(): String? =
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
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
    // MediaStore appends another extension to a name that does not fit the type.
    MediaKind.Movie -> when (fileName.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"
        "avi" -> "video/avi"
        else -> "video/quicktime"
    }
    MediaKind.Other -> "application/octet-stream"
}
