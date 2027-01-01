package dev.latent.ui.home.hero

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.TextureHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.KTX1Loader
import com.google.android.filament.utils.Utils
import dev.latent.settings.CameraLook
import dev.latent.settings.LensHood
import dev.latent.ui.common.RosterCamera
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlin.time.measureTime

/** Surfaces of the model that the app puts a picture on, by the material they have in its file. */
internal enum class HeroPicture(val node: String, val material: String) {
    RearScreen("rear_screen", "screen"),
    Iso("iso_window", "iso"),
}

/**
 * Draws the model into a [TextureView] with Filament, on a thread of its own: the main thread neither
 * waits for the engine to start nor for a frame. Nothing is drawn unless [submit] brings something new.
 *
 * There is one model on stage at a time. Another one is loaded behind it with [prepare] and takes its place with [bringOn]. Or there is a
 * row of them: then the [HeroFrame] says who stands where, and [free] and [alone] take away those that are not needed any more.
 *
 * Use from the main thread. The callbacks come there, too.
 *
 * @param first the camera to begin with.
 * @param hasRow whether more than one is ever to be seen at once.
 * @param onModel a model is loaded and on stage. Nothing is drawn before [frame] is called, whose [HeroFraming.model]
 *   says how it is to look.
 */
internal class HeroRenderer(
    context: Context,
    first: HeroFigure,
    hasRow: Boolean,
    private val onModel: (HeroFigure, HeroKit) -> Unit,
    private val onFirstFrame: () -> Unit,
    private val timing: (String) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val app = context.applicationContext
    private val assets = app.assets
    private val created = TimeSource.Monotonic.markNow()
    private val main = Handler(Looper.getMainLooper())

    // Loading must not take time from what is on screen already; drawing then has a deadline.
    private val thread = HandlerThread("hero", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    private val handler = Handler(thread.looper)

    // Of the render thread.
    private var studio: Studio? = null
    private var surface: Surface? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var swapChain: SwapChain? = null
    private var viewWidth = 0
    private var viewHeight = 0
    private var framing: HeroFraming? = null
    private var latest: HeroFrame? = null
    private var isScheduled = false
    private var extraFrames = 0
    private val pace = Pace(timing)

    /** Who waits for a model to be loaded, and for the first picture of the one that has just come on. */
    private var loading: CompletableDeferred<Boolean>? = null
    private var arriving: CompletableDeferred<Boolean>? = null
    private var loads = 0
    private var longestPiece = Duration.ZERO

    // Of the main thread.
    private val asked = HashSet<CompletableDeferred<Boolean>>()
    private var released = false
    private var shown = false

    /** What the render thread was given to draw into, and gives up itself. */
    private var given: SurfaceTexture? = null

    init {
        running++
        handler.post {
            val studio = try {
                check(!keepsCrashing(app)) { "the app has crashed in native code too often" }
                Studio(assets, first, hasRow)
            } catch (e: IOException) {
                return@post failed(e)
            } catch (e: RuntimeException) { // Also what Filament throws if there is no usable GPU.
                return@post failed(e)
            } catch (e: LinkageError) { // No native library for this phone: another kind the second time than the first.
                return@post failed(e)
            }
            this.studio = studio
            timing("hero: model loaded after ${created.elapsedNow().inWholeMilliseconds} ms (${first.camera.id})")
            surface?.let { swapChain = studio.engine.createSwapChain(it, SwapChainFlags.CONFIG_TRANSPARENT) }
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            val kit = studio.kitOf(first)
            main.post { if (!released && kit != null) onModel(first, kit) }
        }
    }

    /** Everything works without the model, so there is nothing to tell the user. */
    private fun failed(e: Throwable) {
        timing("hero: no model: $e")
        main.post { isUnavailable = true }
    }

    fun frame(framing: HeroFraming) = post {
        this.framing = framing
        redraw()
    }

    fun submit(frame: HeroFrame) = post {
        latest = frame
        schedule()
    }

    /** Takes effect with the next frame. [bitmap] must not change afterwards. */
    fun show(picture: HeroPicture, bitmap: Bitmap) = post {
        studio?.show(picture, bitmap)
        redraw()
    }

    /**
     * Loads [figure] while what is on stage goes on. Reading the file does not touch the thread that draws; what
     * only that one may do is cut into pieces, with frames in between. One that is still being loaded is dropped. Returns at once if
     * it is there already, and null if there is no such model.
     */
    suspend fun prepare(figure: HeroFigure): HeroKit? {
        var kit: HeroKit? = null
        if (ask { answer ->
                kit = studio?.kitOf(figure)
                answer.give(kit != null)
            }
        ) return kit
        val camera = figure.camera
        val began = TimeSource.Monotonic.markNow()
        val file = withContext(Dispatchers.IO) {
            try {
                assets.buffer(camera.file)
            } catch (e: IOException) {
                timing("hero: no ${camera.id}: $e")
                null
            }
        } ?: return null
        val read = began.elapsedNow()
        val isLoaded = ask { answer ->
            val studio = studio ?: return@ask answer.give(false)
            loading?.give(false)
            loading = answer
            var longest = Duration.ZERO
            fun piece(work: () -> Unit) {
                // Somebody else is awaited by now.
                if (loading !== answer) return
                try {
                    longest = maxOf(longest, measureTime(work))
                } catch (e: Exception) { // Not a model, or one Filament cannot do anything with. The one on stage stays.
                    loading = null
                    studio.dropNext()
                    timing("hero: no ${camera.id}: $e")
                    answer.give(false)
                }
            }
            fun textures() {
                var isReady = false
                piece { isReady = studio.finishNext() }
                if (loading !== answer) return
                if (!isReady) {
                    handler.postDelayed(::textures, BETWEEN_PIECES)
                    return
                }
                loading = null
                kit = studio.kitOf(figure)
                // A row loads one every other second for as long as it is there.
                if (++loads <= LOADS_TOLD || longest > longestPiece) {
                    timing(
                        "hero: ${camera.id} loaded ahead in ${began.elapsedNow().inWholeMilliseconds} ms, " +
                            "${read.inWholeMilliseconds} of it reading; longest piece ${longest.inWholeMilliseconds} ms; " +
                            "load $loads, ${studio.count} models there",
                    )
                }
                longestPiece = maxOf(longestPiece, longest)
                answer.give(true)
            }
            piece { studio.beginNext(figure, file) }
            handler.postDelayed({
                piece { studio.fillNext() }
                textures()
            }, BETWEEN_PIECES)
        }
        return if (isLoaded) kit else null
    }

    /**
     * Puts [figure], which was prepared, in the place of the one on stage, which is freed. Returns once it has been drawn, or
     * false if it is not there. Whoever calls this sees to it that nobody sees it happen.
     *
     * @param onStage it is now. Nothing is drawn until [frame] is called for it.
     */
    suspend fun bringOn(figure: HeroFigure, onStage: () -> Unit): Boolean {
        val began = TimeSource.Monotonic.markNow()
        val done = ask { answer ->
            if (studio?.kitOf(figure) == null) return@ask answer.give(false)
            loading?.give(false)
            loading = null
            studio?.alone(figure)
            arriving?.give(false)
            arriving = answer
            main.post { if (!released) onStage() }
        }
        if (done) timing("hero: next model on stage after ${began.elapsedNow().inWholeMilliseconds} ms")
        return done
    }

    /** [figure], which is loaded, is the only one from now on. */
    fun alone(figure: HeroFigure) = post {
        loading?.give(false)
        loading = null
        studio?.alone(figure)
        redraw()
    }

    /** None of them is in the frames that come. */
    fun free(figures: Collection<HeroFigure>) = post { figures.forEach { studio?.free(it) } }

    /** Has the render thread do [block], which sees to an answer. False if the renderer ends before there is one. */
    private suspend fun ask(block: (CompletableDeferred<Boolean>) -> Unit): Boolean {
        if (released) return false
        val answer = CompletableDeferred<Boolean>()
        asked += answer
        try {
            post { block(answer) }
            return answer.await()
        } finally {
            asked -= answer
        }
    }

    /** Ends everything, including the thread, once what was asked for so far is done. */
    fun release() {
        if (released) return
        released = true
        asked.toList().forEach { it.give(false) }
        post {
            detach()
            loading = null
            studio?.destroy()
            studio = null
            main.post { running-- }
        }
        thread.quitSafely()
    }

    private fun post(block: () -> Unit): Boolean = handler.post(block)

    // --- The surface ---

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val isGiven = post {
            detach()
            surfaceTexture = texture
            val new = Surface(texture).also { surface = it }
            viewWidth = width
            viewHeight = height
            swapChain = studio?.engine?.createSwapChain(new, SwapChainFlags.CONFIG_TRANSPARENT)
            redraw()
        }
        if (isGiven) given = texture
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        post {
            viewWidth = width
            viewHeight = height
            redraw()
        }
    }

    /** False if the render thread may still draw into it, which then gives it up itself: here, or in [release] if that came first. */
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (given !== texture) return true
        given = null
        post { if (surfaceTexture === texture) detach() }
        return false
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (shown || released) return
        shown = true
        timing("hero: first frame after ${created.elapsedNow().inWholeMilliseconds} ms")
        onFirstFrame()
    }

    private fun detach() {
        swapChain?.let { chain ->
            studio?.engine?.let {
                it.destroySwapChain(chain)
                // Only then has the driver let go of the surface.
                it.flushAndWait()
            }
        }
        swapChain = null
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
    }

    // --- Drawing ---

    /** For changes that are not in the [HeroFrame]. Twice, as textures and shaders may come a frame late. */
    private fun redraw() {
        extraFrames = 2
        schedule()
    }

    private fun schedule() {
        if (isScheduled || latest == null || framing == null || swapChain == null) return
        isScheduled = true
        Choreographer.getInstance().postFrameCallback(::draw)
    }

    private fun draw(vsync: Long) {
        isScheduled = false
        val studio = studio ?: return
        val chain = swapChain ?: return
        val row = latest?.row
        // Meant for the model that has just gone. The next one follows. A row that is complete is seen the same whoever leads it.
        val lead = if (row == null) studio.front else row.lead
        if (framing?.model?.camera != lead?.camera && (row == null || row.spread < 1f)) return
        val began = System.nanoTime()
        studio.apply(latest ?: return, framing ?: return, viewWidth, viewHeight)
        if (!studio.renderer.beginFrame(chain, vsync)) {
            // The GPU is behind. This frame is as good as the next.
            schedule()
            return
        }
        studio.renderer.render(studio.view)
        studio.renderer.endFrame()
        arriving?.let {
            // Until the picture is really there the last one of the model before would still be seen. Nothing moves meanwhile.
            studio.engine.flushAndWait()
            it.give(true)
            arriving = null
        }
        pace.drew(began, row?.standings?.size ?: 1)
        if (extraFrames > 0) {
            extraFrames--
            schedule()
        }
    }

    /** Reports each movement once it is over, and shows that nothing is drawn in between. Those of a row, which never ends, together. */
    private inner class Pace(private val timing: (String) -> Unit) {
        private var frames = 0
        private var first = 0L
        private var last = 0L
        private var working = 0L
        private var worst = 0L
        private var most = 0
        private val report = Runnable {
            if (most > 1 && last - first < ROW_REPORT) return@Runnable
            timing(
                "hero: at rest after $frames frames in ${(last - first) / 1_000_000} ms, ${working / 1000 / frames} us each on its thread, " +
                    "${worst / 1000} at worst, up to $most models",
            )
            frames = 0
            working = 0
            worst = 0
            most = 0
        }

        fun drew(began: Long, models: Int) {
            if (frames++ == 0) first = began
            last = System.nanoTime()
            working += last - began
            worst = maxOf(worst, last - began)
            most = maxOf(most, models)
            handler.removeCallbacks(report)
            handler.postDelayed(report, 500)
        }
    }

    companion object {
        /** In milliseconds: about a frame. */
        private const val BETWEEN_PIECES = 16L

        /** How many loads are in the log. After that only those that hold up the thread for longer than any before. */
        private const val LOADS_TOLD = 12

        /** In nanoseconds. */
        private const val ROW_REPORT = 10_000_000_000L

        /**
         * How many there are, with those that are still being taken down on their thread. A screen waits for 0 before it
         * makes one: two engines at once take twice the memory, and slow each other down.
         */
        var running by mutableIntStateOf(0)
            private set

        /** The engine did not start. Nobody tries again until the app is started anew. */
        var isUnavailable by mutableStateOf(false)
            private set
    }
}

