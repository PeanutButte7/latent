package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import dev.rangefinder.settings.CameraLook
import dev.rangefinder.ui.common.RosterCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.sign

/** Who loads the models of a row, and puts one of them on its own in the end: see [HeroViewState]. */
internal interface RowStage {
    /** The one that is there now. */
    val figure: HeroFigure?

    /** Loads [figure] if it is not there yet. False if that does not work. */
    suspend fun load(figure: HeroFigure): Boolean

    fun free(figures: Collection<HeroFigure>)

    /** From now on the model is [figure], which is loaded. The others may still be around. */
    fun lead(figure: HeroFigure)

    /** Only [figure] is left, and all others are freed. */
    fun alone(figure: HeroFigure)
}

/** One camera of the row in one picture. */
internal data class HeroStanding(val figure: HeroFigure, val place: RowPlace)

/**
 * @param spread 1 while the row stands, 0 when only the [lead] is left of it.
 * @param lead the camera the page before or after shows on its own. It is turned as [HeroMotion] has it, the others as the page of the row does.
 */
internal data class HeroRowFrame(val spread: Float, val lead: HeroFigure?, val standings: List<HeroStanding>, val look: CameraLook)

/**
 * All cameras there are in a row that turns like a wheel, on the first page of pairing. It goes on by one every so often, and a finger
 * can spin it. How it moves is in [RowPhysics], its shape in [RowLayout], who stands in it in [RowCast].
 *
 * Only the cameras in sight and the next ones to come are loaded. By itself the row moves once the next one is there, and loads
 * while it stands still, when no frame can come late. All calls come from the main thread.
 */
@Stable
internal class HeroRow(private val cameras: List<RosterCamera>, private val stage: RowStage) {
    private lateinit var scope: CoroutineScope
    private lateinit var specs: HeroSpecs
    private var reduceMotion = false
    var onTick: () -> Unit = {}

    private val cast = RowCast(cameras)
    private var physics = RowPhysics()
    private var rolling: Job? = null
    private var isSpunByHand = false
    private var ticked = 0

    // What the coroutines and the picture go by.
    private var position by mutableFloatStateOf(0f)
    private var landing by mutableIntStateOf(0)
    private var isResting by mutableStateOf(true)
    private var touches by mutableIntStateOf(0)

    /** Who stands in those that are in sight. */
    private var slots by mutableStateOf<Map<Int, HeroFigure>>(emptyMap())

    /** Of those that came too late: how far they have arrived. */
    private val arrivals = HashMap<HeroFigure, MovingValue>()

    /** In sight, but with nobody to stand there. */
    private var holes: Set<Int> = emptySet()
    private var loaded by mutableStateOf<Set<HeroFigure>>(emptySet())
    private val broken = HashSet<RosterCamera>()

    private val spread = MovingValue(1f)
    private var isLeaving = false

    /** Whether there is a row, or something is left of it. */
    var isThere by mutableStateOf(false)
        private set
    private var hasBeenThere = false

    /** Half of what the view shows from side to side, in units of the model's world. */
    var halfWidth = 0f
        set(new) {
            if (new == field) return
            field = new
            reach = RowLayout.reach(new)
            if (isThere) fill()
        }
    private var reach = RowLayout.FURTHEST

    /** In pixels, from one camera to the next. */
    var pixelsPerCamera = 0f

    fun attach(scope: CoroutineScope, specs: HeroSpecs, reduceMotion: Boolean) {
        this.scope = scope
        this.specs = specs
        this.reduceMotion = reduceMotion
        physics.isCalm = reduceMotion
    }

    /** Read this in a `snapshotFlow`. Null while there is one camera only. */
    fun frame(look: CameraLook): HeroRowFrame? {
        if (!isThere) return null
        val spread = spread.value
        val lead = stage.figure
        val standings = slots.map { (slot, figure) ->
            val away = slot - position
            HeroStanding(figure, RowLayout.place(away, arrivals[figure]?.value ?: 1f, if (figure == lead) 1f else spread))
        }
        return HeroRowFrame(spread, lead, standings, look)
    }

    /** The camera in the middle, for as long as there is a row. */
    val middle: RosterCamera? get() = if (isThere) cast.cameraAt(landing) else null

