package dev.latent.ui.home.hero

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.lerp
import dev.latent.camera.RemoteSetting
import dev.latent.camera.SettingId
import dev.latent.camera.SettingOption
import dev.latent.settings.CameraLook
import dev.latent.settings.LensHood
import dev.latent.ui.common.RosterCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin

class HeroTest {
    /** Roughly what x100v.glb holds, in metres. */
    private val model = HeroModel(
        Bounds(Vec3(0f, 0.0373f, 0.0075f), Vec3(0.0684f, 0.0375f, 0.0292f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.011f, 0.0305f, 0.026f), Vec3(0.0317f, 0.0291f, 0.0107f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0426f, 0.073f, 0.0115f), Vec3(0.0038f, 0.0018f, 0.0037f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0185f, 0.0287f, -0.0164f), Vec3(0.0408f, 0.0262f, 0.0003f)),
        ),
    )
    private val kit = HeroKit(
        model,
        mapOf(
            LensHood.Round to Bounds(Vec3(0.011f, 0.0305f, 0.0464f), Vec3(0.0284f, 0.0284f, 0.0136f)),
            LensHood.Vented to Bounds(Vec3(0.011f, 0.0305f, 0.0418f), Vec3(0.0325f, 0.0325f, 0.009f)),
            LensHood.Slotted to Bounds(Vec3(0.011f, 0.0305f, 0.0429f), Vec3(0.0306f, 0.0276f, 0.0101f)),
        ),
    )
    private fun hooded(hood: LensHood) = kit.model(CameraLook(hood))

    /** x100vi.glb: 0.5 mm deeper behind, and 1.5 mm in front, with all that is on the lens. */
    private val x100vi = HeroKit(
        HeroModel(
            Bounds(Vec3(0f, 0.0373f, 0.0082f), Vec3(0.0684f, 0.0375f, 0.0302f)),
            model.parts + (HeroPart.Lens to Bounds(Vec3(0.011f, 0.0305f, 0.0269f), Vec3(0.0317f, 0.0291f, 0.0115f))),
            camera = RosterCamera.X100VI,
        ),
        (LensHood.entries - LensHood.None).associateWith { hood ->
            checkNotNull(hooded(hood).hood).let { it.copy(center = it.center + Vec3(0f, 0f, 0.0015f)) }
        },
    )

    /** xt5.glb: with a zoom on it, which the shared shadow does not fit. */
    private val xt5 = HeroModel(
        Bounds(Vec3(0f, 0.0453f, 0.0311f), Vec3(0.0701f, 0.0458f, 0.0626f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0128f, 0.0348f, 0.058f), Vec3(0.0327f, 0.032f, 0.0357f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0404f, 0.076f, 0.0175f), Vec3(0.0038f, 0.0018f, 0.0038f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0185f, 0.0285f, -0.0184f), Vec3(0.0418f, 0.0276f, 0.0012f)),
        ),
        camera = RosterCamera.XT5,
        hasOwnShadow = true,
    )

    /** xt4.glb: a wider and taller one with the same zoom. */
    private val xt4 = HeroModel(
        Bounds(Vec3(0f, 0.0465f, 0.0312f), Vec3(0.0726f, 0.0469f, 0.0623f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0132f, 0.0373f, 0.0578f), Vec3(0.0327f, 0.032f, 0.0357f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0403f, 0.0776f, 0.0151f), Vec3(0.0037f, 0.0026f, 0.0037f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0169f, 0.0318f, -0.0185f), Vec3(0.0406f, 0.0269f, 0.0011f)),
        ),
        camera = RosterCamera.XT4,
        hasOwnShadow = true,
    )

    /** xt3.glb: narrower than the X-T4, with a smaller grip. */
    private val xt3 = HeroModel(
        Bounds(Vec3(0f, 0.0462f, 0.0313f), Vec3(0.0713f, 0.0469f, 0.0605f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0136f, 0.0371f, 0.0561f), Vec3(0.0327f, 0.032f, 0.0357f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.039f, 0.078f, 0.0135f), Vec3(0.0037f, 0.0026f, 0.0037f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0187f, 0.0293f, -0.0174f), Vec3(0.0426f, 0.0283f, 0.0018f)),
        ),
        camera = RosterCamera.XT3,
        hasOwnShadow = true,
    )

    /** xt30.glb: the smallest body with a finder in the middle, and a short lens. */
    private val xt30 = HeroModel(
        Bounds(Vec3(0f, 0.0416f, 0.0202f), Vec3(0.0644f, 0.0421f, 0.0441f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0079f, 0.0325f, 0.0422f), Vec3(0.0313f, 0.0313f, 0.0221f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0373f, 0.0742f, 0.0082f), Vec3(0.0033f, 0.0016f, 0.0033f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0125f, 0.027f, -0.0143f), Vec3(0.041f, 0.026f, 0.0033f)),
        ),
        camera = RosterCamera.XT30,
        hasOwnShadow = true,
    )

    /** xs10.glb: a deep grip, and the shutter button in front of it. */
    private val xs10 = HeroModel(
        Bounds(Vec3(0.0009f, 0.0421f, 0.0347f), Vec3(0.0668f, 0.0426f, 0.0578f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0156f, 0.0332f, 0.0568f), Vec3(0.0327f, 0.032f, 0.0357f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0394f, 0.069f, 0.0296f), Vec3(0.0041f, 0.0019f, 0.0042f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0122f, 0.0269f, -0.0133f), Vec3(0.041f, 0.0261f, 0.0033f)),
        ),
        camera = RosterCamera.XS10,
        hasOwnShadow = true,
    )

    /** xe4.glb: flat, with a pancake lens. */
    private val xe4 = HeroModel(
        Bounds(Vec3(0f, 0.0362f, 0.0154f), Vec3(0.0646f, 0.0367f, 0.0346f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0088f, 0.0323f, 0.035f), Vec3(0.0315f, 0.0308f, 0.015f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0394f, 0.0706f, 0.0091f), Vec3(0.0041f, 0.0017f, 0.0041f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0153f, 0.0293f, -0.0141f), Vec3(0.0403f, 0.0253f, 0.0023f)),
        ),
        camera = RosterCamera.XE4,
        hasOwnShadow = true,
    )

    /** gfx100s.glb: the largest, with a lens as deep as the camera. */
    private val gfx100s = HeroModel(
        Bounds(Vec3(0.0026f, 0.0526f, 0.0456f), Vec3(0.0775f, 0.0526f, 0.0864f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0201f, 0.047f, 0.0821f), Vec3(0.047f, 0.047f, 0.05f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0478f, 0.0864f, 0.0369f), Vec3(0.005f, 0.0037f, 0.0048f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0246f, 0.0364f, -0.0213f), Vec3(0.042f, 0.0349f, 0.0027f)),
        ),
        camera = RosterCamera.GFX100S,
        hasOwnShadow = true,
    )

    /** gfx50s2.glb: the same body with a shorter lens. */
    private val gfx50s2 = HeroModel(
        Bounds(Vec3(0.0026f, 0.052f, 0.033f), Vec3(0.0775f, 0.0523f, 0.0738f)),
        mapOf(
            HeroPart.Lens to Bounds(Vec3(0.0201f, 0.046f, 0.0695f), Vec3(0.0423f, 0.0423f, 0.0374f)),
            HeroPart.ShutterButton to Bounds(Vec3(-0.0478f, 0.0854f, 0.0369f), Vec3(0.005f, 0.0037f, 0.0048f)),
            HeroPart.RearScreen to Bounds(Vec3(0.0246f, 0.0354f, -0.0213f), Vec3(0.042f, 0.0349f, 0.0027f)),
        ),
        camera = RosterCamera.GFX50S2,
        hasOwnShadow = true,
    )

    private val body = Bounds(Vec3(0f, 0.0373f, -0.0003f), Vec3(0.0684f, 0.0375f, 0.0214f))
    /** What CameraHero makes of Home on a phone of 411 by 915 dp. */
    private val region = Rect(WIDTH * 0.1f, 196f, WIDTH * 0.9f, HEIGHT - 252f)
    private val framing = HeroFraming(WIDTH, HEIGHT, region, model)
    private val rest = HeroStage.Connected.rest
    private val reach = 84f

    private val HeroStand.rest get() = HeroPose(yaw, pitch, size)

    private fun screen(part: HeroPart, pose: HeroPose): Offset =
        framing.project(turned((model.parts.getValue(part).center - model.bounds.center) * model.scale, pose.yaw), pose)

    private fun at(position: Offset, pose: HeroPose) = partAt(position, model, framing, pose, reach)

    /** The boxes around the solid parts: the one around all of them has empty corners at the front. */
    private fun corners(model: HeroModel, framing: HeroFraming, pose: HeroPose): List<Offset> =
        listOfNotNull(body, model.parts.getValue(HeroPart.Lens), model.hood).flatMap { part ->
            listOf(-1, 1).flatMap { x -> listOf(-1, 1).flatMap { y -> listOf(-1, 1).map { z -> Vec3(part.half.x * x, part.half.y * y, part.half.z * z) } } }
                .map { framing.project(turned((part.center + it - model.bounds.center) * model.scale, pose.yaw), pose) }
        }

    @Test
    fun `a view too low for the model shows none`() {
        val view = HeroViewState().also {
            it.top = 56
            it.bottom = 72
            it.look = CameraLook()
            it.begin(HeroFigure(RosterCamera.X100V), kit)
        }
        view.size = IntSize(1000, 1000)
        assertNotNull(view.framing)
        view.size = IntSize(1000, 128)
        assertNull(view.framing)
    }

    @Test
    fun `the model hardly leaves its region whichever way it is turned, with any hood or none`() {
        for (model in listOf(kit, x100vi).flatMap { kit -> LensHood.entries.map { kit.model(CameraLook(it)) } }) {
            val framing = HeroFraming(WIDTH, HEIGHT, region, model)
            fun check(pose: HeroPose, room: Float) = corners(model, framing, pose).forEach { point ->
                assertTrue("$point at $pose", point.x in region.left - room..region.right + room)
                assertTrue("$point at $pose", point.y in region.top - room..region.bottom + room)
            }
            for (stage in HeroStand.all) {
                check(stage.rest, 30f)
                // A corner that sweeps past the line of text below is fine, one that stays there is not.
                for (yaw in 0..360 step 15) check(stage.rest.copy(yaw = yaw.toFloat()), 60f)
            }
            // The way from one stage to the next, on which everything arrives at the same time.
            for ((from, to) in HeroStage.entries.zipWithNext()) for (step in 0..10) {
                val t = step / 10f
                check(HeroPose(lerp(from.yaw, to.yaw, t), lerp(from.pitch, to.pitch, t), lerp(from.size, to.size, t)), 30f)
            }
            // Between the steps of pairing, and back: any may follow any other, as each of them can fail.
            for (from in SetupStage.entries) for (to in SetupStage.entries) for (step in 0..10) {
                val t = step / 10f
                val yaw = lerp(from.yaw, nearestTurn(from.yaw, to.yaw), t)
                check(HeroPose(yaw, lerp(from.pitch, to.pitch, t), lerp(from.size, to.size, t)), 60f)
            }
        }
    }

    /** Where the picture of the shadow ends: a rectangle with round corners, 18 mm past the footprint of 0.036 m corners. */
    private fun shadowEnd(model: HeroModel, framing: HeroFraming, pose: HeroPose): List<Offset> {
        val reach = 0.018f
        val corner = 0.013f + reach
        val half = model.bounds.half
        val ground = -half.y
        return (0 until 72).map { step ->
            val angle = Math.toRadians(step * 5.0)
            val (x, z) = cos(angle).toFloat() to sin(angle).toFloat()
            val end = Vec3(
                x * corner + sign(x) * (half.x + reach - corner), ground, z * corner + sign(z) * (half.z + reach - corner),
            )
            framing.project(turned(end * model.scale, pose.yaw), pose)
        }
    }

    @Test
    fun `the shadow is gone before the view ends, whichever way the model is turned`() {
        for (hood in LensHood.entries) for ((width, height) in listOf(WIDTH to HEIGHT, 1080f to 912f, 2100f to 1834f, 700f to 1200f)) {
            val model = hooded(hood)
            val space = Rect(width * 0.1f, 196f, width * 0.9f, height - 252f)
            val framing = HeroFraming(width, height, space, model)
            for (size in HeroStand.all.map { it.size }.distinct()) for (yaw in 0..355 step 5) for (pitch in listOf(1, 4, 7, 12, 17, 24, 40, 62)) {
                val pose = HeroPose(yaw.toFloat(), pitch.toFloat(), size)
                val where = "$hood in $width x $height at $pose"
                val end = shadowEnd(model, framing, pose)
                assertTrue("left, $where", end.minOf { it.x } >= 0)
                assertTrue("right, $where", end.maxOf { it.x } <= width)
                assertTrue("below, $where", end.maxOf { it.y } <= height)
                assertEquals("all of it, $where", 1f, framing.shadowOpacity(pose), 0f)
            }
        }
    }

    /** The X100VI, the X-E4 with its flat lens, the X-T5, the X-T4 and the X-T3 with their zoom, and a GFX with a long lens. */
    private val others = listOf(
        x100vi.bare,
        xe4, xt5, xt4, xt3, xt30, xs10, gfx100s, gfx50s2,
        other(RosterCamera.GFX100S, 0.150f, 0.104f, 0.180f),
    )

    private fun other(camera: RosterCamera, width: Float, height: Float, depth: Float) =
        HeroModel(Bounds(Vec3(0f, height / 2, depth / 4), Vec3(width / 2, height / 2, depth / 2)), emptyMap(), camera = camera)

    @Test
    fun `cameras of any shape stay in their view, with the whole of their shadow`() {
        for (model in others) {
            val framing = HeroFraming(WIDTH, HEIGHT, region, model)
            // The picture of the shadow reaches 18 mm past a footprint of 137 by 58 mm, and is stretched to this one. One of its own is not.
            val across = model.bounds.half.x / 0.0684f
            val along = if (model.hasOwnShadow) across else model.bounds.half.z / 0.0292f
            for (stand in HeroStand.all) for (yaw in 0..355 step 5) for (pitch in listOf(1f, stand.pitch, 24f, 62f)) {
                val pose = HeroPose(yaw.toFloat(), pitch, stand.size)
                assertEquals("${model.camera} at $pose", 1f, framing.shadowOpacity(pose), 0f)
                for (step in 0 until 72) {
                    val angle = Math.toRadians(step * 5.0)
                    val (x, z) = cos(angle).toFloat() to sin(angle).toFloat()
                    val end = Vec3(
                        x * 0.031f * across + sign(x) * (model.bounds.half.x - 0.013f * across), -model.bounds.half.y,
                        z * 0.031f * along + sign(z) * (model.bounds.half.z - 0.013f * along),
                    )
                    val point = framing.project(turned(end * model.scale, pose.yaw), pose)
                    assertTrue("${model.camera}: shadow at $point, $pose", point.x in 0f..WIDTH && point.y <= HEIGHT)
                }
            }
        }
    }

    @Test
    fun `a deep camera with a shadow of its own is shown larger than with the shared one`() {
        val shared = HeroFraming(WIDTH, HEIGHT, region, xt5.copy(hasOwnShadow = false))
        assertTrue(HeroFraming(WIDTH, HEIGHT, region, xt5).pixelsPerUnit > shared.pixelsPerUnit)
    }

    @Test
    fun `in a row cameras are as large to each other as in life, and stand on the same ground`() {
        val (own, middle) = framing.inRow(model, 1f)
        assertEquals("the one a single camera has", model.scale, own, 0.01f)
        assertEquals(0f, middle, 0.01f)
        assertEquals(model.scale to 0f, framing.inRow(model, 0f))
        for (other in others) {
            // Whoever leads the row, it looks the same.
            val led = HeroFraming(WIDTH, HEIGHT, region, other)
            val (scale, up) = led.inRow(other, 1f)
            assertEquals("${other.camera}", own, scale, 0.01f)
            assertEquals("${other.camera}", middle - model.bounds.half.y * own, up - other.bounds.half.y * scale, 0.01f)
            assertEquals(framing.pixelsPerUnitOfRow, led.pixelsPerUnitOfRow, 0f)
            for ((a, b) in framing.frustum(0.76f, 1.0, 1f).zip(led.frustum(0.76f, 1.0, 1f).toList())) assertEquals(a, b, 1e-6)
            assertEquals("alone as ever", other.scale to 0f, led.inRow(other, 0f))
        }
    }

    @Test
    fun `no camera of a row is cut off above or below, and the next one begins to show at the edge`() {
        val (left, right, bottom, top) = framing.frustum(SetupStage.Intro.size, 1.0, 1f)
        val reach = RowLayout.reach(framing.halfOfRow)
        assertTrue("$reach: the neighbours, and none past them at rest", reach > 1.2f && reach < 2f)
        for (model in others + this.model) for (step in -26..26) for (presence in listOf(0f, 0.5f, 1f)) {
            val place = RowLayout.place(step / 10f, presence)
            val (scale, up) = framing.inRow(model, 1f)
            val eye = eyeDirection(SetupStage.Intro.pitch)
            for (corner in listOf(-1, 1).flatMap { x -> listOf(-1, 1).flatMap { y -> listOf(-1, 1).map { z -> Vec3(model.bounds.half.x * x, model.bounds.half.y * y, model.bounds.half.z * z) } } }) {
                val at = turned(corner * scale, SetupStage.Intro.yaw + place.turn) + Vec3(place.x, up, -place.back)
                val depth = HeroFraming.DISTANCE - (at dot eye)
                val y = (at dot Vec3(0f, eye.z, -eye.y)) / depth
                assertTrue("${model.camera} at $step: $y", y < top && y > bottom)
                val x = at.x / depth
                if (abs(step / 10f) >= reach && presence == 1f && model === this.model) assertTrue("gone at $step", x < left || x > right)
            }
        }
    }

    @Test
    fun `a shadow that fingers push past the lower end has faded before it gets there`() {
        val pose = HeroPose(75f, PITCH_RANGE.endInclusive, ZOOM_RANGE.endInclusive)
        assertTrue(shadowEnd(model, framing, pose).maxOf { it.y } > HEIGHT)
        assertEquals(0f, framing.shadowOpacity(pose), 0f)
    }

    @Test
    fun `the model comes closer with the connection, and fills its region in the end`() {
        fun height(pose: HeroPose) = corners(model, framing, pose).let { all -> all.maxOf { it.y } - all.minOf { it.y } }
        fun width(pose: HeroPose) = corners(model, framing, pose).let { all -> all.maxOf { it.x } - all.minOf { it.x } }
        val connected = HeroStage.Connected.rest
        // On a phone the width is what limits it.
        assertTrue("${width(connected)} of ${region.width}", width(connected) > region.width * 0.8f)
        assertTrue(height(connected) < region.height)
        assertTrue(width(HeroStage.Away.rest) < width(connected) * 0.7f)
        assertEquals(HeroStage.entries.map { it.size }, HeroStage.entries.map { it.size }.sorted())
        assertEquals("none larger than its region", 1f, HeroStage.entries.maxOf { it.size }, 0f)
        for (stage in HeroStage.entries) assertTrue(stage.pitch in PITCH_RANGE)
    }

    @Test
    fun `each step of pairing shows what it talks about`() {
        fun faces(stage: SetupStage, way: Float) = turned(Vec3(0f, 0f, way), stage.yaw) dot eyeDirection(stage.pitch)
        assertTrue("the rear screen, almost straight on", faces(SetupStage.Prepare, -1f) > 0.9f)
        for (stage in listOf(SetupStage.Intro, SetupStage.Searching, SetupStage.Found, SetupStage.Paired)) {
            assertTrue("$stage from the front", faces(stage, 1f) > 0.65f)
        }
        assertTrue(SetupStage.Intro.size < SetupStage.Prepare.size)
        assertTrue(SetupStage.Searching.size < SetupStage.Found.size && SetupStage.Found.size < SetupStage.Paired.size)
        assertEquals("none larger than its space", 1f, SetupStage.entries.maxOf { it.size }, 0f)
        for (stage in SetupStage.entries) assertTrue(stage.pitch in PITCH_RANGE)
    }

    @Test
    fun `the last step of pairing looks like Home when connected, and a blocked one like out of reach`() {
        fun look(stand: HeroStand) = listOf(stand.yaw, stand.pitch, stand.size, stand.light, stand.isOpen)
        assertEquals(look(HeroStage.Connected), look(SetupStage.Paired))
        assertEquals(heroLamp(HeroStage.Connected, null, transferring = false, blink = true), SetupStage.Paired.lamp)
        assertFalse(SetupStage.Paired.pulses)
        assertEquals(look(HeroStage.Away), look(SetupStage.Blocked))
        assertEquals(HeroLamp.Off, SetupStage.Blocked.lamp)
        assertEquals("saved by name", HeroStand.all.size, HeroStand.all.map { it.name }.toSet().size)
    }

    @Test
    fun `any hood is the lens, the square one right into its corners`() {
        for (type in LensHood.entries - LensHood.None) {
            val model = hooded(type)
            val framing = HeroFraming(WIDTH, HEIGHT, region, model)
            val hood = checkNotNull(model.hood)
            // Its front, close to the left edge: past the lens itself.
            val edge = hood.center + Vec3(-hood.half.x * 0.9f, 0f, hood.half.z)
            val position = framing.project(turned((edge - model.bounds.center) * model.scale, rest.yaw), rest)
            assertEquals(HeroPart.Lens, partAt(position, model, framing, rest, reach))
        }
        val hooded = hooded(LensHood.Slotted)
        val framing = HeroFraming(WIDTH, HEIGHT, region, hooded)
        val hood = checkNotNull(hooded.hood)
        val corner = hood.center + Vec3(-hood.half.x * 0.95f, -hood.half.y * 0.95f, hood.half.z)
        val position = framing.project(turned((corner - hooded.bounds.center) * hooded.scale, rest.yaw), rest)
        assertEquals(HeroPart.Lens, partAt(position, hooded, framing, rest, reach))
        assertEquals("the same place without it", HeroPart.Body, at(position, rest))
        val button = hooded.parts.getValue(HeroPart.ShutterButton).center
        val above = framing.project(turned((button - hooded.bounds.center) * hooded.scale, rest.yaw), rest)
        assertEquals(HeroPart.ShutterButton, partAt(above, hooded, framing, rest, reach))
    }

    @Test
    fun `a hood makes the model longer, and one that the file does not have is left out`() {
        assertEquals(model, kit.model(CameraLook()))
        val hooded = hooded(LensHood.Round)
        assertEquals("the back stays", model.bounds.center.z - model.bounds.half.z, hooded.bounds.center.z - hooded.bounds.half.z, 1e-5f)
        assertEquals(0.06f, hooded.bounds.center.z + hooded.bounds.half.z, 1e-5f)
        assertEquals("as wide, so as large", model.scale, hooded.scale, 1e-3f)
        assertEquals(model, HeroKit(model, emptyMap()).model(CameraLook(LensHood.Round)))
    }

    @Test
    fun `the projection of the renderer agrees with the one for the finger`() {
        val near = 0.5
        val (left, right, bottom, top) = framing.frustum(1.3f, near).toList()
        val pose = HeroPose(0f, 0f, 1.3f)
        val point = Vec3(0.3f, -0.2f, 0.4f)
        val depth = HeroFraming.DISTANCE - point.z
        val x = (point.x * near / depth - left) / (right - left) * framing.width
        val y = (top - point.y * near / depth) / (top - bottom) * framing.height
        val expected = framing.project(point, pose)
        assertEquals(expected.x, x.toFloat(), 0.1f)
        assertEquals(expected.y, y.toFloat(), 0.1f)
    }

    @Test
    fun `a finger finds the lens, the shutter button and the body from the front`() {
        assertEquals(HeroPart.Lens, at(screen(HeroPart.Lens, rest), rest))
        val button = screen(HeroPart.ShutterButton, rest)
        assertEquals(HeroPart.ShutterButton, at(button, rest))
        assertEquals("48 dp across", HeroPart.ShutterButton, at(button + Offset(-60f, 40f), rest))
        assertEquals(HeroPart.Body, at(region.center + Offset(360f, 60f), rest))
        assertNull(at(Offset(5f, 370f), rest))
    }

    @Test
    fun `the lens cannot be touched from behind, nor the screen from the front`() {
        val behind = HeroPose(180f, 13f)
        assertEquals(HeroPart.RearScreen, at(screen(HeroPart.RearScreen, behind), behind))
        assertTrue(at(screen(HeroPart.RearScreen, rest), rest) != HeroPart.RearScreen)
        assertTrue(at(screen(HeroPart.Lens, behind), behind) != HeroPart.Lens)
    }

    @Test
    fun `the surface under the finger moves as far as the finger`() {
        val front = Vec3(0f, 0f, 0.45f)
        val start = framing.project(front, HeroPose(0f, 0f))
        val end = framing.project(turned(front, framing.degreesPerPixel(1f) * 50), HeroPose(0f, 0f))
        assertEquals(50f, end.x - start.x, 6f)
    }

    @Test
    fun `it turns the short way round`() {
        assertEquals(696f, nearestTurn(700f, -24f), 0f)
        assertEquals(-24f, nearestTurn(100f, -24f), 0f)
        assertTrue(abs(nearestTurn(1234f, -60f) - 1234f) <= 180)
    }

    @Test
    fun `light grows with the connection`() {
        val levels = listOf(0f, 0.25f, 0.5f, 0.8f, 1f).map { HeroLight.at(it) }
        assertEquals(levels, levels.sortedBy { it.studio })
        assertEquals(HeroLight.at(1f), HeroLight.at(1.2f))
        assertEquals(HeroLight.at(0f), HeroLight.at(-0.1f))
    }

    @Test
    fun `dials point to the closest mark`() {
        assertEquals(0, shutterMark(null))
        assertEquals(0, shutterMark("something else"))
        assertEquals("one stop past A there is nothing", 2, shutterMark("1/4000"))
        assertEquals(6, shutterMark("1/250"))
        assertEquals(6, shutterMark("1/320"))
        assertEquals(7, shutterMark("1/125"))
        assertEquals(14, shutterMark("1 s"))
        assertEquals(15, shutterMark("4 s"))
        assertEquals(16, shutterMark("Bulb"))
        assertEquals(0, exposureMark(null))
        assertEquals(21, exposureMark("+0.3"))
        assertEquals(1, exposureMark("-0.3"))
        assertEquals(9, exposureMark("-3.0"))
        assertEquals(13, exposureMark("+3.0"))
        assertEquals("beyond the dial", 11, exposureMark("+4.7"))
    }

    @Test
    fun `dials stay neutral until Remote has seen the camera`() {
        assertEquals(HeroDials(), heroDials(emptyMap()))
        val iso = RemoteSetting(SettingId.Iso, SettingOption(1, "Auto (max 6400)"), emptyList())
        assertEquals("A", heroDials(mapOf(SettingId.Iso to iso)).iso)
    }

    @Test
    fun `the lamp at the front is in sight whenever it is lit, over any hood`() {
        val lamp = Vec3(-0.0098f, 0.068f, 0.0167f)
        val stages = listOf(HeroStage.Connecting, HeroStage.Connected, SetupStage.Searching, SetupStage.Found)
        for (kit in listOf(kit, x100vi)) for (hood in LensHood.entries) for (stage in stages) {
            val model = kit.model(CameraLook(hood))
            val framing = HeroFraming(WIDTH, HEIGHT, region, model)
            fun at(point: Vec3) = framing.project(turned((point - model.bounds.center) * model.scale, stage.yaw), stage.rest)
            assertTrue("faces the viewer", (turned(Vec3(0f, 0f, 1f), stage.yaw) dot eyeDirection(stage.pitch)) > 0.5f)
            // Every part of the lens and of the hood stands below it on screen, wherever it is as far to the side.
            for (round in listOfNotNull(model.parts.getValue(HeroPart.Lens), model.hood)) for (end in listOf(-1, 1)) for (step in 0 until 72) {
                val angle = Math.toRadians(step * 5.0)
                val edge = round.center + Vec3(
                    round.half.x * cos(angle).toFloat(), round.half.y * sin(angle).toFloat(), round.half.z * end,
                )
                val (x, y) = at(edge)
                if (abs(x - at(lamp).x) < 12f) assertTrue("${kit.camera}, $hood, $stage", y > at(lamp).y + 12f)
            }
        }
    }

    @Test
    fun `lamp tells the state`() {
        assertEquals(HeroLamp.Off, heroLamp(HeroStage.Away, 5, transferring = false, blink = true))
        assertEquals(HeroLamp.Off, heroLamp(HeroStage.Nearby, 78, transferring = false, blink = true))
        assertEquals("green, and pulsing", HeroLamp.Ready, heroLamp(HeroStage.Connecting, 78, transferring = false, blink = true))
        assertEquals(HeroLamp.LowBattery, heroLamp(HeroStage.Nearby, 12, transferring = false, blink = true))
        assertEquals(HeroLamp.Ready, heroLamp(HeroStage.Connected, null, transferring = false, blink = false))
        assertEquals(HeroLamp.Busy, heroLamp(HeroStage.Connected, 78, transferring = true, blink = true))
        assertEquals(HeroLamp.Off, heroLamp(HeroStage.Connected, 78, transferring = true, blink = false))
    }

    @Test
    fun `only photos taken during one connection are new`() {
        val watch = NewPhotoWatch()
        val first = Any()
        assertFalse(watch.onList(first, 10))
        assertFalse(watch.onList(first, 10))
        assertTrue(watch.onList(first, 11))
        assertFalse("the newest was deleted", watch.onList(first, 9))
        assertFalse("another connection", watch.onList(Any(), 20))
    }

    private companion object {
        const val WIDTH = 1440f
        const val HEIGHT = 1452f
    }
}
