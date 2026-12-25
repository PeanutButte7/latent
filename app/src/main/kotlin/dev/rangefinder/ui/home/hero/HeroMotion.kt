package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.util.lerp
import dev.rangefinder.ui.common.rubberBandDrag
import dev.rangefinder.ui.common.rubberBandZoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

/** Everything the renderer needs for one picture. Equal ones look the same, so no second is drawn. */
internal data class HeroFrame(
    val pose: HeroPose,
    val light: Float,
    val pressed: HeroPart?,
    /** 0 at rest, 1 all the way down. */
    val press: Float,
    /** The shutter button also moves by itself, with each photo. */
    val shutter: Float,
    val glint: Float,
    val shutterDial: Float,
    val exposureDial: Float,
    val lamp: HeroLamp,
    val screen: Float,
)

/** The motion of the theme, made fit for something as large as the model. */
internal class HeroSpecs(
    /** Turning by itself: as slow as the theme has it, but without its bounce. */
    val turn: FiniteAnimationSpec<Float>,
    /** Light, lamps and the screen. */
    val light: FiniteAnimationSpec<Float>,
    val press: FiniteAnimationSpec<Float>,
) {
    companion object {
        fun from(slowSpatial: FiniteAnimationSpec<Float>, slowEffects: FiniteAnimationSpec<Float>, fastEffects: FiniteAnimationSpec<Float>) =
            HeroSpecs(
                turn = spring(Spring.DampingRatioNoBouncy, (slowSpatial as? SpringSpec<Float>)?.stiffness ?: Spring.StiffnessLow),
                light = slowEffects,
                press = fastEffects,
            )
    }
}

/**
 * One value that a finger can take over at any moment. Unlike `Animatable` it is set at once, not from
 * a coroutine, so what a pointer event says is in the very next frame.
 */
@Stable
internal class MovingValue(initial: Float) {
    var value by mutableFloatStateOf(initial)
        private set
    private var job: Job? = null
    private var velocity = 0f

    val isMoving get() = job?.isActive == true

    fun set(new: Float) {
        stop()
        value = new
    }

    fun stop() {
        job?.cancel()
        job = null
        velocity = 0f
    }

    /** Takes over the speed it has, unless told another. */
    fun animateTo(scope: CoroutineScope, target: Float, spec: AnimationSpec<Float>, initialVelocity: Float = velocity) {
        job?.cancel()
        job = scope.launch {
            animate(value, target, initialVelocity, spec) { now, speed ->
                value = now
                velocity = speed
            }
            velocity = 0f
        }
    }

    /** Runs out by itself, or at the ends of [range]. */
    fun decay(scope: CoroutineScope, initialVelocity: Float, spec: DecayAnimationSpec<Float>, range: ClosedFloatingPointRange<Float>?) {
        job?.cancel()
        job = scope.launch {
            AnimationState(Float.VectorConverter, value, initialVelocity).animateDecay(spec) {
                this@MovingValue.velocity = this.velocity
                this@MovingValue.value = if (range == null) this.value else this.value.coerceIn(range)
                if (range != null && this.value !in range) cancelAnimation()
            }
            velocity = 0f
        }
    }
}

/** How the model stands, turns and looks. All calls come from the main thread. */
@Stable
internal class HeroMotion(stage: HeroStage, pose: HeroPose? = null, private var held: Boolean = false) {
    private lateinit var scope: CoroutineScope
    private lateinit var specs: HeroSpecs
    private var reduceMotion = false

    var stage = stage
        private set

    private val yaw = MovingValue(pose?.yaw ?: stage.yaw)
    private val pitch = MovingValue(pose?.pitch ?: REST_PITCH)
    private val zoom = MovingValue(pose?.zoom ?: 1f)
    private val shake = MovingValue(0f)
    private val lightLevel = MovingValue(stage.light)
    private val press = MovingValue(0f)
    private val shutter = MovingValue(0f)
    private val glint = MovingValue(0f)
    private val shutterDial = MovingValue(0f)
    private val exposureDial = MovingValue(0f)
    private val screen = MovingValue(0f)
    private var pressed by mutableStateOf<HeroPart?>(null)
    private var dialsKnown = false

    /** Where it stands by itself in the current stage. */
    private var restYaw = stage.yaw

    var lamp by mutableStateOf(HeroLamp.Off)

    /** For [HeroLight.at]. */
    val light get() = lightLevel.value

    val pose get() = HeroPose(yaw.value + shake.value, pitch.value, zoom.value)

    /** Read this in a `snapshotFlow`: it emits once for each frame in which something moved. */
    val frame
        get() = HeroFrame(
            pose, light, pressed, press.value, shutter.value, glint.value,
            shutterDial.value, exposureDial.value, lamp, screen.value,
        )

    fun attach(scope: CoroutineScope, specs: HeroSpecs, reduceMotion: Boolean) {
        this.scope = scope
        this.specs = specs
        this.reduceMotion = reduceMotion
    }

    /** Whether it still flies from the last throw. A finger that lands then catches it, and presses nothing. */
    val isSpinning get() = held && (yaw.isMoving || pitch.isMoving)

    /** Whether somebody left it other than it stands by itself: then a double tap has something to do. */
    val isDisplaced
        get() = abs(yaw.value - nearestTurn(yaw.value, restYaw)) > 2 || abs(pitch.value - REST_PITCH) > 2 || abs(zoom.value - 1) > 0.02f

    /** The link has changed. The model turns to its new rest pose, whatever anybody did with it. */
    fun enter(new: HeroStage) {
        if (new == stage) return
        stage = new
        restYaw = new.yaw
        lightLevel.animateTo(scope, new.light, specs.light)
        returnToRest()
    }

