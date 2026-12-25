package dev.rangefinder.media

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraGallery
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.MediaInfo
import dev.rangefinder.camera.MediaKind
import dev.rangefinder.camera.SocketProvider
import dev.rangefinder.camera.fake.FakeCamera
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.camera.fake.JpegEncoder
import dev.rangefinder.camera.withOrientation
import dev.rangefinder.link.fake.FakeCameraLink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

internal fun mediaInfo(
    name: String = "DSCF4127.JPG",
    size: Long? = 7_000_000,
    taken: Long? = 1_750_000_000_000,
    kind: MediaKind = MediaKind.Jpeg,
    handle: Int = 1,
) = MediaInfo(MediaHandle(handle), name, kind, size, 6240, 4160, taken)

/** Just enough of a JPEG to have a size and an orientation. */
internal fun jpeg(width: Int, height: Int, orientation: Int? = null): ByteArray {
    val bytes = intArrayOf(
        0xFF, 0xD8, 0xFF, 0xC0, 0, 11, 8, height shr 8, height and 0xFF, width shr 8, width and 0xFF, 1, 1, 0x11, 0,
        0xFF, 0xD9,
    ).let { ints -> ByteArray(ints.size) { ints[it].toByte() } }
    return if (orientation == null) bytes else withOrientation(bytes, orientation)
}

internal class MemoryCache : RenditionCache {
    val files = HashMap<MediaKey, ByteArray>()
    override suspend fun get(key: MediaKey) = files[key]
    override suspend fun contains(key: MediaKey) = key in files
    override suspend fun put(key: MediaKey, jpeg: ByteArray) {
        files[key] = jpeg
    }
}

internal class MemorySnapshots : CameraSnapshots {
    val saved = HashMap<String, List<MediaInfo>>()
    override suspend fun load(cameraAddress: String) = saved[cameraAddress].orEmpty()
    override suspend fun save(cameraAddress: String, files: List<MediaInfo>) {
        saved[cameraAddress] = files
    }
}

/** An album in memory that counts what it is asked to do. */
internal class MemoryStore : ImportStore {
    val album = MutableStateFlow<List<ImportedItem>>(emptyList())
    var open = 0
    var discarded = 0
    var full = false

    override suspend fun removeLeftovers() = Unit

    override suspend fun create(info: MediaInfo) = object : PendingImport {
        private val bytes = ByteArrayOutputStream()
        private var settled = false

        init {
            open++
        }

        override suspend fun open() = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (full) throw IOException("No space left on device")
                bytes.write(b, off, len)
            }
        }

        override suspend fun publish(): Long {
            settled = true
            open--
            val id = album.value.size + 1L
            album.value += ImportedItem(
                id, info.fileName, info.mimeType(), info.kind, bytes.size().toLong(), null, null, null,
            )
            return id
        }

        override suspend fun discard() {
            if (settled) return
            settled = true
            open--
            discarded++
        }
    }
}

/** The media layer on a fake camera, with everything Android replaced. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MediaHarness(
    test: TestScope,
    ledgerFile: File,
    itemCount: Int = 12,
    encoder: JpegEncoder = JpegEncoder { width, height, _, _ -> jpeg(width, height) },
    val shapesFile: File = File(ledgerFile.path + ".shapes"),
    val snapshots: MemorySnapshots = MemorySnapshots(),
    infoTellsOrientation: Boolean = false,
) {
    val connector = FakeCameraConnector(
        encoder = encoder,
        dispatcher = StandardTestDispatcher(test.testScheduler),
        timeSource = test.testScheduler.timeSource,
        itemCount = itemCount,
        infoTellsOrientation = infoTellsOrientation,
    )
    private val scope = test.backgroundScope
    var galleryRefusals = 0
    val link = FakeCameraLink(
        object : CameraConnector {
            override suspend fun connect(
                sockets: SocketProvider,
                params: ConnectParams,
                onStatus: (ConnectStatus) -> Unit,
            ): Camera {
                val camera = connector.connect(sockets, params, onStatus)
                return if (galleryRefusals == 0) camera else object : Camera by camera {
                    override suspend fun openGallery(): CameraGallery {
                        if (galleryRefusals-- > 0) throw CameraException.Rejected(0x2019, "Busy")
                        return camera.openGallery()
                    }
                }
            }
        },
        scope,
        startPaired = true,
    )
    val scheduler = CameraRequestScheduler(scope, test.testScheduler.timeSource)
    val thumbnails = MemoryCache()
    val previews = MemoryCache()
    val log = mutableListOf<String>()
    val library = CameraLibrary(
        link, scheduler, thumbnails, previews, snapshots,
        PhotoShapes(shapesFile, StandardTestDispatcher(test.testScheduler)), scope, log::add,
        averageColor = { it.size },
    )
    val store = MemoryStore()
    val ledger = ImportLedger(ledgerFile, StandardTestDispatcher(test.testScheduler))
    val autoImport = MutableStateFlow(false)
    val imports = ImportManager(
        library, scheduler, store, ledger,
        imported = kotlinx.coroutines.flow.combine(store.album, ledger.history) { items, history ->
            history?.let { ImportedIndex(items, it) }
        },
        autoImport = autoImport,
        scope = scope,
    )

    suspend fun connect(): FakeCamera {
        ledger.load()
        library.onScreenResumed()
        val camera = link.openWifi() as FakeCamera
        library.state.first { it.indexed }
        return camera
    }

    fun files() = library.state.value.items.map { it.file.value!! }
}
