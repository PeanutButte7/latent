package dev.latent.media

import dev.latent.camera.MediaHandle
import dev.latent.camera.MediaInfo
import dev.latent.camera.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

/** The card's contents as last seen, so the grid is there before the camera is connected. */
interface CameraSnapshots {
    suspend fun load(cameraAddress: String): List<MediaInfo>
    suspend fun save(cameraAddress: String, files: List<MediaInfo>)
}

class FileCameraSnapshots(private val file: File) : CameraSnapshots {
    /** Two at once would write into the same temporary file. */
    private val writes = Mutex()

    override suspend fun load(cameraAddress: String): List<MediaInfo> = withContext(Dispatchers.IO) {
        try {
            if (!file.exists()) return@withContext emptyList()
            Json.decodeFromString<Snapshot>(file.readText())
                .takeIf { it.camera == cameraAddress }?.files.orEmpty()
                .map { it.toInfo() }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) { // What a malformed file throws.
            emptyList()
        }
    }

    override suspend fun save(cameraAddress: String, files: List<MediaInfo>) = withContext(Dispatchers.IO) {
        writes.withLock {
            try {
                val temporary = File(file.path + ".tmp")
                temporary.writeText(Json.encodeToString(Snapshot(cameraAddress, files.map { it.toEntry() })))
                temporary.renameTo(file)
                Unit
            } catch (_: IOException) {
                // Only costs a slower start next time.
            }
        }
    }

    @Serializable
    private data class Snapshot(val camera: String, val files: List<Entry>)

    @Serializable
    private data class Entry(
        val handle: Int,
        val name: String,
        val kind: MediaKind,
        val size: Long?,
        val width: Int?,
        val height: Int?,
        /** Wall clock without a zone: see [MediaKey]. */
        val taken: String?,
        val orientation: Int? = null,
    ) {
        fun toInfo() = MediaInfo(
            MediaHandle(handle), name, kind, size, width, height,
            taken?.let { LocalDateTime.parse(it).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() },
            orientation,
        )
    }

    private fun MediaInfo.toEntry() =
        Entry(handle.value, fileName, kind, sizeBytes, widthPx, heightPx, wallClock()?.toString(), orientation)
}
