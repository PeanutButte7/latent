package dev.rangefinder.link

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.link.fake.FakeCameraLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
class WifiKeeperTest {
    private class CountingLink(private val fake: FakeCameraLink) : CameraLink by fake {
        var attempts = 0
        var failing = false

        var recoveries = 0

        override suspend fun recoverWifi(mayAsk: Boolean): Camera? {
            check(!mayAsk)
            recoveries++
            return null
        }

        override suspend fun openWifi(): Camera {
            attempts++
            if (failing) throw LinkException(LinkError.WifiJoinFailed)
            return fake.openWifi()
        }
    }

    private class Alarm : ReleaseAlarm {
        var after: Duration? = null
        override fun set(after: Duration) {
            this.after = after
        }
        override fun cancel() {
            after = null
        }
    }

    private class Setup(test: TestScope, enabled: Boolean = true, permitted: Boolean = true) {
        val link = CountingLink(
            FakeCameraLink(
                FakeCameraConnector(
                    encoder = { _, _, _, _ -> ByteArray(4) },
                    dispatcher = StandardTestDispatcher(test.testScheduler),
                    timeSource = test.testScheduler.timeSource,
                ),
                test.backgroundScope,
                startPaired = true,
            ),
        )
        val visible = MutableStateFlow(false)
        val enabled = MutableStateFlow(enabled)
        val busy = MutableStateFlow(false)
        val alarm = Alarm()
        val keeper = WifiKeeper(link, visible, this.enabled, busy, { permitted }, alarm, test.backgroundScope)
        val up get() = link.state.value is LinkState.Wifi
    }

    @Test
    fun `opening the app connects wifi once the camera is in range`() = runTest {
        val s = Setup(this)
        advanceTimeBy(10_000)
        assertEquals("not while out of sight", 0, s.link.attempts)
        s.visible.value = true
        advanceTimeBy(10_000)
        assertTrue(s.up)
        assertEquals(1, s.link.attempts)
    }

    @Test
    fun `with the setting off, or without permission, wifi is left alone`() = runTest {
        for (s in listOf(Setup(this, enabled = false), Setup(this, permitted = false))) {
            s.visible.value = true
            advanceTimeBy(10_000)
            assertEquals(0, s.link.attempts)
        }
    }

    @Test
    fun `with the setting off a link made by hand stays`() = runTest {
        val s = Setup(this, enabled = false)
        s.visible.value = true
        s.link.openWifi()
        s.visible.value = false
        advanceTimeBy(600_000)
        assertTrue(s.up)
        assertNull(s.alarm.after)
    }

    @Test
    fun `a failure or a deliberate disconnect is not followed by another attempt`() = runTest {
        val failing = Setup(this).apply { link.failing = true }
        failing.visible.value = true
        advanceTimeBy(60_000)
        assertEquals(1, failing.link.attempts)
        failing.visible.value = false
        runCurrent()
        failing.visible.value = true
        runCurrent()
        assertEquals("coming back is a new chance", 2, failing.link.attempts)

        val closed = Setup(this)
        closed.visible.value = true
        advanceTimeBy(10_000)
        closed.link.closeWifi()
        advanceTimeBy(60_000)
        assertFalse(closed.up)
        assertEquals(1, closed.link.attempts)
    }

    @Test
    fun `a short trip to another app keeps the link, a long one lets go`() = runTest {
        val s = Setup(this)
        s.visible.value = true
        advanceTimeBy(10_000)
        s.visible.value = false
        advanceTimeBy(50_000)
        assertTrue("an alarm covers for a frozen process", s.alarm.after!! > WifiKeeper.BACKGROUND_STAY)
        s.visible.value = true
        advanceTimeBy(60_000)
        assertTrue(s.up)
        assertNull(s.alarm.after)

        s.visible.value = false
        advanceTimeBy(61_000)
        assertFalse(s.up)
    }

    @Test
    fun `an import is finished before wifi is let go`() = runTest {
        val s = Setup(this)
        s.visible.value = true
        advanceTimeBy(10_000)
        s.busy.value = true
        s.visible.value = false
        advanceTimeBy(300_000)
        s.keeper.release()
        assertTrue(s.up)
        s.busy.value = false
        runCurrent()
        assertFalse(s.up)
    }

    @Test
    fun `the alarm does nothing once the app is back`() = runTest {
        val s = Setup(this)
        s.visible.value = true
        advanceTimeBy(10_000)
        s.keeper.release()
        assertTrue(s.up)
        s.visible.value = false
        s.keeper.release()
        assertFalse(s.up)
    }

    @Test
    fun `a camera that does not answer is looked for on its own network, once`() = runTest {
        val s = Setup(this)
        s.visible.value = true
        advanceTimeBy(60_000)
        assertEquals(1, s.link.recoveries)
        assertTrue("and over Bluetooth as ever", s.up)
        val refused = Setup(this, permitted = false)
        refused.visible.value = true
        advanceTimeBy(60_000)
        assertEquals(0, refused.link.recoveries)
    }

    @Test
    fun `closing the app lets go of wifi at once, but not of an import`() = runTest {
        val s = Setup(this)
        s.visible.value = true
        advanceTimeBy(10_000)
        s.busy.value = true
        s.keeper.appClosed()
        assertTrue(s.up)
        s.busy.value = false
        s.keeper.appClosed()
        assertFalse(s.up)
    }
}