/**
 * Whether the engine is to be left alone: a crash in a graphics driver cannot be caught, and the model is on the first screen, so the
 * app could not be opened any more. Filament is most of the native code in here. Android remembers the last 16 or so times the app
 * ended, so after a while, or with the next version, it gets another chance.
 */
private fun keepsCrashing(context: Context): Boolean {
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    val ends = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0)
    return ends.count { it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE && it.timestamp > installed } >= MOST_CRASHES
}

private const val MOST_CRASHES = 2

private fun CompletableDeferred<Boolean>.give(answer: Boolean) {
    complete(answer)
}

/** The models on stage, the light around them and the camera that looks at them. Belongs to one thread. */
private class Studio(assets: AssetManager, first: HeroFigure, private val hasRow: Boolean) {
    val engine: Engine
    val renderer: Renderer
    val view: View

    /** Who is there when there is no row. */
    var front: HeroFigure? = null
        private set
    val count get() = bodies.size

    private val scene: Scene
    private val camera: Camera
    private val cameraEntity: Int
    private val materials: UbershaderProvider
    private val loader: AssetLoader
    private val bodies = HashMap<HeroFigure, Body>()

    /** Who waits behind the stage. */
    private var next: Next? = null

    /** One for each camera that is in sight at the same time. */
    private val shadows: List<Shadow>
    private val glow: FilamentAsset
    private val glowLook: MaterialInstance?
    private val light: IndirectLight
    private val reflections: Texture
    private val grading: ColorGrading
    private val key: Int
    private val glint: Int
    private var hasGlint = false
    private var iso: Bitmap? = null

