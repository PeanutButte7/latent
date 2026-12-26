package dev.rangefinder.media

import android.content.Context
import coil3.ImageLoader
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import java.io.File

/** Everything about photos. Created once by the app graph. */
class MediaGraph(
    context: Context,
    link: CameraLink,
    settings: AppSettings,
    diagnostics: DiagnosticsLog,
    appScope: CoroutineScope,
) {
    private val scope = appScope + Dispatchers.Default
    private val scheduler = CameraRequestScheduler(scope)
    private val log: (String) -> Unit = { diagnostics.log("media", it) }

    val camera = CameraLibrary(
        link = link,
        scheduler = scheduler,
        // Apart, so that a few large previews cannot push out all the thumbnails.
        thumbnails = DiskRenditionCache(File(context.cacheDir, "camera-thumbnails"), 256 * MEGABYTE),
        previews = DiskRenditionCache(File(context.cacheDir, "camera-previews"), 1024 * MEGABYTE),
        snapshots = FileCameraSnapshots(File(context.cacheDir, "camera-contents.json")),
        shapes = PhotoShapes(File(context.cacheDir, "camera-photo-shapes.txt")),
        scope = scope,
        averageColor = ::averageColor,
        log = log,
        timing = { diagnostics.log("timing", it) },
    )

    private val ledger = ImportLedger(File(context.filesDir, "imports.txt"))

    val imported = ImportedLibrary(
        context.contentResolver, ledger, File(context.filesDir, "photo-facts.txt"), scope, log,
    )

    val imports = ImportManager(
        library = camera,
        scheduler = scheduler,
        store = MediaStoreImportStore(context.contentResolver),
        ledger = ledger,
        imported = imported.index,
        autoImport = settings.autoImport,
        scope = scope,
        log = log,
        timing = { diagnostics.log("timing", it) },
        onSaved = imported::add,
    )

    internal val importNotifier by lazy { ImportNotifier(context, imports, scope, log) }

    /** Loads [CameraImage] and [ImportedThumbnail] as well as the usual models. */
    val imageLoader: ImageLoader by lazy { mediaImageLoader(context, camera) }

    init {
        // Neither is needed for the first frame, so they do not hold it up. Whoever is first makes them.
        scope.launch {
            imageLoader
            importNotifier
        }
    }

    private companion object {
        const val MEGABYTE = 1024L * 1024
    }
}
