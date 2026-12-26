package dev.rangefinder.ui.home.hero

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.util.lerp
import dev.rangefinder.settings.CameraLook
import dev.rangefinder.settings.LensHood
import dev.rangefinder.ui.common.RosterCamera
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin

/** Parts of the model that do something. [node] is their name in the camera's file; see tools/camera-model. */
internal enum class HeroPart(val node: String?) {
    Lens("lens"),
    ShutterButton("shutter_button"),
    RearScreen("rear_screen"),

    /** Everything else. */
    Body(null),
}

/** A point or a size in the model's world: X to the right, Y up, Z towards the viewer. */
internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(f: Float) = Vec3(x * f, y * f, z * f)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
}

/** A box around something, along the axes. */
internal data class Bounds(val center: Vec3, val half: Vec3) {
    /** The box around both. */
    operator fun plus(o: Bounds): Bounds {
        val (a, b) = center - half to o.center - o.half
        val (c, d) = center + half to o.center + o.half
        val low = Vec3(min(a.x, b.x), min(a.y, b.y), min(a.z, b.z))
        val high = Vec3(max(c.x, d.x), max(c.y, d.y), max(c.z, d.z))
        return Bounds((low + high) * 0.5f, (high - low) * 0.5f)
    }
}

/**
 * The size of the model and where its parts are, both in the units of its file.
 *
 * @param hood where the lens hood of the [look] is; null if there is none on it. It is not one of the
 *   [parts], but counts as the lens.
 * @param camera whose model it is.
 * @param foot what the shadow is made for: the camera without a hood.
 * @param hasOwnShadow whether the shadow is one from its own file, rather than the shared one stretched to [foot].
 */
internal data class HeroModel(
    val bounds: Bounds,
    val parts: Map<HeroPart, Bounds>,
    val look: CameraLook = CameraLook(),
    val hood: Bounds? = null,
    val camera: RosterCamera = RosterCamera.X100V,
    val foot: Bounds = bounds,
    val hasOwnShadow: Boolean = false,
) {
    /** The app shows every model at the same width, whatever units its file is in. */
    val scale get() = MODEL_WIDTH / (2 * bounds.half.x)
}

/** What the file of a camera holds: the camera itself, and what can be put on it. */
internal class HeroKit(val bare: HeroModel, private val hoods: Map<LensHood, Bounds>) {
    val camera get() = bare.camera

    /** The camera as in [look]. What the file does not have is left out. */
    fun model(look: CameraLook): HeroModel {
        val hood = hoods[look.hood] ?: return bare
        return bare.copy(bounds = bare.bounds + hood, look = look, hood = hood)
    }
}

/** The name of its node in the camera's file. */
internal val LensHood.node: String?
    get() = when (this) {
        LensHood.None -> null
        LensHood.Round -> "hood_round"
        LensHood.Vented -> "hood_lhx100"
        LensHood.Slotted -> "hood_slotted"
    }

/** How the model is turned, in degrees, and how close it is. */
internal data class HeroPose(
    /** To the right around its vertical axis, as a finger moving right turns it. */
    val yaw: Float,
    /** How far from above the viewer looks at it. */
    val pitch: Float,
    /** Of the size at which it fits its space: by how far away it stands, and by the fingers. */
    val zoom: Float = 1f,
)

/**
 * Where the model is within a view: it fills [region] as well as it can, whichever way it is turned.
 * The view is larger, so that the model is not cut off when it is zoomed in, and so that its shadow has
 * faded to nothing before the view ends: that limits the size of the model as well. The renderer and the
 * search for the part under a finger both go by this, so they cannot disagree.
 */
internal class HeroFraming(val width: Float, val height: Float, val region: Rect, val model: HeroModel) {
    private val size = model.bounds.half * (2 * model.scale)

    /** Points around the end of the shadow on the ground, where nothing is left of it. */
    private val shadowEdge: List<Vec3> = (0 until EDGE_POINTS).map { point ->
        val angle = 2 * PI * point / EDGE_POINTS
        // Rectangles with round corners, like the picture of the shadow. That was made for an X100V and is stretched to the
        // footprint, so a camera that is deeper for its width has more of it in front and behind. One made for the camera has not.
        val deeper = if (model.hasOwnShadow) 1f else model.foot.half.z / model.foot.half.x / SHADOW_DEPTH
        val x = cos(angle).toFloat()
        val z = sin(angle).toFloat()
        fun end(half: Float, way: Float, stretch: Float) =
            way * (CORNER + SHADOW_REACH) * stretch + (half - CORNER * stretch) * (if (abs(way) < 1e-3f) 0f else sign(way))
        Vec3(end(size.x / 2, x, 1f), -size.y / 2, end(size.z / 2, z, deeper))
    }

