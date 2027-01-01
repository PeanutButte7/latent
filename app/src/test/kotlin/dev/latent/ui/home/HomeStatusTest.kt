package dev.latent.ui.home

import dev.latent.link.BlockReason
import dev.latent.link.LinkError
import dev.latent.link.LinkState
import dev.latent.link.WifiStep
import dev.latent.link.anyCamera
import dev.latent.media.CameraFile
import dev.latent.media.ImportEntry
import dev.latent.media.ImportPhase
import dev.latent.media.ImportQueue
import dev.latent.media.ImportStatus
import dev.latent.media.LibraryPhase
import dev.latent.media.mediaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStatusTest {
    private fun status(
        link: LinkState, error: LinkError? = null, phase: LibraryPhase = LibraryPhase.Live, trying: Boolean = false,
    ) = connectionStatus(link, phase, true, error, false, trying)

    private val connected = status(LinkState.Wifi(anyCamera()))

    @Test
    fun `without a connection there is one button, for the way there`() {
        fun buttons(status: ConnectionStatus) = homeButtons(status).also { assertFalse(status.canUseCamera) }
        fun only(action: StatusAction) = listOf(HomeButton.Link(action))
        assertEquals(only(StatusAction.Search), buttons(status(LinkState.Searching)))
        assertEquals(only(StatusAction.Search), buttons(status(LinkState.Failed(LinkError.BluetoothLost))))
        assertEquals(only(StatusAction.Retry), buttons(status(LinkState.Failed(LinkError.Timeout))))
        assertEquals(only(StatusAction.CancelConnecting), buttons(status(LinkState.Searching, trying = true)))
        assertEquals(only(StatusAction.Connect), buttons(status(LinkState.Bluetooth(80))))
        assertEquals(only(StatusAction.TurnOnWifi), buttons(status(LinkState.Bluetooth(80), LinkError.PhoneWifiOff)))
        for (step in WifiStep.entries) assertEquals(only(StatusAction.CancelConnecting), buttons(status(LinkState.WifiStarting(step))))
        for ((reason, action) in mapOf(
            BlockReason.BluetoothOff to StatusAction.TurnOnBluetooth,
            BlockReason.MissingPermission to StatusAction.AllowNearbyDevices,
        )) assertEquals(only(action), buttons(status(LinkState.Blocked(reason))))
    }

    @Test
    fun `connected, there is Remote and the way out`() {
        assertTrue(connected.canUseCamera)
        assertEquals(listOf(HomeButton.Remote, HomeButton.Link(StatusAction.Disconnect)), homeButtons(connected))
        assertEquals(emptyList<HomeButton>(), homeButtons(null))
    }

    @Test
    fun `a camera without remote control is offered none`() {
        for (phase in LibraryPhase.entries) {
            val viewOnly = status(LinkState.Wifi(anyCamera(supportsRemote = false)), phase = phase)
            assertTrue(viewOnly.canUseCamera)
            assertFalse(viewOnly.canOpenRemote)
            assertEquals(listOf(HomeButton.Link(StatusAction.Disconnect)), homeButtons(viewOnly))
        }
        assertFalse("not without a connection", status(LinkState.Bluetooth(80)).canOpenRemote)
    }

    @Test
    fun `Home asks for help only where the button is not enough`() {
        assertFalse(status(LinkState.Bluetooth(80)).needsUser)
        assertFalse(status(LinkState.Searching).needsUser)
        assertEquals(HomeState.Looking, status(LinkState.Searching, trying = true).state)
        assertTrue(status(LinkState.Bluetooth(80), LinkError.Timeout).needsUser)
        assertFalse(status(LinkState.WifiStarting(WifiStep.AskingCamera)).needsUser)
        val confirm = status(LinkState.WifiStarting(WifiStep.WaitingForCameraConfirmation))
        assertTrue(confirm.needsUser)
        assertEquals(confirm.text, confirm.helpTitle)
    }

    @Test
    fun `the card is about the most pressing thing`() {
        val file = CameraFile(mediaInfo("A.JPG"))
        fun queue(status: ImportStatus) = ImportQueue(listOf(ImportEntry(file, status = status)))
        val blocked = status(LinkState.Blocked(BlockReason.BluetoothOff))
        assertEquals(CardTopic.Help, cardTopic(blocked, queue(ImportStatus.Queued), ImportPhase.Waiting))
        assertEquals(CardTopic.Importing, cardTopic(connected, queue(ImportStatus.Running), ImportPhase.Running))
        assertEquals(CardTopic.ImportPaused, cardTopic(connected, queue(ImportStatus.Queued), ImportPhase.Waiting))
        assertEquals(CardTopic.ImportProblems, cardTopic(connected, queue(ImportStatus.Failed), ImportPhase.Idle))
        assertEquals(CardTopic.None, cardTopic(connected, queue(ImportStatus.Done), ImportPhase.Idle))
        assertEquals(CardTopic.None, cardTopic(connected, ImportQueue(), ImportPhase.Idle))
        assertEquals("nothing can be imported", CardTopic.None, cardTopic(status(LinkState.Bluetooth(80)), queue(ImportStatus.Queued), ImportPhase.Waiting))
        assertEquals(CardTopic.None, cardTopic(null, ImportQueue(), ImportPhase.Idle))
    }
}
