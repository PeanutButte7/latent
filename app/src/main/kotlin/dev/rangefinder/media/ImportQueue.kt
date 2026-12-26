package dev.rangefinder.media

enum class ImportStatus {
    Queued,
    Running,
    Done,

    /** The camera does not hand out originals of this kind. Trying again will not help. */
    Refused,
    Failed,
    Cancelled;

    val isActive get() = this == Queued || this == Running
}

enum class ImportFailure {
    /** The camera answered with an error, several times. */
    Camera,

    /** The phone could not write the file, most likely because it is full. */
    Storage,

    /** The file is no longer on the card. */
    Missing,
}

data class ImportEntry(
    val file: CameraFile,
    /** Started by auto-import rather than by the user. */
    val automatic: Boolean,
    val status: ImportStatus = ImportStatus.Queued,
    val failure: ImportFailure? = null,
    val attempts: Int = 0,
    /** How much of the file is on the phone, 0 to 1, as of the last time its transfer stopped. */
    val received: Float = 0f,
) {
    val key: MediaKey get() = file.key
}

/**
 * The current batch of imports: everything asked for since the queue was last empty. Immutable;
 * [ImportManager] moves it along.
 */
data class ImportQueue(val entries: List<ImportEntry> = emptyList()) {
    val isActive: Boolean get() = entries.any { it.status.isActive }
    val total: Int get() = entries.count { it.status != ImportStatus.Cancelled }
    val remaining: Int get() = entries.count { it.status.isActive }
    val finished: Int get() = total - remaining

    fun count(status: ImportStatus): Int = entries.count { it.status == status }

    operator fun get(key: MediaKey): ImportEntry? = entries.find { it.key == key }

    /** What to do next: things the user asked for before automatic ones, otherwise in order. */
    fun next(): ImportEntry? {
        val queued = entries.filter { it.status == ImportStatus.Queued }
        return queued.find { !it.automatic } ?: queued.firstOrNull()
    }

    /** Adds [files]. Starts a new batch if nothing is active; never imports a file twice at once. */
    fun enqueue(files: List<CameraFile>, automatic: Boolean): ImportQueue {
        val batch = if (isActive) entries else emptyList()
        val requested = files.associateBy { it.key }
        val kept = batch.mapNotNull { entry ->
            when {
                entry.key !in requested -> entry
                entry.status.isActive -> entry.copy(automatic = entry.automatic && automatic)
                else -> null // Asked for again: goes to the back as a fresh entry.
            }
        }
        val present = kept.mapTo(HashSet()) { it.key }
        return ImportQueue(kept + requested.values.filter { it.key !in present }.map { ImportEntry(it, automatic) })
    }

    fun start(key: MediaKey) = update(key, ImportStatus.Queued) { it.copy(status = ImportStatus.Running) }

    fun finish(key: MediaKey) = update(key, ImportStatus.Running) { it.copy(status = ImportStatus.Done) }

    fun refuse(key: MediaKey) = update(key, ImportStatus.Running) { it.copy(status = ImportStatus.Refused) }

    /** Something else needed the camera. Not the file's fault, so it does not count as an attempt. */
    fun interrupt(key: MediaKey) = update(key, ImportStatus.Running) { it.copy(status = ImportStatus.Queued) }

    /** Never goes back, not even if the file has to be sent again. */
    fun receive(key: MediaKey, fraction: Float) =
        update(key, ImportStatus.Running) { it.copy(received = maxOf(it.received, fraction)) }

    /** Camera errors are often momentary, so they get [MAX_ATTEMPTS] tries before giving up. */
    fun fail(key: MediaKey, failure: ImportFailure) = update(key, ImportStatus.Running) {
        val attempts = it.attempts + 1
        if (failure == ImportFailure.Camera && attempts < MAX_ATTEMPTS) {
            it.copy(status = ImportStatus.Queued, attempts = attempts)
        } else {
            it.copy(status = ImportStatus.Failed, failure = failure, attempts = attempts)
        }
    }

    fun cancelAll() = ImportQueue(
        entries.map { if (it.status.isActive) it.copy(status = ImportStatus.Cancelled) else it },
    )

    /** Leaves out what turns out to be on the phone already. */
    fun skip(isHere: (CameraFile) -> Boolean): ImportQueue {
        val skipped = entries.map {
            if (it.status == ImportStatus.Queued && isHere(it.file)) it.copy(status = ImportStatus.Cancelled) else it
        }
        return if (skipped == entries) this else ImportQueue(skipped)
    }

    fun retryFailed() = ImportQueue(
        entries.map { if (it.status == ImportStatus.Failed) ImportEntry(it.file, automatic = false) else it },
    )

    /** Drops the results once the user has seen them. */
    fun dismissFinished() = ImportQueue(entries.filter { it.status.isActive })

    /** Ignores entries that have moved on, e.g. were cancelled just as they finished. */
    private fun update(key: MediaKey, from: ImportStatus, change: (ImportEntry) -> ImportEntry) =
        ImportQueue(entries.map { if (it.key == key && it.status == from) change(it) else it })

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}
