package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
    /** How far the leaves in the lens are open, 0 to 1. */
    val opening: Float,
    val shutterDial: Float,
    val exposureDial: Float,
    val lamp: HeroLamp,
    /** How bright the lamp is, 0 to 1. */
    val lampLevel: Float,
    val screen: Float,
)

/** The motion of the theme, made fit for something as large as the model. */
internal class HeroSpecs(
    /** Turning by itself: as slow as the theme has it, but without its bounce. */
    val turn: FiniteAnimationSpec<Float>,
    /** From one stage to another: a long way, so softer still. */
    val travel: FiniteAnimationSpec<Float>,
    /** Light, lamps and the screen. */
    val light: FiniteAnimationSpec<Float>,
    val press: FiniteAnimationSpec<Float>,
) {
    companion object {
        fun from(slowSpatial: FiniteAnimationSpec<Float>, slowEffects: FiniteAnimationSpec<Float>, fastEffects: FiniteAnimationSpec<Float>): HeroSpecs {
            val stiffness = (slowSpatial as? SpringSpec<Float>)?.stiffness ?: Spring.StiffnessLow
            return HeroSpecs(
                turn = spring(Spring.DampingRatioNoBouncy, stiffness),
                // Takes twice as long.
                travel = spring(Spring.DampingRatioNoBouncy, stiffness / 4),
                light = slowEffects,
                press = fastEffects,
            )
        }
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

    /** Takes over the speed it has, unless told another. The job ends when it is there, or something else moves it. */
    fun animateTo(scope: CoroutineScope, target: Float, spec: AnimationSpec<Float>, initialVelocity: Float = velocity): Job {
        job?.cancel()
        return scope.launch {
            animate(value, target, initialVelocity, spec) { now, speed ->
                value = now
                velocity = speed
            }
            velocity = 0f
        }.also { job = it }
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
internal class HeroMotion(
    stage: HeroStand,
    /** Its zoom is only what the fingers did. */
    pose: HeroPose? = null,
    size: Float = stage.size,
    private var held: Boolean = false,
) {
    private lateinit var scope: CoroutineScope
    private lateinit var specs: HeroSpecs
    private var reduceMotion = false

    var stage = stage
        private set

    private val yaw = MovingValue(pose?.yaw ?: stage.yaw)
    private val pitch = MovingValue(pose?.pitch ?: stage.pitch)

    /** By the fingers, and on top of it [size] by the stage. */
    private val zoom = MovingValue(pose?.zoom ?: 1f)
    private val size = MovingValue(size)
    private val shake = MovingValue(0f)

    /** How far it has drifted to the side by itself. */
    private val sway = MovingValue(0f)
    private var isDrifting = false

    /** Where it is in passing: 0 on stage, on the way to 1 as it leaves, and from -1 as the next one comes. */
    private val passing = MovingValue(0f)

    /** Of the [HeroStand.isLifeSize] stands: see [HeroFraming.lifeSize]. */
    private var lifeSize = 1f
    private val restSize get() = if (stage.isLifeSize) (stage.size * lifeSize).coerceAtMost(1f) else stage.size
    private val lightLevel = MovingValue(stage.light)
    private val press = MovingValue(0f)
    private val shutter = MovingValue(0f)
    private val glint = MovingValue(0f)
    private val opening = MovingValue(if (stage.isOpen) 1f else 0f)
    private var toOpen: Job? = null
    private val shutterDial = MovingValue(0f)
    private val exposureDial = MovingValue(0f)
    private val screen = MovingValue(0f)
    private val lampLevel = MovingValue(1f)
    private var isPulsing = false
    private var pressed by mutableStateOf<HeroPart?>(null)
    private var dialsKnown = false

    /** Where it stands by itself in the current stage. */
    private var restYaw = stage.yaw
    private var restPitch = stage.pitch

    var lamp by mutableStateOf(HeroLamp.Off)

    /** For [HeroLight.at]. */
    val light get() = lightLevel.value

    val pose: HeroPose
        get() {
            val away = if (reduceMotion) 0f else passing.value
            return HeroPose(
                yaw.value + shake.value + sway.value - away * PASSING_TURN,
                pitch.value,
                zoom.value * size.value * (1 - abs(away) * PASSING_AWAY),
            )
        }

    /** How much of it is to be seen in passing, 0 to 1. */
    val presence get() = (1 - (abs(passing.value) - PASSING_CLEAR) / (PASSING_GONE - PASSING_CLEAR)).coerceIn(0f, 1f)

    /** Goes up whenever a finger does something with it. */
    var touches = 0
        private set

    /** Read this in a `snapshotFlow`: it emits once for each frame in which something moved. */
    val frame
        get() = HeroFrame(
            pose, light, pressed, press.value, shutter.value, glint.value, opening.value,
            shutterDial.value, exposureDial.value, lamp, lampLevel.value, screen.value,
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
        get() = held && (abs(yaw.value - nearestTurn(yaw.value, restYaw)) > 2 || abs(pitch.value - restPitch) > 2 || abs(zoom.value - 1) > 0.02f)

    /** Whether it has arrived where it stands by itself, and nobody holds it otherwise. */
    val isSettled
        get() = abs(pose.yaw - nearestTurn(pose.yaw, restYaw)) < 0.5f && abs(pose.pitch - restPitch) < 0.5f &&
            abs(pose.zoom - restSize) < 0.005f && abs(light - stage.light) < 0.02f &&
            abs(opening.value - (if (stage.isOpen) 1f else 0f)) < 0.02f && glint.value < 0.02f

    /** The link or the step has changed. The model travels to its new rest pose, whatever anybody did with it. */
    fun enter(new: HeroStand) {
        if (new == stage) return
        val wasOpen = stage.isOpen
        stage = new
        restYaw = new.yaw
        restPitch = new.pitch
        lightLevel.animateTo(scope, new.light, specs.light)
        goToRest(specs.travel)
        move(size, restSize, specs.travel)
        if (new.isOpen != wasOpen) open(new.isOpen)
    }

    /**
     * Opens the leaves once the lens has come round far enough to see it, with a glint on the glass
     * behind them. They close at once.
     */
    private fun open(open: Boolean) {
        toOpen?.cancel()
        if (reduceMotion || !open) return move(opening, if (open) 1f else 0f, specs.turn)
        toOpen = scope.launch {
            delay(BEFORE_OPENING)
            opening.animateTo(scope, 1f, specs.travel)
            delay(BEFORE_GLINT)
            glint.set(1f)
            glint.animateTo(scope, 0f, specs.travel)
        }
    }

    /**
     * Comes closer and turns to the viewer as connecting goes on; how it is turned stays as it is if
     * somebody holds it. The last part of the way comes with the connection itself.
     */
    fun connecting(progress: Float) {
        if (stage != HeroStage.Connecting) return
        val from = HeroStage.Connecting
        val to = HeroStage.Connected
        val way = progress.coerceIn(0f, 1f) * CONNECTING_WAY
        lightLevel.animateTo(scope, lerp(from.light, to.light, way), specs.light)
        move(size, lerp(from.size, to.size, way), specs.travel)
        restYaw = lerp(from.yaw, to.yaw, way)
        restPitch = lerp(from.pitch, to.pitch, way)
        if (held) return
        move(yaw, nearestTurn(yaw.value, restYaw), specs.travel)
        move(pitch, restPitch, specs.travel)
    }

    fun returnToRest() = goToRest(specs.turn)

    private fun goToRest(spec: FiniteAnimationSpec<Float>) {
        held = false
        move(yaw, nearestTurn(yaw.value, restYaw), spec)
        move(pitch, restPitch, spec)
        move(zoom, 1f, spec)
        if (isDrifting && !reduceMotion && !sway.isMoving) sway.animateTo(scope, DRIFT, DRIFTING, initialVelocity = 0f)
    }

    private fun move(what: MovingValue, target: Float, spec: FiniteAnimationSpec<Float> = specs.turn) {
        if (reduceMotion) what.set(target) else what.animateTo(scope, target, spec)
    }

    /** Shakes its head, once: connecting has failed. */
    fun refuse() {
        if (!reduceMotion) shake.animateTo(scope, 0f, SHAKE, SHAKE_SPEED)
    }

    /**
     * While [on], turns a little to one side and back again, very slowly. Whoever turns it by hand ends that, until it
     * goes back to where it stands by itself.
     */
    fun drift(on: Boolean) {
        val still = !on || reduceMotion
        if (isDrifting == !still) return
        isDrifting = !still
        when {
            reduceMotion -> sway.set(0f)
            !on -> sway.animateTo(scope, 0f, specs.travel)
            !held -> sway.animateTo(scope, DRIFT, DRIFTING, initialVelocity = 0f)
        }
    }

    // --- One camera after another ---

    /** Turns away until nothing of it is to be seen. */
    suspend fun leave() = passing.animateTo(scope, 1f, if (reduceMotion) specs.light else specs.turn).join()

    /** The model is another one now. That comes round from the other side and stands as it does by itself, whatever was done with the last. */
    fun changeOver() {
        passing.set(-1f)
        if (held) {
            held = false
            yaw.set(restYaw)
            pitch.set(restPitch)
            zoom.set(1f)
        }
        if (isDrifting) {
            sway.set(0f)
            sway.animateTo(scope, DRIFT, DRIFTING, initialVelocity = 0f)
        }
    }

    /** Turns to where it stands, from wherever it is in passing. */
    fun arrive() {
        if (passing.value != 0f || passing.isMoving) passing.animateTo(scope, 0f, if (reduceMotion) specs.light else specs.travel)
    }

    /** What [HeroFraming.lifeSize] says of the model that is there now. */
    fun standAt(lifeSize: Float) {
        if (lifeSize == this.lifeSize) return
        this.lifeSize = lifeSize
        if (!stage.isLifeSize) return
        if (size.isMoving) move(size, restSize, specs.travel) else size.set(restSize)
    }

    // --- Under a finger ---

    /** Only what somebody threw: on its own way to a new pose it does not stop for a tap. */
    fun catchSpin() {
        touches++
        if (!held) return
        yaw.stop()
        pitch.stop()
        zoom.stop()
    }

    fun spinBy(yawDegrees: Float, pitchDegrees: Float) {
        touches++
        held = true
        // Where it has drifted to is where the finger found it.
        yaw.set(yaw.value + sway.value + yawDegrees)
        sway.set(0f)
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
        touches++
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

    /** While [on], the lamp swells and fades, slowly. Without motion it is only half as bright. */
    fun pulse(on: Boolean) {
        if (on == isPulsing) return
        isPulsing = on
        when {
            !on -> lampLevel.animateTo(scope, 1f, specs.light)
            reduceMotion -> lampLevel.set(0.5f)
            else -> lampLevel.animateTo(scope, PULSE_LOW, PULSE, initialVelocity = 0f)
        }
    }

    /** Fades the rear screen on or off. */
    fun screen(on: Boolean) = screen.animateTo(scope, if (on) 1f else 0f, specs.light)

    companion object {
        /** Survives a visit to another screen, unless the link changed in the meantime. */
        val Saver = listSaver<HeroMotion, Any>(
            save = { listOf(it.stage.name, it.held, it.size.value, it.yaw.value, it.pitch.value, it.zoom.value) },
            restore = { saved ->
                val (yaw, pitch, zoom) = saved.drop(3).map { it as Float }
                HeroMotion(
                    HeroStand.all.first { it.name == saved[0] },
                    HeroPose(yaw, pitch.coerceIn(PITCH_RANGE), zoom.coerceIn(ZOOM_RANGE)),
                    size = saved[2] as Float,
                    held = saved[1] as Boolean,
                )
            },
        )

        /** How much of the way from nearby to connected the model goes while it connects. */
        private const val CONNECTING_WAY = 0.75f

        /** In milliseconds: the leaves open in the second half of the way there, and the glint is on the bare glass. */
        private const val BEFORE_OPENING = 250L
        private const val BEFORE_GLINT = 200L
        private const val FIRST_GIVE = 0.35f
        private const val SHUTTER_DOWN = 90L

        /** In degrees per second: slower is a hand coming to rest, faster is only a blur. */
        private const val SLOWEST_SPIN = 12f
        private const val FASTEST_SPIN = 1400f
        private val SPIN_DOWN = exponentialDecay<Float>(frictionMultiplier = 0.45f, absVelocityThreshold = 2f)

        /** Only after a drag, and only a little. */
        private val AFTER_DRAG = spring<Float>(0.85f, Spring.StiffnessMediumLow)

        /** From bright to dim and back in 2.2 seconds, as slow as calm breathing. */
        private const val PULSE_LOW = 0.12f
        private val PULSE = infiniteRepeatable<Float>(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse)

        /** In degrees, and there and back in 16 seconds. */
        private const val DRIFT = 12f
        private val DRIFTING = infiniteRepeatable<Float>(tween(8000, easing = EaseInOutSine), RepeatMode.Reverse)

        /** In degrees: from three-quarters to edge-on, and as far round on the other side. */
        private const val PASSING_TURN = 64f

        /** How much smaller it is at the ends of that. */
        private const val PASSING_AWAY = 0.1f

        /** How far along it begins to fade, and is gone. */
        private const val PASSING_CLEAR = 0.35f
        private const val PASSING_GONE = 0.95f

        /** Two turns of the head to either side, 6 degrees at most. */
        private val SHAKE = spring<Float>(0.22f, 700f)
        private val SHAKE_SPEED = 8.5f * sqrt(700f)
    }
}
