package dev.rangefinder.media

import coil3.disk.DiskCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path.Companion.toOkioPath
import java.io.File

/** Thumbnails or previews already fetched from the camera. */
interface RenditionCache {
    suspend fun get(key: MediaKey): ByteArray?
    suspend fun contains(key: MediaKey): Boolean
    suspend fun put(key: MediaKey, jpeg: ByteArray)
}

/** Least recently used files go first once [maxBytes] is reached. A broken disk is only a miss. */
class DiskRenditionCache(
    directory: File,
    maxBytes: Long,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RenditionCache {
    private val cache by lazy {
        DiskCache.Builder().directory(directory.toOkioPath()).maxSizeBytes(maxBytes).build()
    }

    override suspend fun get(key: MediaKey): ByteArray? = withContext(dispatcher) {
        try {
            cache.openSnapshot(key.value)?.use { snapshot ->
                cache.fileSystem.read(snapshot.data) { readByteArray() }
            }
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun contains(key: MediaKey): Boolean = withContext(dispatcher) {
        try {
            cache.openSnapshot(key.value)?.use { true } ?: false
        } catch (_: IOException) {
            false
        }
    }

    override suspend fun put(key: MediaKey, jpeg: ByteArray): Unit = withContext(dispatcher) {
        val editor = try {
            cache.openEditor(key.value)
        } catch (_: IOException) {
            null
        } ?: return@withContext
        try {
            cache.fileSystem.write(editor.metadata) {}
            cache.fileSystem.write(editor.data) { write(jpeg) }
            editor.commit()
        } catch (_: IOException) {
            editor.abort()
        }
    }
}
