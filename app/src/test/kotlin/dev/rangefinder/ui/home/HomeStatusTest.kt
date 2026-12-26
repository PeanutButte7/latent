package dev.rangefinder.ui.home

import dev.rangefinder.link.BlockReason
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep
import dev.rangefinder.media.CameraFile
import dev.rangefinder.media.ImportEntry
import dev.rangefinder.media.ImportPhase
import dev.rangefinder.media.ImportQueue
import dev.rangefinder.media.ImportStatus
import dev.rangefinder.media.LibraryPhase
import dev.rangefinder.media.mediaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeStatusTest {
    @Test
    fun `Home asks for help only where the button to connect is not enough`() {
        fun status(link: LinkState, error: LinkError? = null, phase: LibraryPhase = LibraryPhase.Live) =
            connectionStatus(link, phase, true, error, false)
        val nearby = status(LinkState.Bluetooth(80))
        assertEquals(HomeState.Nearby, nearby.state)
        assertFalse(nearby.needsUser)
        assertTrue(nearby.linkAction == StatusAction.Connect && nearby.canUseLinkAction)

        val failed = status(LinkState.Bluetooth(80), LinkError.Timeout)
        assertEquals(HomeState.NotConnected, failed.state)
        assertTrue(failed.needsUser && failed.canUseLinkAction)
        assertNull("Connect is there already", failed.helpAction)
        assertEquals(StatusAction.TurnOnWifi, status(LinkState.Bluetooth(80), LinkError.PhoneWifiOff).helpAction)

        val away = status(LinkState.Searching)
        assertEquals(HomeState.Away, away.state)
        assertFalse(away.needsUser || away.canUseLinkAction)

        val asking = status(LinkState.WifiStarting(WifiStep.AskingCamera))
        assertFalse(asking.needsUser)
        assertEquals(StatusAction.CancelConnecting, asking.linkAction)
        val confirm = status(LinkState.WifiStarting(WifiStep.WaitingForCameraConfirmation))
        assertTrue(confirm.needsUser)
        assertNull(confirm.helpAction)
        assertEquals(confirm.text, confirm.helpTitle)

        assertEquals(StatusAction.TurnOnBluetooth, status(LinkState.Blocked(BlockReason.BluetoothOff)).helpAction)
    }

    @Test
    fun `the card is about the most pressing thing`() {
        val file = CameraFile(mediaInfo("A.JPG"))
        fun queue(status: ImportStatus) = ImportQueue(listOf(ImportEntry(file, automatic = false, status = status)))
        val blocked = connectionStatus(LinkState.Blocked(BlockReason.BluetoothOff), LibraryPhase.Offline, true, null, false)
        fun topic(
            status: ConnectionStatus? = null, queue: ImportQueue = ImportQueue(), phase: ImportPhase = ImportPhase.Idle, new: Int = 0,
        ) = cardTopic(status, queue, phase, new, isUpToDate = new == 0)
        assertEquals(CardTopic.Help, topic(blocked, queue(ImportStatus.Queued), ImportPhase.Waiting, 3))
        assertEquals(CardTopic.Importing, topic(null, queue(ImportStatus.Running), ImportPhase.Running, 3))
        assertEquals(CardTopic.ImportPaused, topic(null, queue(ImportStatus.Queued), ImportPhase.Waiting, 3))
        assertEquals(CardTopic.ImportProblems, topic(null, queue(ImportStatus.Failed), new = 1))
        assertEquals(CardTopic.NewPhotos, topic(null, queue(ImportStatus.Done), new = 3))
        assertEquals(CardTopic.UpToDate, topic(null, queue(ImportStatus.Done)))
        assertEquals(CardTopic.None, cardTopic(null, ImportQueue(), ImportPhase.Idle, 0, isUpToDate = false))
    }
}
