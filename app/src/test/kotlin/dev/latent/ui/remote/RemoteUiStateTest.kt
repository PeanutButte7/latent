package dev.latent.ui.remote

import dev.latent.link.BlockReason
import dev.latent.link.LinkError
import dev.latent.link.LinkState
import dev.latent.link.WifiStep
import dev.latent.link.anyCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        assertEquals("no remote control", nothing, shows(wifi, Phase.Unsupported))
    }

    @Test
    fun `the screen stays on only while there is something to see or to wait for`() {
        fun staysOn(link: LinkState, phase: Phase) = RemoteUiState(link, phase).keepsScreenOn
        assertTrue(staysOn(wifi, Phase.Live))
        assertTrue(staysOn(LinkState.WifiStarting(WifiStep.JoiningNetwork), Phase.Connecting))
        assertFalse("may be off for days", staysOn(LinkState.Searching, Phase.Connecting))
        assertFalse(staysOn(LinkState.Blocked(BlockReason.BluetoothOff), Phase.Connecting))
        assertFalse(staysOn(wifi, Phase.Paused))
        assertFalse(staysOn(LinkState.Bluetooth(80), Phase.Failed(LinkError.Timeout)))
        assertFalse(staysOn(LinkState.Searching, Phase.Lost))
    }
}
