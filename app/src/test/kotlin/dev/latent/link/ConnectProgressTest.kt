package dev.latent.link

import dev.latent.camera.Camera
import dev.latent.camera.fake.FakeCameraConnector
import dev.latent.link.WifiStep.AskingCamera
import dev.latent.link.WifiStep.Configuring
import dev.latent.link.WifiStep.JoiningNetwork
import dev.latent.link.WifiStep.WaitingForCameraConfirmation
import dev.latent.link.fake.FakeCameraLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectProgressTest {
    private class MemoryHistory : ConnectHistory {
        val times = mutableMapOf<Pair<String, WifiStep>, List<Duration>>()
        override fun load(camera: String, step: WifiStep) = times[camera to step].orEmpty()
        override fun save(camera: String, step: WifiStep, durations: List<Duration>) {
            times[camera to step] = durations
        }

        override fun forget(camera: String) {
            times.keys.removeAll { it.first == camera }
        }
    }

    /** Only [state] and [paired] matter here. */
    private class ScriptedLink : CameraLink {
        override val paired = MutableStateFlow<PairedCamera?>(PairedCamera(CAMERA, "X100V", "X100V"))
        override val state = MutableStateFlow<LinkState>(LinkState.Bluetooth())
        override val geotagging = MutableStateFlow<GeotagState>(GeotagState.Off)
        override fun discover() = throw UnsupportedOperationException()
        override suspend fun pair(camera: DiscoveredCamera) = Unit
        override suspend fun forget() = Unit
        override suspend fun openWifi(): Camera = awaitCancellation()
        override suspend fun closeWifi() = Unit
        override suspend fun bluetoothShutter(action: ShutterAction) = Unit
        override suspend fun setGeotagging(enabled: Boolean) = Unit
    }

    private inner class Setup(val test: TestScope, vararg known: Pair<WifiStep, List<Duration>>) {
        val history = MemoryHistory().apply { known.forEach { (step, times) -> save(CAMERA, step, times) } }
        val link = ScriptedLink()
        val progress = ConnectProgress(link, history, test.backgroundScope, test.testScheduler.timeSource)
        val fraction get() = progress.estimate.value?.fraction()

        init {
            test.runCurrent()
        }

        fun enter(step: WifiStep) {
            link.state.value = LinkState.WifiStarting(step)
            test.runCurrent()
        }

        /** Every 100 ms, what is shown while the step lasts. */
        fun during(step: WifiStep, time: Duration): List<Float?> {
            enter(step)
            return List((time / 100.milliseconds).toInt()) { fraction.also { test.advanceTimeBy(100) } }
        }

        fun succeed() {
            link.state.value = LinkState.Wifi(CAMERA_OBJECT)
            test.runCurrent()
        }
    }

    private val usual = arrayOf(
        AskingCamera to listOf(7.seconds), JoiningNetwork to listOf(7.seconds), Configuring to listOf(2.seconds),
    )

    private fun assertGrows(values: List<Float?>) {
        for ((a, b) in values.filterNotNull().zipWithNext()) assertTrue("$a then $b", b >= a)
        assertTrue(values.filterNotNull().all { it in 0f..0.96f })
    }

    @Test
    fun `the first connect is indeterminate and the next one is not`() = runTest {
        val setup = Setup(this)
        val first = setup.during(AskingCamera, 7.seconds) + setup.during(JoiningNetwork, 3.seconds) +
            setup.during(Configuring, 1.seconds)
        assertTrue(first.all { it == null })
        setup.succeed()
        assertNull(setup.progress.estimate.value)

        val second = setup.during(AskingCamera, 7.seconds) + setup.during(JoiningNetwork, 3.seconds) +
            setup.during(Configuring, 1.seconds)
        assertTrue(second.none { it == null })
        assertGrows(second)
        assertEquals(0f, second.first()!!, 0.001f)
        assertTrue("${second.last()}", second.last()!! > 0.9f)
        assertEquals(listOf(3.seconds, 3.seconds), run { setup.succeed(); setup.history.load(CAMERA, JoiningNetwork) })
    }

    @Test
    fun `steps that are quicker or slower than usual never turn it back`() = runTest {
        for (asking in listOf(1, 7, 15)) for (joining in listOf(1, 7, 15)) for (configuring in listOf(1, 2, 6)) {
            val setup = Setup(this, *usual)
            val shown = setup.during(AskingCamera, asking.seconds) + setup.during(JoiningNetwork, joining.seconds) +
                setup.during(Configuring, configuring.seconds)
            assertTrue("$asking $joining $configuring", shown.none { it == null })
            assertGrows(shown)
        }
    }

    @Test
    fun `a step that takes far too long makes it indeterminate for good`() = runTest {
        val setup = Setup(this, *usual)
        setup.during(AskingCamera, 7.seconds)
        val joining = setup.during(JoiningNetwork, 20.seconds)
        assertNotNull(joining[160])
        assertNull(joining.last())
        assertTrue(setup.during(Configuring, 1.seconds).all { it == null })
        // It counts all the same: this may be how long it takes from now on.
        setup.succeed()
        assertEquals(listOf(7.seconds, 20.seconds), setup.history.load(CAMERA, JoiningNetwork))
    }

    @Test
    fun `waiting for a person is not timed`() = runTest {
        val setup = Setup(this, *usual)
        setup.during(AskingCamera, 7.seconds)
        setup.during(JoiningNetwork, 7.seconds)
        setup.during(Configuring, 1.seconds)
        assertTrue(setup.during(WaitingForCameraConfirmation, 5.seconds).all { it == null })
        assertTrue(setup.during(Configuring, 1.seconds).all { it == null })
        setup.succeed()
        assertEquals(1, setup.history.load(CAMERA, Configuring).size)
    }

    @Test
    fun `starting over in the middle is indeterminate and teaches nothing`() = runTest {
        val setup = Setup(this, *usual)
        setup.during(AskingCamera, 7.seconds)
        setup.during(JoiningNetwork, 2.seconds)
        assertTrue(setup.during(AskingCamera, 7.seconds).all { it == null })
        setup.during(JoiningNetwork, 7.seconds)
        setup.succeed()
        assertEquals(1, setup.history.load(CAMERA, AskingCamera).size)
    }

    @Test
    fun `coming in halfway counts only what is left`() = runTest {
        val setup = Setup(this, *usual)
        val shown = setup.during(JoiningNetwork, 7.seconds) + setup.during(Configuring, 2.seconds)
        assertEquals(0f, shown.first()!!, 0.001f)
        assertGrows(shown)
        assertTrue(shown.last()!! > 0.85f)
    }

    @Test
    fun `an attempt that failed is forgotten and the next starts from nothing`() = runTest {
        val setup = Setup(this, *usual)
        setup.during(AskingCamera, 7.seconds)
        setup.link.state.value = LinkState.Failed(LinkError.Timeout)
        runCurrent()
        assertNull(setup.progress.estimate.value)
        assertEquals(1, setup.history.load(CAMERA, AskingCamera).size)
        assertEquals(0f, setup.during(AskingCamera, 1.seconds).first()!!, 0.001f)
    }

    @Test
    fun `one odd connect does not change what is typical`() {
        fun typical(vararg seconds: Int) = ConnectProgress.typical(seconds.map { it.seconds })
        assertNull(typical())
        assertEquals("rather early than late", 7.seconds, typical(7, 3))
        assertEquals(3.seconds, typical(7, 3, 3))
        assertEquals(3.seconds, typical(3, 3, 40, 2, 3))
    }

    @Test
    fun `only the last few connects count`() = runTest {
        val setup = Setup(this)
        repeat(8) {
            setup.during(AskingCamera, (it + 1).seconds)
            setup.succeed()
        }
        assertEquals((4..8).map { it.seconds }, setup.history.load(CAMERA, AskingCamera))
    }

    @Test
    fun `it follows the demo camera to the end`() = runTest {
        val link = FakeCameraLink(
            FakeCameraConnector(
                encoder = { _, _, _, _ -> ByteArray(4) },
                dispatcher = StandardTestDispatcher(testScheduler),
                timeSource = testScheduler.timeSource,
            ),
            backgroundScope, startPaired = true,
        )
        val progress = ConnectProgress(link, MemoryHistory(), backgroundScope, testScheduler.timeSource)
        link.state.first { it is LinkState.Bluetooth }
        link.openWifi()
        runCurrent()
        link.closeWifi()
        val opening = async { link.openWifi() }
        runCurrent()
        val shown = mutableListOf<Float?>()
        while (!opening.isCompleted) {
            shown += progress.estimate.value?.fraction()
            advanceTimeBy(500)
            runCurrent()
        }
        assertTrue("${shown.size}", shown.size in 31..33)
        assertTrue("$shown", shown.none { it == null })
        assertGrows(shown)
    }

    @Test
    fun `a camera that is forgotten leaves no times behind, and others keep theirs`() = runTest {
        val setup = Setup(this, WifiStep.AskingCamera to listOf(2.seconds))
        setup.history.save("other", WifiStep.AskingCamera, listOf(3.seconds))
        assertEquals(2, setup.history.times.size)
        setup.link.paired.value = null
        runCurrent()
        assertEquals(setOf("other" to WifiStep.AskingCamera), setup.history.times.keys)
    }

    private companion object {
        const val CAMERA = "02:00:00:01:00:56"
        val CAMERA_OBJECT = java.lang.reflect.Proxy.newProxyInstance(
            Camera::class.java.classLoader, arrayOf(Camera::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "equals" -> proxy === arguments[0]
                "hashCode" -> 1
                else -> "camera"
            }
        } as Camera
    }
}