    private class Shadow(val asset: FilamentAsset, val look: MaterialInstance?) {
        var isShown = true
    }

    private class Node(val entity: Int, val rest: FloatArray)

    private val rootMatrix = FloatArray(16)
    private val nodeMatrix = FloatArray(16)
    private val shadowMatrix = FloatArray(16)
    private val glowMatrix = FloatArray(16)
    private var lastLight: HeroLight? = null
    private val haze = View.FogOptions().apply {
        heightFalloff = 0f
        enabled = true
    }

    /** One camera: its file once all of it is loaded, and what the app does something with in there. */
    private inner class Body(camera: RosterCamera, val asset: FilamentAsset) {
        val hoods: Map<LensHood, Int> = LensHood.entries.mapNotNull { hood -> hood.node?.let(::find)?.let { hood to it } }.toMap()

        /** Those in the scene. */
        val shownHoods = HashSet<LensHood>()
        var isOnStage = false
            private set
        val kit: HeroKit
        val shadowPlace = FloatArray(16)

        /** Of the shadow in its own file, below a camera that the shared one does not fit. Null if it has none. */
        val ownShadow: MaterialInstance?
        val parts: Map<String, Node>
        val lamps: List<MaterialInstance>
        val frontLamp: Vec3?
        val backLamp: Vec3?
        val pictures: Map<HeroPicture, MaterialInstance>
        val textures = HashMap<HeroPicture, Texture>()

        init {
            val shadow = find("ground_shadow")
            ownShadow = shadow?.let(::pictureOf)
            // The box of the whole file has every hood in it, whether it is on or not, and the shadow.
            val bounds = boundsOf(asset.root, except = hoods.values + listOfNotNull(shadow)) ?: throw IOException("Nothing in ${camera.file}")
            val partBounds = HeroPart.entries.mapNotNull { part ->
                val entity = part.node?.let(::find) ?: return@mapNotNull null
                boundsOf(entity, except = hoods.values)?.let { part to it }
            }.toMap()
            kit = HeroKit(
                HeroModel(bounds, partBounds, camera = camera, hasOwnShadow = ownShadow != null),
                hoods.mapNotNull { (hood, entity) -> boundsOf(entity)?.let { hood to it } }.toMap(),
            )
            // Of the camera alone: a hood is too far from the ground for a shadow of its own.
            Matrix.setIdentityM(shadowPlace, 0)
            Matrix.translateM(shadowPlace, 0, bounds.center.x, bounds.center.y - bounds.half.y, bounds.center.z)
            Matrix.scaleM(shadowPlace, 0, 2 * bounds.half.x, 1f, 2 * bounds.half.z)

            val transforms = engine.transformManager
            parts = listOf("lens", "shutter_button", "rear_screen", "dial_shutter", "dial_ev", *LEAVES).mapNotNull { name ->
                val entity = find(name) ?: return@mapNotNull null
                val instance = transforms.getInstance(entity)
                if (instance == 0) null else name to Node(entity, transforms.getTransform(instance, null))
            }.toMap()
            lamps = listOf("lamp", "lamp_front").mapNotNull { materialOf(it, "lamp") }
            frontLamp = find("lamp_front")?.let(::boundsOf)?.center
            backLamp = find("lamp")?.let(::boundsOf)?.center
            pictures = HeroPicture.entries.mapNotNull { p -> materialOf(p.node, p.material)?.let { p to it } }.toMap()
        }

        /** Null if the model has no such node, and then whatever it is for does not happen. */
        private fun find(name: String): Int? = asset.getFirstEntityByName(name).takeIf { it != 0 }

        private fun materialOf(node: String, material: String): MaterialInstance? {
            val entity = find(node) ?: return null
            val renderables = engine.renderableManager
            val instance = renderables.getInstance(entity)
            if (instance == 0) return null
            val all = (0 until renderables.getPrimitiveCount(instance)).map { renderables.getMaterialInstanceAt(instance, it) }
            return (all.find { it.name == material } ?: all.lastOrNull())?.takeIf { it.material.hasParameter("emissiveFactor") }
        }

        fun enter() {
            if (isOnStage) return
            isOnStage = true
            scene.addEntities(asset.entities)
            shownHoods += hoods.keys
        }

        fun leave() {
            if (!isOnStage) return
            isOnStage = false
            scene.removeEntities(asset.entities)
            shownHoods.clear()
        }

        fun destroy() {
            leave()
            loader.destroyAsset(asset)
            // Only now does no material use them any more.
            textures.values.forEach(engine::destroyTexture)
        }
    }

