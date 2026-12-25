package dev.rangefinder.media

import android.content.res.Resources
import dev.rangefinder.R

/** Which file of the batch is being worked on, counting from 1. */
val ImportQueue.position: Int get() = (finished + 1).coerceAtMost(total)

/** How much of the whole batch is done, 0 to 1. */
fun ImportQueue.fraction(current: ImportProgress?): Float {
    if (total == 0) return 0f
    // More than one file can be partly there: a more urgent one may have come in between.
    val parts = entries.filter { it.status.isActive }.sumOf { entry ->
        maxOf(entry.received, current?.takeIf { it.key == entry.key }?.fraction ?: 0f).toDouble()
    }
    return ((finished + parts) / total).toFloat().coerceIn(0f, 1f)
}

/** How the batch went, in words. Used by the notification and the status row. */
fun ImportQueue.resultLines(resources: Resources): List<String> = buildList {
    fun line(plural: Int, count: Int) {
        if (count > 0) add(resources.getQuantityString(plural, count, count))
    }
    line(R.plurals.library_import_done, count(ImportStatus.Done))
    line(R.plurals.library_import_refused, count(ImportStatus.Refused))
    val failed = entries.filter { it.status == ImportStatus.Failed }
    line(R.plurals.library_import_failed, failed.count { it.failure == ImportFailure.Camera })
    line(R.plurals.library_import_failed_storage, failed.count { it.failure == ImportFailure.Storage })
    line(R.plurals.library_import_missing, failed.count { it.failure == ImportFailure.Missing })
}
