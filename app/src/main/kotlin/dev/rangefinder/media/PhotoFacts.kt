package dev.rangefinder.media

import dev.rangefinder.camera.MediaKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** What a photo says about itself. Null is what it does not say. */
data class PhotoFacts(
    /** The camera's own clock. */
    val taken: LocalDateTime? = null,
    /** As displayed. */
    val widthPx: Int? = null,
    val heightPx: Int? = null,
)

/**
 * What had to be read from the files because MediaStore does not know it. That is no exception: Android has no
 * DATE_TAKEN for a photo without a time zone or a location that was copied more than a day after it was taken, and no
 * size for some RAW files. Opening a file takes milliseconds, so each is only read once, ever.
 */
internal class PhotoFactsCache(private val file: File, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val known = ConcurrentHashMap<String, PhotoFacts>()
    private val writes = Mutex()

    suspend fun load() = withContext(dispatcher) {
        try {
            if (file.exists()) file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size != 4) return@forEachLine
                known[parts[0]] = PhotoFacts(
                    parts[1].toLongOrNull()?.let { LocalDateTime.ofEpochSecond(it, 0, ZoneOffset.UTC) },
                    parts[2].toIntOrNull(), parts[3].toIntOrNull(),
                )
            }
        } catch (_: IOException) {
            // They are read from the photos again.
        }
    }

    fun isMissing(item: ImportedItem) = item.isIncomplete && !known.containsKey(item.version)

    fun complete(item: ImportedItem, zone: ZoneId = ZoneId.systemDefault()): ImportedItem {
        val facts = (if (item.isIncomplete) known[item.version] else null) ?: return item
        val sized = item.widthPx != null && item.heightPx != null
        return item.copy(
            takenAtMillis = item.takenAtMillis ?: facts.taken?.atZone(zone)?.toInstant()?.toEpochMilli(),
            widthPx = if (sized) item.widthPx else facts.widthPx,
            heightPx = if (sized) item.heightPx else facts.heightPx,
        )
    }

    /** With null, for a photo that could not be opened, only until the app is started again. */
    suspend fun learn(facts: Map<ImportedItem, PhotoFacts?>) {
        for ((item, fact) in facts) known[item.version] = fact ?: PhotoFacts()
        val lines = facts.entries.mapNotNull { (item, fact) ->
            fact?.run { "${item.version}\t${taken?.toEpochSecond(ZoneOffset.UTC) ?: "-"}\t${widthPx ?: "-"}\t${heightPx ?: "-"}\n" }
        }
        if (lines.isEmpty()) return
        withContext(dispatcher) {
            writes.withLock {
                try {
                    file.appendText(lines.joinToString(""))
                } catch (_: IOException) {
                    // Same as in load().
                }
            }
        }
    }

    private val ImportedItem.isIncomplete
        get() = kind != MediaKind.Movie && (takenAtMillis == null || widthPx == null || heightPx == null)

    private val ImportedItem.version get() = "$id|$sizeBytes|$modifiedAtSeconds"
}

internal fun parseExifDate(text: String?): LocalDateTime? = try {
    text?.let { LocalDateTime.parse(it.trim(), exifDate) }
} catch (_: DateTimeException) {
    null
}

private val exifDate = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
