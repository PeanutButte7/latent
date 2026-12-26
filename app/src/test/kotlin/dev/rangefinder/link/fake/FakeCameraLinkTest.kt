package dev.rangefinder.link.fake

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.fake.FakeCamera
import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.link.GeotagState
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FakeCameraLinkTest {
    private fun TestScope.link(startPaired: Boolean) = FakeCameraLink(
        connector = FakeCameraConnector(
            encoder = { _, _, _, _ -> ByteArray(4) },
            dispatcher = StandardTestDispatcher(testScheduler),
            timeSource = testScheduler.timeSource,
        ),
        scope = backgroundScope,
        startPaired = startPaired,
    )

    private fun TestScope.record(link: FakeCameraLink): List<LinkState> {
        val states = mutableListOf<LinkState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { link.state.toList(states) }
        return states
    }

    @Test
    fun `pairing walks from unpaired to bluetooth, and forgetting goes back`() = runTest {
        val link = link(startPaired = false)
        val states = record(link)
        link.pair(link.discover().first { it.isNotEmpty() }.single())
        assertEquals("X100V", link.paired.value?.name)
        link.state.first { it is LinkState.Bluetooth }
        assertEquals(listOf(LinkState.Unpaired, LinkState.Searching, LinkState.Bluetooth(78)), states)

        link.forget()
        assertNull(link.paired.value)
        assertEquals(LinkState.Unpaired, link.state.value)
    }

    @Test
    fun `wifi goes through every step in the time measured on the X100V`() = runTest {
        val link = link(startPaired = true)
        link.state.first { it is LinkState.Bluetooth }
        val states = record(link)
        val started = currentTime
        val camera = link.openWifi()

        assertEquals(16_000, currentTime - started)
        assertEquals(WifiStep.entries - WifiStep.WaitingForCameraConfirmation, states.filterIsInstance<LinkState.WifiStarting>().map { it.step })
        assertEquals(LinkState.Wifi(camera), link.state.value)
        assertSame(camera, link.openWifi())

        link.closeWifi()
        assertTrue(link.state.value is LinkState.Bluetooth)
        assertEquals(DisconnectReason.ClosedByApp, camera.disconnected.value)
    }

    @Test
    fun `cancelling or losing wifi falls back to bluetooth`() = runTest {
        val link = link(startPaired = true)
        val opening = async { link.openWifi() }
        advanceTimeBy(2_000)
        assertTrue(link.state.value is LinkState.WifiStarting)
        opening.cancel()
        runCurrent()
        assertTrue(link.state.value is LinkState.Bluetooth)

        val camera = link.openWifi() as FakeCamera
        runCurrent()
        camera.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
        runCurrent()
        assertTrue(link.state.value is LinkState.Bluetooth)
    }

    @Test
    fun `geotagging waits for the link and then becomes active`() = runTest {
        val link = link(startPaired = true)
        link.setGeotagging(true)
        runCurrent()
        assertTrue(link.geotagging.value is GeotagState.Waiting)
        link.geotagging.first { it is GeotagState.Active }
        assertTrue(link.state.value is LinkState.Bluetooth)
        link.setGeotagging(false)
        runCurrent()
        assertEquals(GeotagState.Off, link.geotagging.value)
    }
}