    /** Turns to the viewer as connecting goes on, unless somebody holds it otherwise. */
    fun connecting(progress: Float) {
        if (stage != HeroStage.Connecting) return
        lightLevel.animateTo(scope, lerp(HeroStage.Connecting.light, CONNECTING_LIGHT, progress), specs.light)
        restYaw = lerp(HeroStage.Connecting.yaw, HeroStage.Connected.yaw, progress)
        if (!held) turnTo(restYaw)
    }

    fun returnToRest() {
        held = false
        turnTo(restYaw)
        move(pitch, REST_PITCH)
        move(zoom, 1f)
    }

    private fun turnTo(target: Float) = move(yaw, nearestTurn(yaw.value, target))

    private fun move(what: MovingValue, target: Float) {
        if (reduceMotion) what.set(target) else what.animateTo(scope, target, specs.turn)
    }

    /** Shakes its head, once: connecting has failed. */
    fun refuse() {
        if (!reduceMotion) shake.animateTo(scope, 0f, SHAKE, SHAKE_SPEED)
    }

    // --- Under a finger ---

    fun catchSpin() {
        yaw.stop()
        pitch.stop()
        zoom.stop()
    }

    fun spinBy(yawDegrees: Float, pitchDegrees: Float) {
        held = true
        yaw.set(yaw.value + yawDegrees)
        pitch.set(rubberBandDrag(pitch.value, pitchDegrees, PITCH_RANGE.start, PITCH_RANGE.endInclusive))
    }

    /** In degrees per second. */
    fun letGo(yawSpeed: Float, pitchSpeed: Float) {
        if (reduceMotion) {
            pitch.set(pitch.value.coerceIn(PITCH_RANGE))
            return
        }
        if (abs(yawSpeed) > SLOWEST_SPIN) yaw.decay(scope, yawSpeed.coerceIn(-FASTEST_SPIN, FASTEST_SPIN), SPIN_DOWN, null)
        when {
            pitch.value !in PITCH_RANGE -> pitch.animateTo(scope, pitch.value.coerceIn(PITCH_RANGE), AFTER_DRAG, pitchSpeed)
            abs(pitchSpeed) > SLOWEST_SPIN ->
                pitch.decay(scope, pitchSpeed.coerceIn(-FASTEST_SPIN, FASTEST_SPIN), SPIN_DOWN, PITCH_RANGE)
        }
    }

    fun zoomBy(factor: Float) {
        held = true
        zoom.set(rubberBandZoom(zoom.value, factor, ZOOM_RANGE.start, ZOOM_RANGE.endInclusive))
    }

    fun endZoom() {
        val inside = zoom.value.coerceIn(ZOOM_RANGE)
        if (inside == zoom.value) return
        if (reduceMotion) zoom.set(inside) else zoom.animateTo(scope, inside, AFTER_DRAG)
    }

    /** Shows in the next frame: the part gives way at once, and the rest of the way within a few more. */
    fun press(part: HeroPart) {
        pressed = part
        press.set(FIRST_GIVE)
        if (reduceMotion) press.set(1f) else press.animateTo(scope, 1f, specs.press)
    }

    fun release() {
        if (pressed == null) return
        if (reduceMotion) press.set(0f) else press.animateTo(scope, 0f, specs.press)
    }

    // --- What the camera does ---

    /** A photo was taken: the shutter button goes down and up, and the glass catches the light. */
    suspend fun capture() {
        if (reduceMotion) return
        glint.set(1f)
        glint.animateTo(scope, 0f, specs.light)
        shutter.animateTo(scope, 1f, specs.press)
        delay(SHUTTER_DOWN)
        shutter.animateTo(scope, 0f, specs.press)
    }

    fun dials(new: HeroDials) {
        // The first time they are simply there: nobody turned them just now.
        if (dialsKnown) {
            move(shutterDial, nearestTurn(shutterDial.value, new.shutter))
            move(exposureDial, nearestTurn(exposureDial.value, new.exposure))
        } else {
            shutterDial.set(new.shutter)
            exposureDial.set(new.exposure)
        }
        dialsKnown = true
    }

    /** Fades the rear screen on or off. */
    fun screen(on: Boolean) = screen.animateTo(scope, if (on) 1f else 0f, specs.light)

    companion object {
        /** Survives a visit to another screen, unless the link changed in the meantime. */
        val Saver = listSaver<HeroMotion, Any>(
            save = { listOf(it.stage.name, it.held, it.yaw.value, it.pitch.value, it.zoom.value) },
            restore = { (stage, held, yaw, pitch, zoom) ->
                val pose = HeroPose(yaw as Float, (pitch as Float).coerceIn(PITCH_RANGE), (zoom as Float).coerceIn(ZOOM_RANGE))
                HeroMotion(HeroStage.valueOf(stage as String), pose, held as Boolean)
            },
        )

        /** The rest of the light comes with the connection itself. */
        private const val CONNECTING_LIGHT = 0.85f
        private const val FIRST_GIVE = 0.35f
        private const val SHUTTER_DOWN = 90L

        /** In degrees per second: slower is a hand coming to rest, faster is only a blur. */
        private const val SLOWEST_SPIN = 12f
        private const val FASTEST_SPIN = 1400f
        private val SPIN_DOWN = exponentialDecay<Float>(frictionMultiplier = 0.45f, absVelocityThreshold = 2f)

        /** Only after a drag, and only a little. */
        private val AFTER_DRAG = spring<Float>(0.85f, Spring.StiffnessMediumLow)

        /** Two turns of the head to either side, 6 degrees at most. */
        private val SHAKE = spring<Float>(0.22f, 700f)
        private val SHAKE_SPEED = 8.5f * sqrt(700f)
    }
}
