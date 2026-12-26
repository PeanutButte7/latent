package dev.rangefinder.ui.remote

import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep
import dev.rangefinder.link.anyCamera
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteUiStateTest {
    private val wifi = LinkState.Wifi(anyCamera())

    /** Whether the controls are there, and whether the shutter is. */
    private fun shows(link: LinkState, phase: Phase, mode: ShootingMode = ShootingMode.Photo) =
        RemoteUiState(link, phase, mode = mode).let { it.showsControls to it.showsShutter }

    @Test
    fun `only what works is on the screen`() {
        val all = true to true
        val shutter = false to true
        val nothing = false to false
        assertEquals(all, shows(wifi, Phase.Live))
        assertEquals(all, shows(wifi, Phase.Live, ShootingMode.Video))
        assertEquals("about to come to life", all, shows(wifi, Phase.Connecting))
        assertEquals("over Bluetooth", shutter, shows(LinkState.Bluetooth(80), Phase.Connecting))
        assertEquals(shutter, shows(LinkState.WifiStarting(WifiStep.JoiningNetwork), Phase.Connecting))
        assertEquals(shutter, shows(LinkState.Bluetooth(80), Phase.Failed(LinkError.Timeout)))
        assertEquals("no movies over Bluetooth", nothing, shows(LinkState.Bluetooth(80), Phase.Connecting, ShootingMode.Video))
        assertEquals("deaf to Bluetooth", nothing, shows(wifi, Phase.Paused))
        assertEquals(nothing, shows(LinkState.Searching, Phase.Connecting))
        assertEquals(nothing, shows(LinkState.Searching, Phase.Lost))
        assertEquals(nothing, shows(LinkState.Blocked(BlockReason.BluetoothOff), Phase.Blocked(BlockReason.BluetoothOff)))
    }
}
