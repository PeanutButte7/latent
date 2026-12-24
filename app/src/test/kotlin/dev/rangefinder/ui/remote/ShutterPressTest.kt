package dev.rangefinder.ui.remote

import dev.rangefinder.ui.remote.ShutterPress.Phase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShutterPressTest {
    private val log = mutableListOf<String>()

    private fun TestScope.press() = ShutterPress(
        scope = this,
        onHalfPress = { log += "half" },
        onShoot = { log += "shoot" },
        onRelease = { log += "release" },
    )

    @Test
    fun `a tap only shoots`() = runTest {
        val press = press()
        assertTrue(press.down(canHalfPress = true))
        advanceTimeBy(100)
        press.up()
        advanceTimeBy(1_000)
        assertEquals(listOf("shoot"), log)
    }

    @Test
    fun `holding half-presses and letting go shoots`() = runTest {
        val press = press()
        press.down(canHalfPress = true)
        advanceTimeBy(250)
        assertEquals(Phase.Held, press.phase)
        press.up()
        assertEquals(listOf("half", "shoot"), log)
    }

    @Test
    fun `sliding off cancels, and letting go afterwards does nothing`() = runTest {
        val press = press()
        press.down(canHalfPress = true)
        press.cancel()
        press.up()
        advanceTimeBy(1_000)
        assertEquals(emptyList<String>(), log)

        press.down(canHalfPress = true)
        advanceTimeBy(250)
        press.cancel()
        press.up()
        assertEquals(listOf("half", "release"), log)
    }

    @Test
    fun `a second press is ignored while one is under way`() = runTest {
        val press = press()
        press.down(canHalfPress = true)
        assertFalse(press.down(canHalfPress = true))
        press.up()
        assertEquals(listOf("shoot"), log)
        assertTrue(press.down(canHalfPress = true))
        press.cancel()
    }

    @Test
    fun `there is no half-press in video mode`() = runTest {
        val press = press()
        press.down(canHalfPress = false)
        advanceTimeBy(2_000)
        press.up()
        assertEquals(listOf("shoot"), log)
    }
}
