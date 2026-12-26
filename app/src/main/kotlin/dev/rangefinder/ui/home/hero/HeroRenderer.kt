package dev.rangefinder.ui.home.hero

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
import dev.rangefinder.settings.LensHood
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.time.TimeSource

/** Surfaces of the model that the app puts a picture on, by the material they have in camera.glb. */
internal enum class HeroPicture(val node: String, val material: String) {
    RearScreen("rear_screen", "screen"),
    Iso("iso_window", "iso"),
}

/**
 * Draws the model into a [TextureView] with Filament, on a thread of its own: the main thread neither
 * waits for the engine to start nor for a frame. Nothing is drawn unless [submit] brings something new.
 *
 * Use from the main thread. The callbacks come there, too.
 *
 * @param onModel the model is loaded. Nothing is drawn before [frame] is called, whose [HeroFraming.model]
 *   says how it is to look.
 */
internal class HeroRenderer(
    private val assets: AssetManager,
    private val onModel: (HeroKit) -> Unit,
    private val onFirstFrame: () -> Unit,
    private val timing: (String) -> Unit,
) : TextureView.SurfaceTextureListener {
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

    // Of the main thread.
    private var released = false
    private var shown = false

    init {
        running++
        handler.post {
            val studio = try {
                Studio(assets)
            } catch (e: IOException) {
                return@post failed(e)
            } catch (e: RuntimeException) { // What Filament throws if there is no usable GPU.
                return@post failed(e)
            } catch (e: UnsatisfiedLinkError) {
                return@post failed(e)
            }
            this.studio = studio
            timing("hero: model loaded after ${created.elapsedNow().inWholeMilliseconds} ms")
            surface?.let { swapChain = studio.engine.createSwapChain(it, SwapChainFlags.CONFIG_TRANSPARENT) }
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            main.post {
                isUnavailable = false
                if (!released) onModel(studio.kit)
            }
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

    /** Ends everything, including the thread, once what was asked for so far is done. */
    fun release() {
        if (released) return
        released = true
        post {
            detach()
            studio?.destroy()
            studio = null
            main.post { running-- }
        }
        thread.quitSafely()
    }

    private fun post(block: () -> Unit): Boolean = handler.post(block)

    // --- The surface ---

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        post {
            detach()
            surfaceTexture = texture
            val new = Surface(texture).also { surface = it }
            viewWidth = width
            viewHeight = height
            swapChain = studio?.engine?.createSwapChain(new, SwapChainFlags.CONFIG_TRANSPARENT)
            redraw()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        post {
            viewWidth = width
            viewHeight = height
            redraw()
        }
    }

    /** False while the render thread may still draw into it, which then gives it up itself. */
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean = !post { if (surfaceTexture === texture) detach() }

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
        val began = System.nanoTime()
        studio.apply(latest ?: return, framing ?: return, viewWidth, viewHeight)
        if (!studio.renderer.beginFrame(chain, vsync)) {
            // The GPU is behind. This frame is as good as the next.
            schedule()
            return
        }
        studio.renderer.render(studio.view)
        studio.renderer.endFrame()
        pace.drew(began)
        if (extraFrames > 0) {
            extraFrames--
            schedule()
        }
    }

    /** Reports each movement once it is over, and shows that nothing is drawn in between. */
    private inner class Pace(private val timing: (String) -> Unit) {
        private var frames = 0
        private var first = 0L
        private var last = 0L
        private var working = 0L
        private val report = Runnable {
            timing("hero: at rest after $frames frames in ${(last - first) / 1_000_000} ms, ${working / 1000 / frames} us each on its thread")
            frames = 0
            working = 0
        }

        fun drew(began: Long) {
            if (frames++ == 0) first = began
            last = System.nanoTime()
            working += last - began
            handler.removeCallbacks(report)
            handler.postDelayed(report, 500)
        }
    }

    companion object {
        /**
         * How many there are, with those that are still being taken down on their thread. A screen waits for 0 before it
         * makes one: two engines at once take twice the memory, and slow each other down.
         */
        var running by mutableIntStateOf(0)
            private set

        /** The engine did not start the last time somebody tried. */
        var isUnavailable by mutableStateOf(false)
            private set
    }
}

/** The model, the light around it and the camera that looks at it. Belongs to one thread. */
private class Studio(assets: AssetManager) {
    val engine: Engine
    val renderer: Renderer
    val view: View
    val kit: HeroKit

    private val scene: Scene
    private val camera: Camera
    private val cameraEntity: Int
    private val materials: UbershaderProvider
    private val loader: AssetLoader
    private val asset: FilamentAsset
    private val shadow: FilamentAsset
    private val shadowLook: MaterialInstance?
    private val glow: FilamentAsset
    private val glowLook: MaterialInstance?
    private val light: IndirectLight
    private val reflections: Texture
    private val grading: ColorGrading
    private val key: Int
    private val glint: Int
    private var hasGlint = false
    private val hoods: Map<LensHood, Int>

    /** Those in the scene. All of them, as loaded. */
    private val shownHoods: MutableSet<LensHood>

    private val parts: Map<String, Node>
    private val lamps: List<MaterialInstance>
    private val frontLamp: Vec3?
    private val backLamp: Vec3?
    private val pictures: Map<HeroPicture, MaterialInstance>
    private val textures = HashMap<HeroPicture, Texture>()

    private class Node(val entity: Int, val rest: FloatArray)

    private val rootMatrix = FloatArray(16)
    private val nodeMatrix = FloatArray(16)
    private val shadowMatrix = FloatArray(16)
    private val shadowPlace = FloatArray(16)
    private val glowMatrix = FloatArray(16)
    private var lastLight: HeroLight? = null

    init {
        Filament.init()
        Gltfio.init()
        Utils.init()
        engine = Engine.create(Engine.Backend.OPENGL)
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
        asset = load(assets, "hero/camera.glb")
        shadow = load(assets, "hero/shadow.glb")
        shadowLook = pictureOf(shadow)
        glow = load(assets, "hero/glow.glb")
        glowLook = pictureOf(glow)

        hoods = LensHood.entries.mapNotNull { hood -> hood.node?.let(::find)?.let { hood to it } }.toMap()
        shownHoods = hoods.keys.toMutableSet()
        // The box of the whole file has every hood in it, whether it is on or not.
        val bounds = checkNotNull(boundsOf(asset.root, except = hoods.values)) { "Nothing in camera.glb" }
        val partBounds = HeroPart.entries.mapNotNull { part ->
            val entity = part.node?.let(::find) ?: return@mapNotNull null
            boundsOf(entity, except = hoods.values)?.let { part to it }
        }.toMap()
        kit = HeroKit(
            HeroModel(bounds, partBounds),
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

        key = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL).direction(0.55f, -0.75f, -0.62f).castShadows(true).build(engine, key)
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
        scene.addEntities(loaded.entities)
        return loaded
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

    /** What shadow.glb and glow.glb are drawn with: a picture whose colour and opacity can be set. They cast no shadow. */
    private fun pictureOf(asset: FilamentAsset): MaterialInstance? {
        val renderables = engine.renderableManager
        val instance = asset.renderableEntities.firstOrNull()?.let(renderables::getInstance) ?: return null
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

    fun show(picture: HeroPicture, bitmap: Bitmap) {
        val material = pictures[picture] ?: return
        val texture = Texture.Builder().width(bitmap.width).height(bitmap.height).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D).format(Texture.InternalFormat.SRGB8_A8).build(engine)
        TextureHelper.setBitmap(engine, texture, 0, bitmap)
        val sampler = TextureSampler(
            TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE,
        )
        material.setParameter("emissiveMap", texture, sampler)
        if (picture == HeroPicture.Iso) material.setParameter("emissiveFactor", ISO_GLOW, ISO_GLOW, ISO_GLOW)
        textures.put(picture, texture)?.let(engine::destroyTexture)
    }

    fun apply(frame: HeroFrame, framing: HeroFraming, width: Int, height: Int) {
        view.viewport = Viewport(0, 0, width, height)
        val model = framing.model
        putOn(model.look.hood)
        val pose = frame.pose
        val (left, right, bottom, top) = framing.frustum(pose.zoom, NEAR)
        camera.setProjection(Camera.Projection.PERSPECTIVE, left, right, bottom, top, NEAR, FAR)
        val eye = eyeDirection(pose.pitch) * HeroFraming.DISTANCE
        camera.lookAt(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble(), 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

        val center = model.bounds.center
        val size = model.scale * if (frame.pressed == HeroPart.Body) 1 - 0.025f * frame.press else 1f
        Matrix.setRotateM(rootMatrix, 0, pose.yaw, 0f, 1f, 0f)
        Matrix.scaleM(rootMatrix, 0, size, size, size)
        Matrix.translateM(rootMatrix, 0, -center.x, -center.y, -center.z)
        engine.transformManager.let { it.setTransform(it.getInstance(asset.root), rootMatrix) }
        Matrix.multiplyMM(shadowMatrix, 0, rootMatrix, 0, shadowPlace, 0)
        engine.transformManager.let { it.setTransform(it.getInstance(shadow.root), shadowMatrix) }
        shadowLook?.setParameter("baseColorFactor", 1f, 1f, 1f, framing.shadowOpacity(pose))

        fun pressOf(part: HeroPart) = if (frame.pressed == part) frame.press else 0f
        val unit = 2 * model.bounds.half.x
        place("lens") { Matrix.translateM(it, 0, 0f, 0f, -LENS_WAY * unit * pressOf(HeroPart.Lens)) }
        place("rear_screen") { Matrix.translateM(it, 0, 0f, 0f, SCREEN_WAY * unit * pressOf(HeroPart.RearScreen)) }
        val down = maxOf(pressOf(HeroPart.ShutterButton), frame.shutter)
        place("shutter_button") { Matrix.translateM(it, 0, 0f, -SHUTTER_WAY * unit * down, 0f) }
        place("dial_shutter") { Matrix.rotateM(it, 0, frame.shutterDial, 0f, 1f, 0f) }
        place("dial_ev") { Matrix.rotateM(it, 0, frame.exposureDial, 0f, 1f, 0f) }
        for (leaf in LEAVES) place(leaf) { Matrix.rotateM(it, 0, IRIS_TURN * frame.opening, 0f, 0f, 1f) }

        applyLight(HeroLight.at(frame.light))
        applyLamp(frame, model)
        pictures[HeroPicture.RearScreen]?.let {
            val glow = frame.screen * SCREEN_GLOW
            it.setParameter("emissiveFactor", glow, glow, glow)
        }
        applyGlint(frame, model, eye)
    }

    private fun putOn(new: LensHood) {
        for ((hood, entity) in hoods) {
            if (hood == new) {
                if (shownHoods.add(hood)) scene.addEntity(entity)
            } else if (shownHoods.remove(hood)) {
                scene.remove(entity)
            }
        }
    }

    private inline fun place(name: String, change: (FloatArray) -> Unit) {
        val node = parts[name] ?: return
        node.rest.copyInto(nodeMatrix)
        change(nodeMatrix)
        engine.transformManager.let { it.setTransform(it.getInstance(node.entity), nodeMatrix) }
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
    private fun applyLamp(frame: HeroFrame, model: HeroModel) {
        val level = frame.lampLevel
        val core = frame.lamp.core
        for (lamp in lamps) lamp.setParameter("emissiveFactor", core.red * level, core.green * level, core.blue * level)
        val pose = frame.pose
        val eye = eyeDirection(pose.pitch)
        val front = turned(Vec3(0f, 0f, 1f), pose.yaw) dot eye
        val lamp = (if (front > 0) frontLamp else backLamp) ?: return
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
        loader.destroyAsset(asset)
        loader.destroyAsset(shadow)
        loader.destroyAsset(glow)
        materials.destroyMaterials()
        materials.destroy()
        loader.destroy()
        textures.values.forEach(engine::destroyTexture)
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

        // How far the parts give way, in widths of the model.
        const val LENS_WAY = 0.012f
        const val SCREEN_WAY = 0.006f
        const val SHUTTER_WAY = 0.011f

        /** What closes the lens: how far each turns around its pivot to be out of the way; see build_camera.py. */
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
