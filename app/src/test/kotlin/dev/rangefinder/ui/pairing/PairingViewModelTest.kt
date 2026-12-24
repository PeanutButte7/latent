package dev.rangefinder.ui.pairing

import dev.rangefinder.camera.fake.FakeCameraConnector
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.fake.FakeCameraLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PairingViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setMain() = Dispatchers.setMain(dispatcher)

    @After
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.fakeLink() = FakeCameraLink(
        connector = FakeCameraConnector(
            encoder = { _, _, _, _ -> ByteArray(4) },
            dispatcher = dispatcher,
            timeSource = testScheduler.timeSource,
        ),
        scope = backgroundScope,
        startPaired = false,
    )

    /** Collects the state as the screen does, which is what makes the link scan. */
    private fun TestScope.shownViewModel(link: CameraLink) =
        PairingViewModel(link, DiagnosticsLog()).also { viewModel ->
            backgroundScope.launch { viewModel.state.collect {} }
            runCurrent()
        }

    private suspend fun PairingViewModel.awaitCameras(count: Int): List<DiscoveredCamera> =
        (state.first { it is PairingState.Searching && it.cameras.size == count } as PairingState.Searching).cameras

    private suspend inline fun <reified T : PairingState> PairingViewModel.await(): T =
        state.first { it is T } as T

    @Test
    fun `finds the camera and pairs`() = runTest(dispatcher) {
        val link = fakeLink()
        val viewModel = shownViewModel(link)
        assertEquals(PairingState.Searching(), viewModel.state.value)

        val camera = viewModel.awaitCameras(1).single()
        viewModel.pair(camera)
        runCurrent()
        assertEquals(PairingState.Pairing(camera), viewModel.state.value)

        assertEquals(PairingState.Paired("X100V"), viewModel.await<PairingState.Paired>())
        assertEquals("X100V", link.paired.value?.name)
    }

    @Test
    fun `camera outside pairing mode is listed last and cannot be paired`() = runTest(dispatcher) {
        val link = fakeLink()
        val viewModel = shownViewModel(link)
        val camera = viewModel.awaitCameras(3).last()
        assertFalse(camera.inPairingMode)

        viewModel.pair(camera)
        assertEquals(
            PairingState.Failed(camera, LinkError.CameraNotInPairingMode),
            viewModel.await<PairingState.Failed>(),
        )
        assertNull(link.paired.value)

        viewModel.searchAgain()
        assertEquals(3, viewModel.awaitCameras(3).size)
    }

    @Test
    fun `each failure is reported and retrying succeeds in the end`() = runTest(dispatcher) {
        val viewModel = shownViewModel(fakeLink())
        val camera = viewModel.awaitCameras(3).single { it.address == FakeCameraLink.FAULTY.address }

        FakeCameraLink.PAIRING_ERRORS.forEach { error ->
            viewModel.pair(camera)
            viewModel.await<PairingState.Pairing>()
            assertEquals(PairingState.Failed(camera, error), viewModel.await<PairingState.Failed>())
        }
        viewModel.pair(camera)
        assertEquals(PairingState.Paired(camera.name), viewModel.await<PairingState.Paired>())
    }

    @Test
    fun `cancelling a pairing goes back to searching`() = runTest(dispatcher) {
        val link = fakeLink()
        val viewModel = shownViewModel(link)
        viewModel.pair(viewModel.awaitCameras(1).single())
        advanceTimeBy(1_000)
        viewModel.searchAgain()
        runCurrent()
        assertEquals(PairingState.Searching(), viewModel.state.value)
        advanceTimeBy(5_000)
        assertNull(link.paired.value)
        assertTrue(viewModel.state.value is PairingState.Searching)
    }

    @Test
    fun `a search without results becomes slow`() = runTest(dispatcher) {
        val viewModel = shownViewModel(StubLink(fakeLink(), found = emptyFlow()))
        advanceTimeBy(PairingViewModel.SLOW_SEARCH)
        assertEquals(PairingState.Searching(slow = false), viewModel.state.value)
        runCurrent()
        assertEquals(PairingState.Searching(slow = true), viewModel.state.value)
    }

    @Test
    fun `a failing search can be repeated`() = runTest(dispatcher) {
        var attempts = 0
        val found = flow {
            if (attempts++ == 0) throw LinkException(LinkError.BluetoothLost)
            emit(listOf(FakeCameraLink.FAULTY))
        }
        val viewModel = shownViewModel(StubLink(fakeLink(), found))
        assertEquals(PairingState.Failed(null, LinkError.BluetoothLost), viewModel.state.value)
        viewModel.searchAgain()
        assertEquals(listOf(FakeCameraLink.FAULTY), viewModel.awaitCameras(1))
    }

    @Test
    fun `a stray timeout from the link is a failure, not a hang`() = runTest(dispatcher) {
        val link = StubLink(fakeLink(), emptyFlow()) { withTimeout(100) { awaitCancellation() } }
        val viewModel = shownViewModel(link)
        viewModel.pair(FakeCameraLink.FAULTY)
        assertEquals(LinkError.Timeout, viewModel.await<PairingState.Failed>().error)
    }

    private class StubLink(
        link: CameraLink,
        private val found: Flow<List<DiscoveredCamera>>,
        private val onPair: suspend () -> Unit = {},
    ) : CameraLink by link {
        override fun discover() = found
        override suspend fun pair(camera: DiscoveredCamera) = onPair()
    }
}