    // --- The page comes and goes ---

    /** The row takes its place around the camera that is there, and lives until this is cancelled. */
    suspend fun play(isInSight: () -> Boolean) {
        if (!isThere && !begin()) return
        isLeaving = false
        spread.go(1f, specs.travel)
        coroutineScope {
            launch { keepLoaded() }
            if (!reduceMotion) launch { keepGoing(isInSight) }
        }
    }

    private fun begin(): Boolean {
        val now = stage.figure ?: return false
        val slot = cameras.indexOf(now.camera)
        if (slot < 0) return false
        // Whatever else is there was loaded for a change that did not happen.
        stage.alone(now)
        physics = RowPhysics(slot).also { it.isCalm = reduceMotion }
        arrivals.clear()
        loaded = setOf(now)
        slots = mapOf(slot to now)
        holes = emptySet()
        // The first time nobody has seen it otherwise.
        spread.set(if (hasBeenThere) 0f else 1f)
        hasBeenThere = true
        ticked = slot
        isThere = true
        moved()
        return true
    }

    /**
     * The camera in the middle stays, and the others leave to both sides. Returns when they are gone. Given up half-way it can be
     * called again, or [play].
     */
    suspend fun leave() {
        if (!isThere) return
        if (!isLeaving) {
            isLeaving = true
            // With a finger on it or in full spin: whoever is closest.
            val closest = slots.minByOrNull { (slot, _) -> abs(slot - position) }
            val slot = closest?.key ?: landing
            val figure = closest?.value ?: loaded.first()
            if (closest == null) slots = mapOf(slot to figure)
            isSpunByHand = false
            physics.settleOn(slot)
            stage.lead(figure)
            roll()
            spread.go(0f, specs.turn)
        }
        snapshotFlow { spread.value == 0f && isResting }.first { it }
        stage.figure?.let(stage::alone)
        isLeaving = false
        isThere = false
        slots = emptyMap()
        arrivals.clear()
        loaded = emptySet()
    }

    private fun MovingValue.go(target: Float, spec: FiniteAnimationSpec<Float>) {
        if (reduceMotion) set(target) else animateTo(scope, target, spec)
    }

    // --- Under a finger ---

    /** Whether a finger can do something with it. */
    private val isTouchable get() = isThere && !isLeaving && pixelsPerCamera > 0

    /** Stops it. True if it was moving, and is caught now. */
    fun grab(): Boolean {
        if (!isTouchable) return false
        val caught = physics.isMoving
        physics.grab()
        isSpunByHand = true
        touches++
        moved()
        return caught
    }

    fun dragBy(pixels: Float) {
        if (!isTouchable) return
        physics.dragBy(-pixels / pixelsPerCamera.toDouble())
        moved()
    }

    /** @param speed in pixels per second. */
    fun release(speed: Float) {
        if (!physics.isHeld) return
        physics.release(if (pixelsPerCamera > 0) -speed / pixelsPerCamera.toDouble() else 0.0)
        touches++
        roll()
    }

    // --- Moving ---

    /** Goes on for as long as it moves, whoever set it going. */
    private fun roll() {
        moved()
        if (rolling?.isActive == true) return
        rolling = scope.launch {
            var last = 0L
            while (physics.isMoving) {
                withFrameNanos { now ->
                    physics.step(if (last == 0L) FIRST_FRAME else (now - last) / 1e9)
                    last = now
                }
                moved()
            }
        }
    }

    private fun moved() {
        position = physics.position.toFloat()
        landing = physics.landing
        isResting = !physics.isMoving && !physics.isHeld
        if (physics.notch != ticked) {
            ticked = physics.notch
            if (isSpunByHand) onTick()
        }
        if (isResting) isSpunByHand = false
        fill()
    }

    private fun fill() {
        // On its own way out nobody new comes.
        if (isLeaving) return
        val now = cast.cast(position, reach, loaded, slots, mayStandIn = isSpunByHand)
        for ((slot, figure) in now) {
            if (slots[slot] == figure) continue
            if (slot in holes) {
                arrivals[figure] = MovingValue(0f).also { it.go(1f, ARRIVING) }
            } else {
                arrivals.remove(figure)
            }
        }
        holes = cast.inSight(position, reach).filterTo(HashSet()) { it !in now }
        if (now != slots) slots = now
    }

