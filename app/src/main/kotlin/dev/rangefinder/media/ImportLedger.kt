package dev.rangefinder.media

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Remembers what this app imported, in a text file that only ever grows by a line per photo. */
class ImportLedger(private val file: File, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val writes = Mutex()
    private val _imported = MutableStateFlow<Map<MediaKey, Long>?>(null)

    /**
     * MediaStore id each file was saved under. Stays after the photo is deleted from the phone.
     * Null until [load] has run.
     */
    val imported: StateFlow<Map<MediaKey, Long>?> = _imported.asStateFlow()

    suspend fun load() = withContext(dispatcher) {
        val imported = HashMap<MediaKey, Long>()
        try {
            if (file.exists()) {
                file.forEachLine { line ->
                    // Earlier versions also wrote other kinds of lines, which mean nothing any more.
                    val parts = line.split('\t')
                    if (parts.size < 3 || parts[0] != IMPORTED) return@forEachLine
                    parts[2].toLongOrNull()?.let { imported[MediaKey(parts[1])] = it }
                }
            }
        } catch (_: IOException) {
            // Then photos imported before can be imported once more.
        }
        _imported.value = imported
    }

    suspend fun recordImported(key: MediaKey, mediaStoreId: Long) {
        _imported.filterNotNull().first()
        _imported.update { it!! + (key to mediaStoreId) }
        withContext(dispatcher) {
            writes.withLock {
                try {
                    file.appendText("$IMPORTED\t${key.value}\t$mediaStoreId\n")
                } catch (_: IOException) {
                    // Same as in load().
                }
            }
        }
    }

    private companion object {
        const val IMPORTED = "I"
    }
}
