package dev.rangefinder.ui.home.hero

import androidx.compose.animation.core.spring
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.rangefinder.settings.CameraLook
import dev.rangefinder.ui.common.RosterCamera
import dev.rangefinder.ui.common.RosterCamera.X100V
import dev.rangefinder.ui.common.RosterCamera.X100VI
import dev.rangefinder.ui.common.RosterCamera.XT4
import dev.rangefinder.ui.common.RosterCamera.XT5
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class HeroRowTest {
    private class FakeStage(private val loading: Long, private val broken: Set<RosterCamera> = emptySet()) : RowStage {
        override var figure by mutableStateOf<HeroFigure?>(HeroFigure(X100V))
        val there = mutableSetOf(HeroFigure(X100V))
        var most = 1
        var loads = 0

        override suspend fun load(figure: HeroFigure): Boolean {
            delay(loading)
            if (figure.camera in broken) return false
            assertTrue("$figure twice", there.add(figure))
            loads++
            most = maxOf(most, there.size)
            return true
        }

        override fun free(figures: Collection<HeroFigure>) {
            for (one in figures) assertTrue("$one was not there", there.remove(one))
        }

        override fun lead(figure: HeroFigure) {
            assertTrue(figure in there)
            this.figure = figure
        }

        override fun alone(figure: HeroFigure) {
            assertTrue(figure in there)
            there.retainAll(setOf(figure))
        }
    }

    private class Scene(val row: HeroRow, val stage: FakeStage, private val scope: CoroutineScope) {
        lateinit var playing: Job
        var ticks = 0
        val picture get() = checkNotNull(row.frame(CameraLook()))

        /** On screen from left to right. */
        val order get() = picture.standings.sortedBy { it.place.x }.map { it.figure.camera }
        val middle get() = picture.standings.minBy { abs(it.place.x) }

        fun play(isInSight: () -> Boolean = { true }) {
            playing = scope.launch { row.play(isInSight) }
        }
    }

    /** With frames that take the virtual time they stand for. */
    private fun run(
        cameras: List<RosterCamera>,
        loading: Long = 200,
        reduceMotion: Boolean = false,
        broken: Set<RosterCamera> = emptySet(),
        block: suspend CoroutineScope.(Scene) -> Unit,
    ) = runTest {
        val test = this
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                delay(16)
                return onFrame(test.currentTime * 1_000_000)
            }
        }
        // What the app's frames do.
        val applying = Snapshot.registerGlobalWriteObserver { launch { Snapshot.sendApplyNotifications() } }
        try {
            withContext(clock) {
                val stage = FakeStage(loading, broken)
                val row = HeroRow(cameras, stage)
                row.attach(this, HeroSpecs(spring(1f, 200f), spring(1f, 50f), spring(1f, 800f), spring(1f, 3800f)), reduceMotion)
                row.halfWidth = 1.28f
                row.pixelsPerCamera = 400f
                val scene = Scene(row, stage, this)
                row.onTick = { scene.ticks++ }
                block(scene)
                coroutineContext.cancelChildren()
            }
        } finally {
            applying.dispose()
        }
    }

    @Test
    fun `it goes on by one in the order of the roster, round and round`() = run(RosterCamera.entries) { scene ->
        scene.play()
        val seen = mutableListOf<RosterCamera>()
        repeat(4_000) {
            delay(10)
            val middle = scene.middle
            if (abs(middle.place.x) < 0.001f && seen.lastOrNull() != middle.figure.camera) seen += middle.figure.camera
        }
        assertEquals(RosterCamera.entries + RosterCamera.entries, seen.take(20))
        assertTrue("${seen.size} in 40 s", seen.size in 25..29)
        assertEquals("nothing to feel", 0, scene.ticks)
        assertTrue("${scene.stage.most}", scene.stage.most <= RowCast.MOST_LOADED)
    }

    @Test
    fun `memory does not grow with the laps, and nobody is missing when it moves by itself`() = run(RosterCamera.entries) { scene ->
        scene.play()
        delay(3_000)
        repeat(6_000) {
            delay(20)
            val there = scene.picture.standings
            assertTrue("$there", there.any { it.place.x < -0.5f } && there.any { it.place.x > 0.5f })
            assertTrue("${there.size}", there.size in 3..4)
            assertTrue(scene.stage.there.size <= 6)
            assertTrue("drawn but not loaded", scene.stage.there.containsAll(there.map { it.figure }))
        }
    }

    @Test
    fun `a few cameras all stay loaded`() = run(listOf(X100V, X100VI, XT5)) { scene ->
        scene.play()
        delay(5_000)
        val loads = scene.stage.loads
        delay(30_000)
        assertEquals(loads, scene.stage.loads)
        assertTrue("${scene.stage.there}", scene.stage.there.size <= 6)
    }

    @Test
    fun `of two cameras the other one stands on both sides`() = run(listOf(X100V, X100VI)) { scene ->
        scene.play()
        delay(1_400)
        repeat(200) {
            delay(100)
            if (abs(scene.middle.place.x) > 0.001f) return@repeat
            val order = scene.order
            assertEquals(3, order.size)
            assertEquals(order.first(), order.last())
            assertFalse(order[1] == order.first())
        }
        assertEquals(4, scene.stage.there.size)
    }

    @Test
    fun `a drag moves it with the finger, and a flick spins it past several without holes`() = run(RosterCamera.entries) { scene ->
        scene.play()
        delay(2_000)
        val row = scene.row
        // Whatever it was doing, it is held now.
        row.grab()
        delay(100)
        val before = scene.middle
        row.dragBy(-40f)
        val after = scene.picture.standings.first { it.figure == before.figure }
        assertEquals("a tenth of the way", -0.1f * RowLayout.STEP, after.place.x - before.place.x, 0.03f)
        row.release(-400f * 18)
        var fewest = 9
        val ticks = scene.ticks
        repeat(150) {
            delay(10)
            fewest = minOf(fewest, scene.picture.standings.size)
        }
        assertTrue("$fewest there", fewest >= 3)
        assertTrue("${scene.ticks - ticks} ticks", scene.ticks - ticks in 4..7)
        assertEquals("on a camera", 0f, scene.middle.place.x, 0.01f)
        assertTrue(scene.stage.most <= RowCast.MOST_LOADED)
        val middle = scene.middle.figure
        delay(2_500)
        assertEquals("left alone for a while", middle, scene.middle.figure)
        delay(3_000)
        assertFalse(middle == scene.middle.figure)
    }

    @Test
    fun `slow loading makes it wait, and who comes late comes from afar`() = run(RosterCamera.entries, loading = 700) { scene ->
        scene.play()
        delay(690)
        assertEquals(1, scene.picture.standings.size)
        delay(40)
        assertEquals(2, scene.picture.standings.size)
        assertTrue("${scene.picture}", scene.picture.standings.maxOf { it.place.back } > 5f)
        delay(2_000)
        assertEquals(3, scene.picture.standings.size)
        assertTrue("still on the first", scene.middle.figure.camera == X100V)
        repeat(3_000) {
            delay(10)
            assertTrue(scene.picture.standings.size >= 3)
        }
        assertFalse(scene.stage.loads < 8)
    }

    @Test
    fun `leaving, the one in the middle stays alone, and coming back the row grows around it`() = run(RosterCamera.entries) { scene ->
        val row = scene.row
        scene.play()
        delay(2_000)
        row.grab()
        row.release(-400f * 12)
        delay(100)
        scene.playing.cancelAndJoin()
        val closest = scene.middle.figure
        row.leave()
        assertNull(row.frame(CameraLook()))
        assertEquals(closest, scene.stage.figure)
        assertEquals(setOf(closest), scene.stage.there)

        scene.play()
        delay(16)
        assertEquals("no jump", 0f, scene.middle.place.x, 0f)
        assertEquals(0f, scene.middle.place.back, 0f)
        assertEquals(closest, scene.middle.figure)
        assertTrue(scene.picture.spread < 0.5f)
        delay(1_200)
        assertTrue(scene.picture.standings.size in 3..4)
        assertEquals(1f, scene.picture.spread, 0.01f)
    }

    @Test
    fun `back in the middle of leaving nothing is lost`() = run(listOf(X100V, X100VI, XT5, XT4)) { scene ->
        scene.play()
        delay(2_200)
        scene.playing.cancelAndJoin()
        val leaving = launch { scene.row.leave() }
        delay(120)
        assertTrue(scene.picture.spread in 0.05f..0.95f)
        assertFalse("nobody can spin it", scene.row.grab())
        leaving.cancelAndJoin()
        scene.play()
        delay(20_000)
        assertEquals(1f, scene.picture.spread, 0f)
        assertEquals(3, scene.picture.standings.size)
        assertNotNull(scene.row.middle)
    }

    @Test
    fun `without motion it stands still until somebody moves it`() = run(RosterCamera.entries, reduceMotion = true) { scene ->
        scene.play()
        delay(10_000)
        assertEquals(X100V, scene.middle.figure.camera)
        assertEquals(3, scene.picture.standings.size)
        scene.row.grab()
        scene.row.dragBy(-250f)
        scene.row.release(-9_000f)
        delay(2_000)
        assertEquals(X100VI, scene.middle.figure.camera)
        assertEquals(0f, scene.middle.place.x, 0f)
        scene.playing.cancelAndJoin()
        scene.row.leave()
        assertNull(scene.row.frame(CameraLook()))
    }

    @Test
    fun `a file that does not load leaves a gap, and the row goes on`() = run(listOf(X100V, X100VI, XT5, XT4), broken = setOf(XT5)) { scene ->
        scene.play()
        val seen = mutableSetOf<RosterCamera>()
        repeat(1_000) {
            delay(20)
            seen += scene.middle.figure.camera
        }
        assertEquals(setOf(X100V, X100VI, XT4), seen)
    }

    @Test
    fun `it does not move on to nobody, and can be left at any time`() = run(RosterCamera.entries, loading = 60_000) { scene ->
        scene.play()
        delay(20_000)
        assertEquals(X100V, scene.middle.figure.camera)
        assertEquals(0f, scene.middle.place.x, 0f)
        repeat(3) {
            scene.row.grab()
            scene.row.release(-400f * 20)
            delay(170)
        }
        scene.playing.cancelAndJoin()
        scene.row.leave()
        assertEquals(setOf(HeroFigure(X100V)), scene.stage.there)
    }

    @Test
    fun `out of sight it rests`() = run(RosterCamera.entries) { scene ->
        scene.play(isInSight = { false })
        delay(20_000)
        assertEquals(X100V, scene.middle.figure.camera)
    }

    @Test
    fun `whoever is wanted first is in front, then the one it moves to`() {
        val ten = RowCast(RosterCamera.entries)
        assertEquals(listOf(X100V, X100VI, RosterCamera.GFX50S2, XT5, RosterCamera.GFX100S), ten.wanted(0).map { it.camera })
        assertEquals("a ring", ten.wanted(0), ten.wanted(-10))
        assertEquals(4, RowCast(listOf(X100V, X100VI)).wanted(1).toSet().size)
        for (count in 2..6) {
            val few = RowCast(RosterCamera.entries.take(count))
            assertEquals("$count: always the same", 1, (0 until count).map { few.wanted(it).toSet() }.distinct().size)
            assertTrue(few.wanted(0).size in 4..RowCast.MOST_LOADED)
        }
    }

    @Test
    fun `somebody stands in while it spins, and is not replaced in sight`() {
        val ten = RowCast(RosterCamera.entries)
        val loaded = listOf(X100V, X100VI, XT4).map { HeroFigure(it) }
        assertEquals("not while it stands", 2, ten.cast(0.5f, 1.5f, loaded, emptyMap(), mayStandIn = false).size)
        val spinning = ten.cast(3f, 1.5f, loaded, emptyMap(), mayStandIn = true)
        assertEquals("X-T4 where it belongs", XT4, spinning[3]?.camera)
        assertEquals(3, spinning.values.toSet().size)
        val now = loaded + HeroFigure(XT5)
        assertEquals(spinning, ten.cast(3f, 1.5f, now, spinning, mayStandIn = true))
    }

    @Test
    fun `the row is even on screen, further off to the sides, and moves without a jump`() {
        fun onScreen(away: Float) = RowLayout.place(away).let { it.x * 5.4f / (5.4f + it.back * 0.9877f) }
        for (step in -10..10) assertEquals(RowLayout.STEP * step / 10, onScreen(step / 10f), 0.002f)
        var last = RowLayout.place(-2.6f)
        for (step in -259..260) {
            val now = RowLayout.place(step / 100f)
            assertTrue(abs(now.x - last.x) < 0.2f && abs(now.back - last.back) < 0.3f && now.turn < last.turn)
            last = now
        }
        assertEquals(RowPlace(0f, 0f, 0f).back, RowLayout.place(0f, spread = 1f).back, 0f)
        assertEquals("a tablet shows more of it", RowLayout.FURTHEST, RowLayout.reach(4f), 0f)
    }
}