    /** A camera that is being loaded. */
    private class Next(val figure: HeroFigure, val asset: FilamentAsset, var resources: ResourceLoader?)

    init {
        Filament.init()
        Gltfio.init()
        Utils.init()
        engine = Engine.create(Engine.Backend.OPENGL)
        if (engine.supportedFeatureLevel == Engine.FeatureLevel.FEATURE_LEVEL_0) {
            // The materials need OpenGL ES 3, and Filament ends the app over those it cannot use.
            engine.destroy()
            error("OpenGL ES 2 only")
        }
        renderer = engine.createRenderer()
        // Transparent, so that the page itself shows around the model, in exactly its colour.
        renderer.clearOptions = Renderer.ClearOptions().apply { clear = true }
        scene = engine.createScene()
        cameraEntity = EntityManager.get().create()
        camera = engine.createCamera(cameraEntity)
        grading = ColorGrading.Builder().toneMapper(ToneMapper.ACESLegacy()).build(engine)
        view = engine.createView().also {
            it.scene = scene
            it.camera = camera
            it.blendMode = View.BlendMode.TRANSLUCENT
            it.colorGrading = grading
            // Its noise would also be where there is nothing, and lift the near-black of the page there.
            it.dithering = View.Dithering.NONE
            // Edges are all that is ever seen aliased here: the material shaders smooth the highlights.
            it.antiAliasing = View.AntiAliasing.NONE
            it.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply {
                enabled = true
                sampleCount = 4
            }
            it.ambientOcclusionOptions = View.AmbientOcclusionOptions().apply {
                enabled = true
                radius = 0.12f
                power = 1.2f
                quality = View.QualityLevel.MEDIUM
                upsampling = View.QualityLevel.HIGH
            }
        }

        val bundle = KTX1Loader.createIndirectLight(engine, assets.buffer("hero/studio_ibl.ktx"))
        light = checkNotNull(bundle.indirectLight) { "No light in studio_ibl.ktx" }
        reflections = checkNotNull(bundle.cubemap)
        scene.indirectLight = light

        materials = UbershaderProvider(engine)
        loader = AssetLoader(engine, materials, EntityManager.get())
        bodies[first] = Body(first.camera, load(assets, first.camera.file))
        front = first
        shadows = List(if (hasRow) RowCast.MOST_SHOWN else 1) { load(assets, "hero/shadow.glb").let { Shadow(it, pictureOf(it)) } }
        for (shadow in shadows) scene.addEntities(shadow.asset.entities)
        glow = load(assets, "hero/glow.glb")
        glowLook = pictureOf(glow)
        scene.addEntities(glow.entities)

        key = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL).direction(0.55f, -0.75f, -0.62f).castShadows(true)
            .shadowOptions(LightManager.ShadowOptions().apply { if (hasRow) shadowFar = SHADED_TO }).build(engine, key)
        scene.addEntity(key)
        glint = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.POINT).falloff(8f).build(engine, glint)
    }

    private fun load(assets: AssetManager, path: String): FilamentAsset {
        val loaded = loader.createAsset(assets.buffer(path)) ?: throw IOException("Not a glTF file: $path")
        val resources = ResourceLoader(engine, true)
        resources.loadResources(loaded)
        resources.destroy()
        loaded.releaseSourceData()
        return loaded
    }

    // The next camera, in the order of these. The first two hold the thread up for as long as they take.

    /** Reads the file: its nodes and materials, and room for what they are made of. */
    fun beginNext(figure: HeroFigure, file: ByteBuffer) {
        dropNext()
        val asset = loader.createAsset(file) ?: throw IOException("Not a glTF file: ${figure.camera.file}")
        next = Next(figure, asset, resources = null)
    }

    /** Fills in the shapes, and has Filament's own threads begin with the pictures. */
    fun fillNext() {
        val next = next ?: return
        val resources = ResourceLoader(engine, true).also { next.resources = it }
        if (!resources.asyncBeginLoad(next.asset)) throw IOException("Cannot load ${next.figure.camera.file}")
    }

    /** Takes over the pictures that are ready. True once all of them are, and the camera can come on. */
    fun finishNext(): Boolean {
        val next = next ?: return false
        val resources = next.resources ?: return false
        resources.asyncUpdateLoad()
        if (resources.asyncGetLoadProgress() < 1f) return false
        resources.destroy()
        next.resources = null
        next.asset.releaseSourceData()
        val body = Body(next.figure.camera, next.asset)
        this.next = null
        iso?.let { show(HeroPicture.Iso, it, body) }
        bodies.put(next.figure, body)?.destroy()
        return true
    }

    fun dropNext() {
        val dropped = next ?: return
        next = null
        dropped.resources?.let {
            it.asyncCancelLoad()
            it.destroy()
        }
        loader.destroyAsset(dropped.asset)
    }

    /** Null if it is not loaded. */
    fun kitOf(figure: HeroFigure): HeroKit? = bodies[figure]?.kit

    /** All others are gone for good. */
    fun alone(figure: HeroFigure) {
        if (figure !in bodies) return
        dropNext()
        (bodies.keys - figure).forEach(::free)
        front = figure
    }

    fun free(figure: HeroFigure) {
        bodies.remove(figure)?.destroy()
        if (front == figure) front = null
    }

    /** What shadow.glb and glow.glb are drawn with: a picture whose colour and opacity can be set. They cast no shadow. */
    private fun pictureOf(asset: FilamentAsset): MaterialInstance? = asset.renderableEntities.firstOrNull()?.let(::pictureOf)

    private fun pictureOf(entity: Int): MaterialInstance? {
        val renderables = engine.renderableManager
        val instance = renderables.getInstance(entity)
        if (instance == 0) return null
        renderables.setCastShadows(instance, false)
        renderables.setReceiveShadows(instance, false)
        return renderables.getMaterialInstanceAt(instance, 0).takeIf { it.material.hasParameter("baseColorFactor") }
    }

    /** Of a node and all below it. The model has not been moved yet when this is called. */
    private fun boundsOf(entity: Int, except: Collection<Int> = emptyList()): Bounds? {
        val transforms = engine.transformManager
        val renderables = engine.renderableManager
        var low = Vec3(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        var high = low * -1f
        fun visit(node: Int) {
            if (node in except) return
            val place = transforms.getInstance(node)
            val drawn = renderables.getInstance(node)
            if (drawn != 0 && place != 0) {
                val world = transforms.getWorldTransform(place, null)
                val box = renderables.getAxisAlignedBoundingBox(drawn, null as Box?)
                val center = FloatArray(4)
                Matrix.multiplyMV(center, 0, world, 0, floatArrayOf(box.center[0], box.center[1], box.center[2], 1f), 0)
                val half = FloatArray(3) { row -> (0..2).sumOf { abs(world[row + 4 * it] * box.halfExtent[it]).toDouble() }.toFloat() }
                low = Vec3(minOf(low.x, center[0] - half[0]), minOf(low.y, center[1] - half[1]), minOf(low.z, center[2] - half[2]))
                high = Vec3(maxOf(high.x, center[0] + half[0]), maxOf(high.y, center[1] + half[1]), maxOf(high.z, center[2] + half[2]))
            }
            if (place != 0) {
                val children = transforms.getChildCount(place)
                if (children > 0) IntArray(children).also { transforms.getChildren(place, it, children) }.forEach(::visit)
            }
        }
        visit(entity)
        return if (low.x > high.x) null else Bounds((low + high) * 0.5f, (high - low) * 0.5f)
    }

    /** The ISO is the same on every camera, also on those that are loaded later. */
    fun show(picture: HeroPicture, bitmap: Bitmap) {
        if (picture == HeroPicture.Iso) {
            iso = bitmap
            bodies.values.forEach { show(picture, bitmap, it) }
        } else {
            front?.let(bodies::get)?.let { show(picture, bitmap, it) }
        }
    }

    private fun show(picture: HeroPicture, bitmap: Bitmap, body: Body) {
        val material = body.pictures[picture] ?: return
        val texture = Texture.Builder().width(bitmap.width).height(bitmap.height).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D).format(Texture.InternalFormat.SRGB8_A8).build(engine)
        TextureHelper.setBitmap(engine, texture, 0, bitmap)
        val sampler = TextureSampler(
            TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE,
        )
        material.setParameter("emissiveMap", texture, sampler)
        if (picture == HeroPicture.Iso) material.setParameter("emissiveFactor", ISO_GLOW, ISO_GLOW, ISO_GLOW)
        body.textures.put(picture, texture)?.let(engine::destroyTexture)
    }

    fun apply(frame: HeroFrame, framing: HeroFraming, width: Int, height: Int) {
        view.viewport = Viewport(0, 0, width, height)
        val row = frame.row
        val pose = frame.pose
        val (left, right, bottom, top) = framing.frustum(pose.zoom, NEAR, row?.spread ?: 0f)
        camera.setProjection(Camera.Projection.PERSPECTIVE, left, right, bottom, top, NEAR, if (hasRow) ROW_FAR else FAR)
        val eye = eyeDirection(pose.pitch) * HeroFraming.DISTANCE
        camera.lookAt(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble(), 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        applyLight(HeroLight.at(frame.light))
        if (hasRow) applyHaze(row)

        if (row != null) return applyRow(row, frame, framing)
        val body = bodies[front ?: return] ?: return
        stand(listOf(body))
        val model = framing.model
        val size = model.scale * if (frame.pressed == HeroPart.Body) 1 - 0.025f * frame.press else 1f
        place(body, model, size, pose.yaw, Vec3(0f, 0f, 0f), shadows.first(), framing.shadowOpacity(pose))
        moveParts(body, model, frame)
        applyLamp(body, frame, model)
        applyGlint(frame, model, eye)
    }

    /** Only the lead does anything but stand there: it is on its way to or from a page where it is alone. */
    private fun applyRow(row: HeroRowFrame, frame: HeroFrame, framing: HeroFraming) {
        val there = row.standings.filter { it.figure in bodies }.take(shadows.size)
        stand(there.map { bodies.getValue(it.figure) })
        var hasLead = false
        there.forEachIndexed { index, (figure, at) ->
            val body = bodies.getValue(figure)
            val isLead = figure == row.lead
            val model = body.kit.model(if (figure.camera.takesHoods) row.look else CameraLook())
            val (scale, up) = framing.inRow(model, if (isLead) row.spread else 1f)
            val yaw = (if (isLead) frame.pose.yaw else SetupStage.Intro.yaw) + at.turn
            place(body, model, scale, yaw, Vec3(at.x, up, -at.back), shadows[index], 1f)
            val own = if (isLead) frame else frame.copy(lamp = HeroLamp.Off, lampLevel = 0f, pressed = null, shutter = 0f, opening = 0f, screen = 0f)
            moveParts(body, model, own)
            // While the row stands no lamp is on, and the glow is for one that stands in the middle.
            if (isLead) applyLamp(body, own, model) else light(body, own)
            hasLead = hasLead || isLead
        }
        if (!hasLead) glowLook?.setParameter("baseColorFactor", 0f, 0f, 0f, 0f)
    }

    /** Exactly [those] are in the scene. */
    private fun stand(those: List<Body>) {
        for (body in bodies.values) if (body in those) body.enter() else body.leave()
        shadows.forEachIndexed { index, shadow ->
            val isShown = index < those.size
            if (isShown == shadow.isShown) return@forEachIndexed
            shadow.isShown = isShown
            if (isShown) scene.addEntities(shadow.asset.entities) else scene.removeEntities(shadow.asset.entities)
        }
    }

    /** Turned by [yaw] around its own middle, which is [at] there in the world, with its shadow below it. */
    private fun place(body: Body, model: HeroModel, size: Float, yaw: Float, at: Vec3, shadow: Shadow, opacity: Float) {
        putOn(body, model.look.hood)
        val center = model.bounds.center
        Matrix.setIdentityM(rootMatrix, 0)
        Matrix.translateM(rootMatrix, 0, at.x, at.y, at.z)
        Matrix.rotateM(rootMatrix, 0, yaw, 0f, 1f, 0f)
        Matrix.scaleM(rootMatrix, 0, size, size, size)
        Matrix.translateM(rootMatrix, 0, -center.x, -center.y, -center.z)
        engine.transformManager.let { it.setTransform(it.getInstance(body.asset.root), rootMatrix) }
        Matrix.multiplyMM(shadowMatrix, 0, rootMatrix, 0, body.shadowPlace, 0)
        engine.transformManager.let { it.setTransform(it.getInstance(shadow.asset.root), shadowMatrix) }
        // Of the two only one shows. The other is not taken out of the scene, as it is there with the camera or for the next one.
        body.ownShadow?.setParameter("baseColorFactor", 1f, 1f, 1f, opacity)
        shadow.look?.setParameter("baseColorFactor", 1f, 1f, 1f, if (body.ownShadow == null) opacity else 0f)
    }

    private fun moveParts(body: Body, model: HeroModel, frame: HeroFrame) {
        fun pressOf(part: HeroPart) = if (frame.pressed == part) frame.press else 0f
        val unit = 2 * model.bounds.half.x
        move(body, "lens") { Matrix.translateM(it, 0, 0f, 0f, -LENS_WAY * unit * pressOf(HeroPart.Lens)) }
        move(body, "rear_screen") { Matrix.translateM(it, 0, 0f, 0f, SCREEN_WAY * unit * pressOf(HeroPart.RearScreen)) }
        val down = maxOf(pressOf(HeroPart.ShutterButton), frame.shutter)
        move(body, "shutter_button") { Matrix.translateM(it, 0, 0f, -SHUTTER_WAY * unit * down, 0f) }
        move(body, "dial_shutter") { Matrix.rotateM(it, 0, frame.shutterDial, 0f, 1f, 0f) }
        move(body, "dial_ev") { Matrix.rotateM(it, 0, frame.exposureDial, 0f, 1f, 0f) }
        for (leaf in LEAVES) move(body, leaf) { Matrix.rotateM(it, 0, IRIS_TURN * frame.opening, 0f, 0f, 1f) }
        body.pictures[HeroPicture.RearScreen]?.let {
            val glow = frame.screen * SCREEN_GLOW
            it.setParameter("emissiveFactor", glow, glow, glow)
        }
    }

    private fun putOn(body: Body, new: LensHood) {
        for ((hood, entity) in body.hoods) {
            if (hood == new) {
                if (body.shownHoods.add(hood)) scene.addEntity(entity)
            } else if (body.shownHoods.remove(hood)) {
                scene.remove(entity)
            }
        }
    }

    private inline fun move(body: Body, name: String, change: (FloatArray) -> Unit) {
        val node = body.parts[name] ?: return
        node.rest.copyInto(nodeMatrix)
        change(nodeMatrix)
        engine.transformManager.let { it.setTransform(it.getInstance(node.entity), nodeMatrix) }
    }

    /**
     * Never off, only out of the way of a camera that is alone: switching it would make Filament build its shaders again, in the middle of
     * a movement.
     */
    private fun applyHaze(row: HeroRowFrame?) {
        val left = 1 - (row?.spread ?: 0f)
        haze.distance = if (row == null) 2 * ROW_FAR.toFloat() else HAZE_FROM + HAZE_BACKS_OFF * left
        haze.density = HAZE + (HAZE_LEAVING - HAZE) * left
        haze.color = FloatArray(3) { HAZE_COLOR[it] * HAZE_STUDIO / light.intensity }
        view.fogOptions = haze
    }

    private fun applyLight(new: HeroLight) {
        if (new == lastLight) return
        lastLight = new
        light.intensity = new.studio
        val lights = engine.lightManager
        val instance = lights.getInstance(key)
        lights.setIntensity(instance, new.key)
        lights.setColor(instance, new.keyRed, new.keyGreen, new.keyBlue)
    }

    /**
     * Lights the lamps, with a soft glow around the one that looks at the viewer: a picture right in front of it,
     * turned to the viewer. Filament's own bloom would also glow around the metal, and end at the edge of the view.
     */
    private fun applyLamp(body: Body, frame: HeroFrame, model: HeroModel) {
        light(body, frame)
        val level = frame.lampLevel
        val pose = frame.pose
        val eye = eyeDirection(pose.pitch)
        val front = turned(Vec3(0f, 0f, 1f), pose.yaw) dot eye
        val lamp = (if (front > 0) body.frontLamp else body.backLamp) ?: return
        val color = frame.lamp.glow
        // Less from the side, where the plate around the lamp catches less of it.
        val strength = if (frame.lamp == HeroLamp.Off) 0f else GLOW_STRENGTH * level * (abs(front) * 3).coerceAtMost(1f)
        glowLook?.setParameter("baseColorFactor", color.red, color.green, color.blue, strength)
        val at = turned((lamp - model.bounds.center) * model.scale, pose.yaw) + eye * GLOW_AHEAD
        Matrix.setIdentityM(glowMatrix, 0)
        Matrix.translateM(glowMatrix, 0, at.x, at.y, at.z)
        Matrix.rotateM(glowMatrix, 0, -pose.pitch, 1f, 0f, 0f)
        Matrix.scaleM(glowMatrix, 0, GLOW_SIZE, GLOW_SIZE, GLOW_SIZE)
        engine.transformManager.let { it.setTransform(it.getInstance(glow.root), glowMatrix) }
    }

    /** The lamps themselves. */
    private fun light(body: Body, frame: HeroFrame) {
        val level = frame.lampLevel
        val core = frame.lamp.core
        for (lamp in body.lamps) lamp.setParameter("emissiveFactor", core.red * level, core.green * level, core.blue * level)
    }

    /** A small light where the front of the lens mirrors it to the viewer, however the model is turned. */
    private fun applyGlint(frame: HeroFrame, model: HeroModel, eye: Vec3) {
        val on = frame.glint > 0.01f
        if (on != hasGlint) {
            if (on) scene.addEntity(glint) else scene.remove(glint)
            hasGlint = on
        }
        if (!on) return
        val axis = turned(Vec3(0f, 0f, 1f), frame.pose.yaw)
        val view = eye * (1 / HeroFraming.DISTANCE)
        val lens = model.parts[HeroPart.Lens]?.let { turned((it.center - model.bounds.center) * model.scale, frame.pose.yaw) } ?: axis
        val position = lens + (axis * (2 * (axis dot view)) - view) * GLINT_DISTANCE
        val lights = engine.lightManager
        val instance = lights.getInstance(glint)
        lights.setPosition(instance, position.x, position.y, position.z)
        lights.setIntensityCandela(instance, GLINT_CANDELA * frame.glint)
    }

    fun destroy() {
        scene.indirectLight = null
        dropNext()
        bodies.values.forEach(Body::destroy)
        bodies.clear()
        shadows.forEach { loader.destroyAsset(it.asset) }
        loader.destroyAsset(glow)
        materials.destroyMaterials()
        materials.destroy()
        loader.destroy()
        engine.destroyIndirectLight(light)
        engine.destroyTexture(reflections)
        engine.destroyColorGrading(grading)
        for (entity in intArrayOf(key, glint)) {
            engine.lightManager.destroy(entity)
            EntityManager.get().destroy(entity)
        }
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }

    private companion object {
        const val NEAR = 1.0
        const val FAR = 20.0

        /** Of a row, whose cameras come from further off. */
        const val ROW_FAR = 32.0

        /** The one lamp's shadows, for the one in front to have all of their precision. They fade out before the neighbours. */
        const val SHADED_TO = 7.5f

        /**
         * The haze that makes the cameras of a row fade into the page, by how far they are from the viewer: it begins right behind the one
         * in front, and takes 43 % of its neighbours and 85 % of theirs. When the others leave it gets so dense that nothing is left of them.
         */
        const val HAZE_FROM = 6.15f
        const val HAZE = 0.4f
        const val HAZE_LEAVING = 3.4f

        /** One in front that turns reaches further back. */
        const val HAZE_BACKS_OFF = 0.4f

        /**
         * What becomes the colour of the page after Filament's tone curve, in a studio of [HAZE_STUDIO] lux: measured in its desktop viewer.
         * The brighter the studio, the brighter it makes the haze.
         */
        val HAZE_COLOR = floatArrayOf(0.0475f, 0.0505f, 0.0568f)
        const val HAZE_STUDIO = 10_200f

        // How far the parts give way, in widths of the model.
        const val LENS_WAY = 0.012f
        const val SCREEN_WAY = 0.006f
        const val SHUTTER_WAY = 0.011f

        /** What closes the lens: how far each turns around its pivot to be out of the way; see leaf() in tools/camera-model/kit/parts.py. */
        const val IRIS_TURN = -30f
        val LEAVES = Array(9) { "iris_$it" }

        /** Of the light around a lamp: its size and how far it is in front of the lamp, in units of the world. */
        const val GLOW_SIZE = 0.3f
        const val GLOW_AHEAD = 0.07f
        const val GLOW_STRENGTH = 0.95f

        const val SCREEN_GLOW = 1.1f
        const val ISO_GLOW = 0.7f
        const val GLINT_DISTANCE = 2f
        const val GLINT_CANDELA = 90_000f
    }
}

/** Filament's native side reads it, so it cannot be on the heap. */
private fun AssetManager.buffer(path: String): ByteBuffer = open(path).use { input ->
    val bytes = input.readBytes()
    ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
}
