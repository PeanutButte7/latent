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

data class ImportHistory(
    /** MediaStore id each file was saved under. Stays after the photo is deleted from the phone. */
    val imported: Map<MediaKey, Long> = emptyMap(),
    /** Files the camera will not send, so "Import new" stops offering them. */
    val refused: Set<MediaKey> = emptySet(),
)

/** Remembers what was imported, in a text file that only ever grows by a line per import. */
class ImportLedger(private val file: File, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val writes = Mutex()
    private val _history = MutableStateFlow<ImportHistory?>(null)

    /** Null until [load] has run. */
    val history: StateFlow<ImportHistory?> = _history.asStateFlow()

    suspend fun load() = withContext(dispatcher) {
        val imported = HashMap<MediaKey, Long>()
        val refused = HashSet<MediaKey>()
        try {
            if (file.exists()) {
                file.forEachLine { line ->
                    val parts = line.split('\t')
                    val key = parts.getOrNull(1)?.let(::MediaKey) ?: return@forEachLine
                    when (parts[0]) {
                        IMPORTED -> parts.getOrNull(2)?.toLongOrNull()?.let { imported[key] = it }
                        REFUSED -> refused += key
                    }
                }
            }
        } catch (_: IOException) {
            // Matching by name and size still finds what is on the phone.
        }
        _history.value = ImportHistory(imported, refused)
    }

    suspend fun recordImported(key: MediaKey, mediaStoreId: Long) {
        _history.filterNotNull().first()
        _history.update { it!!.copy(imported = it.imported + (key to mediaStoreId), refused = it.refused - key) }
        append("$IMPORTED\t${key.value}\t$mediaStoreId")
    }

    suspend fun recordRefused(key: MediaKey) {
        val known = _history.filterNotNull().first()
        if (key in known.refused) return
        _history.update { it!!.copy(refused = it.refused + key) }
        append("$REFUSED\t${key.value}")
    }

    private suspend fun append(line: String) = withContext(dispatcher) {
        writes.withLock {
            try {
                file.appendText(line + "\n")
            } catch (_: IOException) {
                // Same as in load().
            }
        }
    }

    private companion object {
        const val IMPORTED = "I"
        const val REFUSED = "R"
    }
}
