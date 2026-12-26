package dev.rangefinder.ui.home.hero

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * How the row of cameras moves: a heavy wheel with a notch for each camera. It has a [position] and a [velocity] and nothing else to
 * go by, no durations, so whatever interrupts it carries on from there.
 *
 * Let go fast it runs freely and friction slows it down. Once it passes a notch too slowly to be carried past the next, a spring
 * pulls it in there. By itself it moves one notch at a time, pushed evenly, and falls into the next.
 *
 * Positions are in cameras and go on for ever in both directions: the row is a ring because camera -1 of three is camera 2.
 */
internal class RowPhysics(start: Int = 0) {
    private enum class Phase { Rest, Held, Free, Settling }

    private var phase = Phase.Rest

    /** In cameras: 2.5 is halfway between the third and the fourth. */
    var position = start.toDouble()
        private set

    /** In cameras per second. */
    var velocity = 0.0
        private set

    /** Of the notch it falls into, and where the spring is held at the moment: only a push moves that there bit by bit. */
    private var target = start
    private var pull = start.toDouble()
    private var isPushed = false

    /** With "remove animations" on it goes to the closest camera and never past it. */
    var isCalm = false

    val isHeld get() = phase == Phase.Held
    val isMoving get() = phase == Phase.Free || phase == Phase.Settling

    /** The camera that was last in the middle, also if it only came past. */
    var notch = start
        private set

    /** The camera it is going to stop on, if nobody interferes. */
    val landing: Int
        get() = when (phase) {
            Phase.Rest, Phase.Settling -> target
            Phase.Held -> position.roundToInt()
            Phase.Free -> RowPhysics().also {
                it.phase = phase
                it.position = position
                it.velocity = velocity
                while (it.phase == Phase.Free) it.substep(SUBSTEP)
            }.target
        }

    /** A finger has it. It stands still at once. */
    fun grab() {
        phase = Phase.Held
        velocity = 0.0
    }

    fun dragBy(cameras: Double) {
        if (phase != Phase.Held || !cameras.isFinite()) return
        moveTo(position + cameras)
    }

    /** The finger is gone, and leaves it with this [speed]. */
    fun release(speed: Double) {
        if (phase != Phase.Held) return
        velocity = if (speed.isFinite()) speed.coerceIn(-FASTEST, FASTEST) else 0.0
        val ahead = if (velocity > 0) floor(position) + 1 - position else position - (ceil(position) - 1)
        if (!isCalm && abs(velocity) > HOLD * ahead) phase = Phase.Free else settle()
    }

    /** One camera on, by itself. */
    fun advance() {
        if (phase != Phase.Rest) return
        target += 1
        pull = position
        isPushed = true
        phase = Phase.Settling
    }

    /** Goes to [camera] from wherever it is, and whoever had it. */
    fun settleOn(camera: Int) {
        target = camera
        pull = camera.toDouble()
        isPushed = false
        phase = Phase.Settling
    }

    private fun settle() {
        val meant = position + velocity * CARRY
        settleOn((if (isCalm) meant.coerceIn(floor(position), ceil(position)) else meant).roundToInt())
        if (isCalm) {
            // Faster than this it would swing past.
            val way = target - position
            velocity = if (velocity * way <= 0) 0.0 else sign(way) * minOf(abs(velocity), HOLD * abs(way))
        }
    }

    /** Lets [seconds] go by. After a long pause it goes on from where it was, rather than being somewhere else at once. */
    fun step(seconds: Double) {
        if (!(seconds > 0)) return
        val time = seconds.coerceAtMost(LONGEST_FRAME)
        val count = ceil(time / SUBSTEP).toInt()
        repeat(count) { if (isMoving) substep(time / count) }
    }

    private fun substep(time: Double) {
        if (phase == Phase.Free) {
            val before = position
            velocity *= exp(-FRICTION * time)
            moveTo(position + velocity * time)
            val passed = if (velocity > 0) floor(position) > floor(before) else ceil(position) < ceil(before)
            if (passed && abs(velocity) <= HOLD) settle()
            return
        }
        val damping: Double
        val stiffness: Double
        if (isPushed) {
            pull = minOf(target.toDouble(), pull + PUSH * time)
            stiffness = PUSHED_HOLD
            damping = PUSHED_DAMPING
        } else {
            stiffness = HOLD
            damping = if (isCalm) 1.0 else DAMPING
        }
        velocity += (stiffness * stiffness * (pull - position) - 2 * damping * stiffness * velocity) * time
        moveTo(position + velocity * time)
        if (pull == target.toDouble() && abs(target - position) < CLOSE && abs(velocity) < SLOW) {
            moveTo(target.toDouble())
            velocity = 0.0
            phase = Phase.Rest
        }
    }

    private fun moveTo(new: Double) {
        val before = position
        position = new
        val closest = new.roundToInt()
        when {
            abs(new - closest) < IN_THE_MIDDLE -> notch = closest
            floor(new) > floor(before) -> notch = floor(new).toInt()
            ceil(new) < ceil(before) -> notch = ceil(new).toInt()
        }
    }

    companion object {
        /** In cameras per second. A phone's width is a little more than two. */
        const val FASTEST = 20.0

        /** How much of its speed it loses, per second and as a share. It runs on for (speed - [HOLD]) / this, and one more. */
        private const val FRICTION = 2.0

        /**
         * How firmly a notch holds: the spring's stiffness is the square of it. With a speed of as much per camera of distance the
         * spring only ever slows it down, so this is also the speed below which a notch catches it.
         */
        private const val HOLD = 10.0

        /** Barely past the camera and back. */
        private const val DAMPING = 0.9

        /** In seconds: how much further a slow hand meant to go. */
        private const val CARRY = 0.14

        /**
         * By itself: gently. Led along at this many cameras per second by a soft spring that never swings past, so it gathers
         * speed slowly and comes to rest slowly: there after a good second. The owner found a quick push with a firm stop harsh.
         */
        private const val PUSH = 1.6
        private const val PUSHED_HOLD = 8.0
        private const val PUSHED_DAMPING = 1.0

        /** Less than a pixel. */
        private const val CLOSE = 0.0015
        private const val SLOW = 0.03
        private const val IN_THE_MIDDLE = 0.06

        private const val SUBSTEP = 1 / 240.0
        private const val LONGEST_FRAME = 0.1
    }
}
