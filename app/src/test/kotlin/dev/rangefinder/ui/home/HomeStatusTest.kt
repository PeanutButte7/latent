package dev.rangefinder.ui.home

import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep
import dev.rangefinder.link.anyCamera
import dev.rangefinder.media.CameraFile
import dev.rangefinder.media.ImportEntry
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.ImportQueue
import dev.rangefinder.media.ImportStatus
import dev.rangefinder.media.LibraryPhase
import dev.rangefinder.media.mediaInfo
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
            BlockReason.LocationOff to StatusAction.TurnOnLocation,
        )) assertEquals(only(action), buttons(status(LinkState.Blocked(reason))))
    }

    @Test
    fun `connected, there is Remote and the way out`() {
        assertTrue(connected.canUseCamera)
        assertEquals(listOf(HomeButton.Remote, HomeButton.Link(StatusAction.Disconnect)), homeButtons(connected))
        assertEquals(emptyList<HomeButton>(), homeButtons(null))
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
        fun queue(status: ImportStatus) = ImportQueue(listOf(ImportEntry(file, automatic = false, status = status)))
        fun topic(
            status: ConnectionStatus? = connected, queue: ImportQueue = ImportQueue(), phase: ImportPhase = ImportPhase.Idle, new: Int = 0,
        ) = cardTopic(status, queue, phase, new, isUpToDate = new == 0)
        val blocked = status(LinkState.Blocked(BlockReason.BluetoothOff))
        assertEquals(CardTopic.Help, topic(blocked, queue(ImportStatus.Queued), ImportPhase.Waiting, 3))
        assertEquals(CardTopic.Importing, topic(connected, queue(ImportStatus.Running), ImportPhase.Running, 3))
        assertEquals(CardTopic.ImportPaused, topic(connected, queue(ImportStatus.Queued), ImportPhase.Waiting, 3))
        assertEquals(CardTopic.ImportProblems, topic(connected, queue(ImportStatus.Failed), new = 1))
        assertEquals(CardTopic.NewPhotos, topic(connected, queue(ImportStatus.Done), new = 3))
        assertEquals(CardTopic.UpToDate, topic(connected, queue(ImportStatus.Done)))
        assertEquals(CardTopic.None, cardTopic(connected, ImportQueue(), ImportPhase.Idle, 0, isUpToDate = false))
        assertEquals(CardTopic.Checking, cardTopic(connected, ImportQueue(), ImportPhase.Idle, 0, isUpToDate = false, isChecking = true))
        assertEquals("what was found is offered at once", CardTopic.NewPhotos, cardTopic(connected, ImportQueue(), ImportPhase.Idle, 2, isUpToDate = false, isChecking = true))
        assertEquals("nothing can be imported", CardTopic.None, topic(status(LinkState.Bluetooth(80)), queue(ImportStatus.Queued), ImportPhase.Waiting, 3))
        assertEquals(CardTopic.None, topic(null, new = 3))
    }
}
