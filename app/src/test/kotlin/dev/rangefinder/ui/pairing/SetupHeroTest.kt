package dev.rangefinder.ui.pairing

import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.unit.dp
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.PairedCamera
import dev.rangefinder.ui.common.RosterCamera
import dev.rangefinder.ui.home.hero.HeroLamp
import dev.rangefinder.ui.home.hero.HeroMotion
import dev.rangefinder.ui.home.hero.HeroSpecs
import dev.rangefinder.ui.home.hero.HeroViewState
import dev.rangefinder.ui.home.hero.SetupStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupHeroTest {
    private val ready = DiscoveredCamera("1", "X100V", rssi = -52, inPairingMode = true)
    private val notReady = DiscoveredCamera("2", "X100V", rssi = -84, inPairingMode = false)
    private val clock = BroadcastFrameClock()
    private var now = 0L

    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withContext(clock) {
            block()
            coroutineContext.cancelChildren()
        }
    }

    private suspend fun frames(count: Int) = repeat(count) {
        yield()
        now += 16_666_667
        clock.sendFrame(now)
        yield()
    }

    private fun CoroutineScope.hero(reduceMotion: Boolean = false) =
        SetupHero(HeroMotion(SetupStage.Intro), HeroViewState(), 300.dp).also {
            it.attach(this, HeroSpecs(spring(1f, 200f), spring(1f, 50f), spring(1f, 800f), spring(1f, 3800f)), reduceMotion)
        }

    @Test
    fun `each state of finding and pairing has its pose`() {
        assertEquals(SetupStage.Searching, setupStage(PairingState.Searching()))
        assertEquals(SetupStage.Searching, setupStage(PairingState.Searching(slow = true)))
        assertEquals("none to pair", SetupStage.Searching, setupStage(PairingState.Searching(listOf(notReady))))
        assertEquals(SetupStage.Found, setupStage(PairingState.Searching(listOf(ready, notReady))))
        assertEquals(SetupStage.Found, setupStage(PairingState.Pairing(ready)))
        assertEquals(SetupStage.Paired, setupStage(PairingState.Paired("X100V")))
        for (error in LinkError.entries) for (camera in listOf(ready, null)) {
            assertEquals(SetupStage.Blocked, setupStage(PairingState.Failed(camera, error)))
        }
    }

    @Test
    fun `the lamp goes with the step, forth and back`() = run {
        val hero = hero()
        val place = SetupPlace(100, ScrollState(0))
        for (stage in SetupStage.entries + SetupStage.entries.reversed()) {
            hero.show(stage, place)
            assertEquals(stage, hero.motion.stage)
            assertEquals(stage.lamp, hero.motion.lamp)
            frames(120)
            if (stage == SetupStage.Paired) {
                assertEquals(HeroLamp.Ready, hero.motion.lamp)
                assertEquals("steady", 1f, hero.motion.frame.lampLevel, 0.01f)
            }
        }
    }

    @Test
    fun `the model goes from where one page had it to where the next has it`() = run {
        val hero = hero()
        hero.show(SetupStage.Intro, SetupPlace(100, ScrollState(0)))
        assertEquals("the first is simply there", 100, hero.top)
        val scrolled = SetupPlace(100, ScrollState(80))
        hero.show(SetupStage.Prepare, scrolled)
        assertEquals("no jump", 100, hero.top)
        frames(5)
        assertTrue("${hero.top}", hero.top in 21..99)
        val midway = hero.top
        hero.show(SetupStage.Found, scrolled)
        assertEquals("another step on the same page goes on", midway, hero.top)
        hero.show(SetupStage.Paired, SetupPlace(300, ScrollState(0)))
        assertEquals("caught on the way", midway, hero.top)
        frames(200)
        assertEquals(300, hero.top)
    }

    @Test
    fun `the camera that was picked stays until the first page is back`() = run {
        val hero = hero()
        val place = SetupPlace(100, ScrollState(0))
        hero.show(SetupStage.Intro, place)
        assertTrue(hero.isIntro)
        hero.show(SetupStage.Found, place)
        val xt5 = DiscoveredCamera("3", "1A2BX-T5-1A2B", rssi = -52, inPairingMode = true)
        assertNull(pickedCamera(PairingState.Searching(listOf(xt5)), null))
        val picked = checkNotNull(pickedCamera(PairingState.Pairing(xt5), null))
        assertEquals(RosterCamera.XT5, picked.camera)
        assertEquals(picked, pickedCamera(PairingState.Failed(xt5, LinkError.Timeout), null))
        assertNull("the search failed", pickedCamera(PairingState.Failed(null, LinkError.Timeout), null))
        assertEquals("knows more", RosterCamera.XT4, pickedCamera(PairingState.Paired("Mine"), PairedCamera("3", "Mine", "X-T4"))?.camera)
        hero.pick(picked)
        hero.show(SetupStage.Prepare, place)
        assertEquals(picked, hero.picked)
        hero.show(SetupStage.Intro, place)
        assertNull(hero.picked)
    }

    @Test
    fun `without motion it is there at once`() = run {
        val hero = hero(reduceMotion = true)
        hero.show(SetupStage.Intro, SetupPlace(100, ScrollState(0)))
        hero.show(SetupStage.Paired, SetupPlace(300, ScrollState(0)))
        assertEquals(300, hero.top)
    }
}