    /** By itself: one on, a rest, and so on. After a touch it takes its time. */
    private suspend fun keepGoing(isInSight: () -> Boolean) {
        var seen = touches
        while (true) {
            snapshotFlow { isResting && isInSight() }.first { it }
            val before = touches
            delay(if (before == seen) STAY else AFTER_TOUCH)
            // A slow phone gets a slower row, rather than one with holes.
            withTimeoutOrNull(PATIENCE) { snapshotFlow { missing(landing).isEmpty() }.first { it } }
            if (touches != before || !isResting || !isInSight()) continue
            val next = cast.cameraAt(landing + 1)
            if (next !in broken && loaded.none { it.camera == next }) continue
            seen = before
            physics.advance()
            roll()
        }
    }

    // --- Loading ---

    /** Of what is wanted around [slot], what is not there. */
    private fun missing(slot: Int): List<HeroFigure> = cast.wanted(slot).filter { it !in loaded && it.camera !in broken }

    private suspend fun keepLoaded() {
        while (true) {
            val at = landing
            val wanted = cast.wanted(at)
            val spare = loaded.filter { it !in wanted && it !in slots.values }
            if (spare.isNotEmpty()) {
                loaded = loaded - spare
                stage.free(spare)
            }
            val next = missing(at).firstOrNull()
            // By itself it moves for half a second only. Under a hand it may take longer until it rests.
            val isQuiet = isResting || isSpunByHand
            if (next == null || !isQuiet || loaded.size >= RowCast.MOST_LOADED) {
                val held = slots.values.toSet()
                snapshotFlow { landing != at || slots.values.toSet() != held || (isResting || isSpunByHand) != isQuiet }.first { it }
                continue
            }
            if (stage.load(next)) {
                loaded = loaded + next
                fill()
            } else {
                broken += next.camera
            }
        }
    }

    private companion object {
        /**
         * In milliseconds, from when nothing moves at all. The way to the next takes half a second and a little to come to rest: that
         * makes a camera every one and a half seconds, and it is seen to stand for one of them.
         */
        const val STAY = 800L

        /** Somebody has just looked for one, and is looking at it. */
        const val AFTER_TOUCH = 4000L

        /** For how long it waits for the next to be loaded. */
        const val PATIENCE = 3000L

        /** In seconds. What has just been let go moves in the very next frame. */
        const val FIRST_FRAME = 1 / 60.0

        val ARRIVING = spring<Float>(Spring.DampingRatioNoBouncy, 60f)
    }
}

/**
 * Spins the [row]: a sideways drag moves it with the finger, and it runs on from there. An upright one is left alone, for the
 * page to scroll; which of them it is is decided once. A row that moves is caught by the first touch.
 */
internal fun Modifier.spinsRow(row: HeroRow): Modifier = this
    // The row runs to both edges of the screen, where a drag would otherwise mean "back".
    .systemGestureExclusion()
    .pointerInput(row) {
        val tracker = VelocityTracker()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown()
            tracker.resetTracking()
            tracker.addPointerInputChange(down)
            val isCaught = row.grab()
            var isDragging = false
            var speed = 0f
            try {
                while (true) {
                    // Only the first finger counts.
                    val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                    tracker.addPointerInputChange(change)
                    val way = change.position - down.position
                    if (!change.pressed) {
                        if (isDragging) speed = tracker.calculateVelocity().x
                        break
                    }
                    val step = change.positionChange().x
                    if (isDragging) {
                        row.dragBy(step)
                    } else if (abs(way.x) > slop && abs(way.x) >= abs(way.y)) {
                        isDragging = true
                        // One that was caught has followed all along.
                        row.dragBy(if (isCaught) step else way.x - sign(way.x) * slop)
                    } else if (abs(way.y) > slop) {
                        // Not consumed: the page takes over from here.
                        break
                    } else if (isCaught) {
                        row.dragBy(step)
                    }
                    if (isDragging) change.consume()
                }
            } finally {
                row.release(speed)
            }
        }
    }