    /** How large one unit of the world is on screen, at the distance of the model's middle. */
    val pixelsPerUnit: Float = run {
        val seen = Math.toRadians(FITTED_PITCH.toDouble()).toFloat()
        val tall = (size.y * cos(seen) + size.z * sin(seen)) * PERSPECTIVE_ROOM
        val wide = hypot(size.x, size.z) * MARGIN
        // The furthest the shadow gets from the middle of the region: to the sides seen from low down, and down from high up.
        val beside = turns { v -> abs(v.x) / depth(v, PITCH_RANGE.start) }
        val below = turns { v -> -(v dot upDirection(PITCH_RANGE.endInclusive)) / depth(v, PITCH_RANGE.endInclusive) } - LIFT
        val shadow = min(width / 2 / beside, (height - region.center.y) / below) / SHADOW_ROOM
        minOf(region.height / (tall * MARGIN), region.width / wide, shadow)
    }

    /** How a row of cameras is seen in the same space: as if there was an X100V in the middle, whichever it is. */
    private val ofRow by lazy { HeroFraming(width, height, region, X100V) }

    /** Half of what the view shows of a row from side to side at the distance of its middle, in units of the world. */
    val halfOfRow get() = width / 2 / pixelsPerUnitOfRow

    /** On screen, at the distance of the middle of a row. */
    val pixelsPerUnitOfRow get() = ofRow.pixelsPerUnit * SetupStage.Intro.size

    /**
     * How [model] stands in a row: all of them on the same ground, and as large to each other as they are in life, by their files, which
     * are in metres. Only one too tall for the space is smaller.
     *
     * @param spread 1 for in a row, 0 for alone, and in between on the way.
     * @return its scale, and how far above the middle of the view it is, in units of the world.
     */
    fun inRow(model: HeroModel, spread: Float): Pair<Float, Float> {
        val tallest = region.height / pixelsPerUnitOfRow / PERSPECTIVE_ROOM
        val scale = lerp(model.scale, min(X100V.scale, tallest / (2 * model.foot.half.y)), spread)
        val foot = (model.foot.center.y - model.foot.half.y - model.bounds.center.y) * scale
        return scale to spread * (-X100V.bounds.half.y * X100V.scale - foot)
    }

    /**
     * How much of the shadow to show. All of it in any pose in which the model has the size it stands at. With
     * fingers bringing the model closer the shadow would reach the lower end of the view, and be cut off there:
     * it fades as a whole before it does. The ends to the left and right are those of the screen.
     */
    fun shadowOpacity(pose: HeroPose): Float {
        val lowest = shadowEdge.maxOf { project(turned(it, pose.yaw), pose).y }
        return (1 + (height - lowest) / (SHADOW_FADE * pixelsPerUnit)).coerceIn(0f, 1f)
    }

    /** The largest [value] of any point of the shadow's end, whichever way the model is turned. */
    private inline fun turns(value: (Vec3) -> Float): Float =
        (0 until 360 step 5).maxOf { yaw -> shadowEdge.maxOf { value(turned(it, yaw.toFloat())) } }

    /** Of the model. A little high, as the end of the body that is turned to the viewer reaches further down. */
    private val center = region.center - Offset(0f, LIFT * pixelsPerUnit)

    /**
     * What the viewer sees at distance [near]: left, right, bottom, top. For an off-centre projection.
     *
     * @param spread as in [inRow].
     */
    fun frustum(zoom: Float, near: Double, spread: Float = 0f): DoubleArray {
        val pixelsPerUnit = if (spread == 0f) pixelsPerUnit else lerp(pixelsPerUnit, ofRow.pixelsPerUnit, spread)
        val center = if (spread == 0f) center else lerp(center, ofRow.center, spread)
        val unit = near / (DISTANCE * pixelsPerUnit * zoom)
        return doubleArrayOf(-center.x * unit, (width - center.x) * unit, -(height - center.y) * unit, center.y * unit)
    }

    /** Where [world] is on screen. */
    fun project(world: Vec3, pose: HeroPose): Offset {
        val size = pixelsPerUnit * pose.zoom / depth(world, pose.pitch)
        return Offset(center.x + world.x * size, center.y - (world dot upDirection(pose.pitch)) * size)
    }

    /** How many degrees the model turns for a finger's way of one pixel, for its surface to stay with the finger. */
    fun degreesPerPixel(zoom: Float): Float =
        Math.toDegrees(1.0 / (pixelsPerUnit * zoom * surfaceRadius)).toFloat()

    /** Between the front of the lens and the ends of the body. */
    private val surfaceRadius = (model.foot.half.x + model.foot.half.z) / 2 * model.scale

    companion object {
        /** Seen from this far above the model just fits. From higher up it stands smaller anyway: see [HeroStage]. */
        private const val FITTED_PITCH = 13f

        /** From the viewer's eye to the middle of the model. */
        const val DISTANCE = 5.4f
        private const val MARGIN = 1.04f

        /** What is closer than the middle looks larger. */
        private const val PERSPECTIVE_ROOM = 1.12f
        private const val LIFT = 0.045f

        /** How far past the model's footprint its shadow reaches: SHADOW_REACH in tools/camera-model/kit/gltf.py. */
        private const val SHADOW_REACH = 0.166f
        private const val CORNER = 0.12f

        /** Of the footprint the picture of the shadow was made for: how deep it is for its width. */
        private const val SHADOW_DEPTH = 0.427f
        private const val EDGE_POINTS = 24
        private const val SHADOW_FADE = 0.12f

        /** The angles and points in between those that are tried. */
        private const val SHADOW_ROOM = 1.02f

        /** The size of an X100V, in metres, for others to stand next to. */
        private val X100V = HeroModel(Bounds(Vec3(0f, 0.0373f, 0.0075f), Vec3(0.0684f, 0.0375f, 0.0292f)), emptyMap())
    }
}

/** From the middle of the model to the viewer. */
internal fun eyeDirection(pitch: Float): Vec3 {
    val angle = Math.toRadians(pitch.toDouble())
    return Vec3(0f, sin(angle).toFloat(), cos(angle).toFloat())
}

/** Upwards on screen. */
private fun upDirection(pitch: Float): Vec3 = eyeDirection(pitch).let { Vec3(0f, it.z, -it.y) }

/** How far [world] is from the viewer, compared to the middle of the model. */
private fun depth(world: Vec3, pitch: Float): Float = 1 - (world dot eyeDirection(pitch)) / HeroFraming.DISTANCE

/** Turns [v] around the vertical axis. */
internal fun turned(v: Vec3, yaw: Float): Vec3 {
    val angle = Math.toRadians(yaw.toDouble())
    val c = cos(angle).toFloat()
    val s = sin(angle).toFloat()
    return Vec3(v.x * c + v.z * s, v.y, -v.x * s + v.z * c)
}

/**
 * The part of the model at [position], or null beside it. By the boxes around the parts rather than
 * by asking the renderer, which would only answer a frame or two later. Parts smaller than a fingertip can be
 * touched within [reach] of their middle; where two overlap, the one whose middle is closer wins.
 */
internal fun partAt(position: Offset, model: HeroModel, framing: HeroFraming, pose: HeroPose, reach: Float): HeroPart? {
    val eye = eyeDirection(pose.pitch)
    fun Bounds.onScreen(): Rect {
        val corners = corners().map { framing.project(turned((it - model.bounds.center) * model.scale, pose.yaw), pose) }
        return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }

    val touchable = model.parts.toList() + listOfNotNull(model.hood?.let { HeroPart.Lens to it })
    val hit = touchable.mapNotNull { (part, bounds) ->
        val outward = part.outward
        if (outward != null && (turned(outward, pose.yaw) dot eye) < FACING_AWAY) return@mapNotNull null
        val box = bounds.onScreen()
        val away = position - box.center
        // An ellipse: the corners of the box around a round part are not part of it.
        val x = away.x / max(box.width / 2, reach)
        val y = away.y / max(box.height / 2, reach)
        val isSquare = part == HeroPart.RearScreen || (bounds === model.hood && model.look.hood == LensHood.Slotted)
        val inside = if (isSquare) max(abs(x), abs(y)) else hypot(x, y)
        if (inside <= 1f) part to inside else null
    }.minByOrNull { it.second }?.first
    return hit ?: HeroPart.Body.takeIf { model.bounds.onScreen().contains(position) }
}

/** Where a part looks: seen from behind it cannot be touched. Null if it can from everywhere. */
private val HeroPart.outward
    get() = when (this) {
        HeroPart.Lens, HeroPart.Body -> Vec3(0f, 0f, 1f)
        HeroPart.RearScreen -> Vec3(0f, 0f, -1f)
        // It stands out of the top plate.
        HeroPart.ShutterButton -> null
    }

private fun Bounds.corners(): List<Vec3> = buildList {
    for (x in SIDES) for (y in SIDES) for (z in SIDES) add(center + Vec3(half.x * x, half.y * y, half.z * z))
}

/** The angle that looks like [target] and is closest to [current], so that the model turns the short way round. */
internal fun nearestTurn(current: Float, target: Float): Float = target + 360 * round((current - target) / 360)

private val SIDES = floatArrayOf(-1f, 1f)

/** In units of the world. */
internal const val MODEL_WIDTH = 1.28f

/** About 80 degrees from the viewer a part is too narrow to aim at. */
private const val FACING_AWAY = 0.17f

/** Never from below, and not from straight above, where it stops looking like a camera. */
internal val PITCH_RANGE = 1f..62f
internal val ZOOM_RANGE = 0.9f..1.7f
