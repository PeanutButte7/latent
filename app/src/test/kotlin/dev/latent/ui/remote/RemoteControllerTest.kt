package dev.latent.ui.remote

import dev.latent.camera.Camera
import dev.latent.camera.CameraConnector
import dev.latent.camera.CameraException
import dev.latent.camera.CameraMode
import dev.latent.camera.CameraOrientation
import dev.latent.camera.CameraRemote
import dev.latent.camera.CaptureResult
import dev.latent.camera.ConnectParams
import dev.latent.camera.ConnectStatus
import dev.latent.camera.DisconnectReason
import dev.latent.camera.FocusState
import dev.latent.camera.RemoteSetting
import dev.latent.camera.SettingId
import dev.latent.camera.SettingOption
import dev.latent.camera.SocketProvider
import dev.latent.camera.fake.FakeCamera
import dev.latent.camera.fake.FakeCameraConnector
import dev.latent.camera.fake.FakeCameraRemote
import dev.latent.camera.fake.X100VSettings
import dev.latent.link.BlockReason
import dev.latent.link.CameraLink
import dev.latent.link.LinkError
import dev.latent.link.LinkException
import dev.latent.link.LinkState
import dev.latent.link.ShutterAction
import dev.latent.link.fake.FakeCameraLink
import dev.latent.settings.LiveViewTurn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteControllerTest {
    /** Records Bluetooth shutter actions, and can be told to fail the next Wi-Fi attempt. */
    private class TestLink(private val fake: FakeCameraLink) : CameraLink by fake {
        val shutter = mutableListOf<ShutterAction>()
        var nextFailure: LinkError? = null
        var attempts = 0

        override suspend fun openWifi(): Camera {
            attempts++
            nextFailure?.let {
                nextFailure = null
                throw LinkException(it)
            }
            return fake.openWifi()
        }

        override suspend fun bluetoothShutter(action: ShutterAction) {
            shutter += action
            fake.bluetoothShutter(action)
        }
    }

    /** What a real camera does now and then. */
    private class Quirks {
        var remoteRefusals = 0
        var captureRefusals = 0
        var hasRemote = true

        /** The file name and preview of a photo take their time. */
        var slowDetails = false
    }

    private class QuirkyCamera(val fake: FakeCamera, private val quirks: Quirks) : Camera by fake {
        override val info get() = fake.info.copy(supportsRemote = quirks.hasRemote)

        override suspend fun openRemote(): CameraRemote {
            if (quirks.remoteRefusals > 0) {
                quirks.remoteRefusals--
                throw CameraException.Rejected(0x2019, "Busy")
            }
            val remote = fake.openRemote()
            return object : CameraRemote by remote {
                override suspend fun capture(): CaptureResult {
                    if (quirks.captureRefusals > 0) {
                        quirks.captureRefusals--
                        throw CameraException.Rejected(0x2002, "No photo")
                    }
                    return remote.capture().let { if (quirks.slowDetails) CaptureResult(null) else it }
                }

                override suspend fun lastCapturePreview(): ByteArray? {
                    if (quirks.slowDetails) delay(5.seconds)
                    return remote.lastCapturePreview()
                }

                override suspend fun lastCaptureHandle() = remote.lastCaptureHandle()
            }
        }
    }

    private class Setup(
        val link: TestLink,
        val controller: RemoteController,
        val events: List<RemoteEvent>,
        val quirks: Quirks,
        /** Orientations to be remembered for next time. */
        val learned: List<CameraOrientation>,
    ) {
        suspend fun shoot(): LastShot {
            val before = state.lastShot
            controller.pressShutter()
            controller.press.up()
            return controller.state.first { it.lastShot !== before && !it.capturing }.lastShot!!
        }

        val state get() = controller.state.value
        val camera get() = ((link.state.value as LinkState.Wifi).camera as QuirkyCamera).fake
        suspend fun remote(): FakeCameraRemote = camera.openRemote()
        suspend fun lose() {
            camera.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
            yield()
            controller.state.first { !it.live }
        }
        suspend fun goLive() {
            controller.onResume(permitted = true)
            controller.state.first { it.live && it.settings.isNotEmpty() }
        }
    }

    private fun TestScope.setup(focusFailureRate: Float = 0f, reportsTurns: Boolean = true): Setup {
        val quirks = Quirks()
        val fake = FakeCameraConnector(
            // Just enough of a JPEG to carry an orientation.
            encoder = { _, _, _, _ -> byteArrayOf(-1, -40, -1, -39) },
            dispatcher = StandardTestDispatcher(testScheduler),
            timeSource = testScheduler.timeSource,
            focusFailureRate = focusFailureRate,
            reportsTurns = reportsTurns,
        )
        val link = TestLink(
            FakeCameraLink(
                connector = object : CameraConnector {
                    override suspend fun connect(
                        sockets: SocketProvider,
                        params: ConnectParams,
                        onStatus: (ConnectStatus) -> Unit,
                    ) = QuirkyCamera(fake.connect(sockets, params, onStatus), quirks)
                },
                scope = backgroundScope,
                startPaired = true,
            ),
        )
        val learned = mutableListOf<CameraOrientation>()
        val controller =
            RemoteController(link, backgroundScope, backgroundScope, testScheduler.timeSource, onHeld = learned::add)
        val events = mutableListOf<RemoteEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.events.toList(events) }
        return Setup(link, controller, events, quirks, learned)
    }

    private fun option(options: List<SettingOption>, label: String) = options.first { it.label == label }

    @Test
    fun `entering brings the link up, step by step, to live view`() = runTest {
        val s = setup()
        val seen = mutableListOf<LinkState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            s.controller.state.collect { if (seen.lastOrNull() != it.link) seen += it.link }
        }
        assertEquals(Phase.Connecting, s.state.phase)
        assertFalse(s.state.canShoot)
        s.goLive()
        assertEquals(LinkState.Searching, seen.first())
        assertEquals(3, seen.count { it is LinkState.WifiStarting })
        assertEquals(CameraMode.Remote, s.camera.mode.value)
        assertEquals(412, s.state.status.shotsRemaining)
        assertEquals(78, s.state.batteryPercent)
        assertNotNull(s.controller.frames.first())
    }

    @Test
    fun `the shutter works over bluetooth before live view is up`() = runTest {
        val s = setup()
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.blind }
        assertTrue(s.controller.pressShutter())
        s.controller.press.up()
        assertFalse("busy while shooting", s.controller.pressShutter())
        advanceTimeBy(600)
        assertEquals(listOf(ShutterAction.FullPress, ShutterAction.Release), s.link.shutter)

        s.link.shutter.clear()
        assertTrue(s.controller.pressShutter())
        advanceTimeBy(300)
        s.controller.press.cancel()
        advanceTimeBy(300)
        assertEquals(listOf(ShutterAction.HalfPress, ShutterAction.Release), s.link.shutter)
    }

    @Test
    fun `a half-press begun over bluetooth is finished over bluetooth`() = runTest {
        val s = setup()
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.blind }
        s.controller.pressShutter()
        s.controller.state.first { it.live }
        s.controller.press.up()
        advanceTimeBy(1_000)
        assertEquals(
            listOf(ShutterAction.HalfPress, ShutterAction.FullPress, ShutterAction.Release),
            s.link.shutter,
        )
    }

    @Test
    fun `a failed attempt says why and does not retry by itself`() = runTest {
        val s = setup()
        s.link.nextFailure = LinkError.WifiJoinDeclined
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.phase is Phase.Failed }
        // The system dialog closing resumes the screen. That must not open the dialog again.
        s.controller.onResume(permitted = true)
        advanceTimeBy(5_000)
        assertEquals(Phase.Failed(LinkError.WifiJoinDeclined), s.state.phase)
        assertTrue("can still shoot over Bluetooth", s.state.canShoot)

        s.controller.connect()
        s.controller.state.first { it.live }
    }

    @Test
    fun `without permission it stays off wifi`() = runTest {
        val s = setup()
        s.controller.onResume(permitted = false)
        advanceTimeBy(5_000)
        assertEquals(Phase.Blocked(BlockReason.MissingPermission), s.state.phase)
        assertTrue(s.state.link is LinkState.Bluetooth)
        s.controller.onStop()
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.live }
    }

    @Test
    fun `a permission given next to the screen is enough`() = runTest {
        val s = setup()
        s.controller.onResume(permitted = false)
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.live }
    }

    @Test
    fun `a camera without remote control says so and keeps its connection`() = runTest {
        val s = setup()
        s.quirks.hasRemote = false
        s.controller.onResume(permitted = true)
        s.controller.state.first { it.phase != Phase.Connecting }
        advanceTimeBy(30_000)
        assertEquals(Phase.Unsupported, s.state.phase)
        assertEquals(1, s.link.attempts)
        assertTrue(s.state.link is LinkState.Wifi)
    }

    @Test
    fun `a half-press ends in the mode it began in`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.pressShutter()
        advanceTimeBy(600)
        s.controller.setMode(ShootingMode.Video)
        assertEquals(ShootingMode.Photo, s.state.mode)
        s.controller.press.cancel()
        s.controller.setMode(ShootingMode.Video)
        assertEquals(ShootingMode.Video, s.state.mode)
    }

    @Test
    fun `coming back from the viewer reopens remote mode`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.onOpeningViewer()
        s.camera.openGallery()
        s.controller.onStop()
        advanceTimeBy(5_000)
        assertEquals("left alone while the viewer is open", CameraMode.Gallery, s.camera.mode.value)

        s.goLive()
        assertEquals(CameraMode.Remote, s.camera.mode.value)
        assertTrue(s.events.isEmpty())
    }

    @Test
    fun `a stale remote is reopened and the command retried without a message`() = runTest {
        val s = setup()
        s.goLive()
        s.camera.openGallery()
        val acros = option(X100VSettings.filmSimulations, "Acros")
        s.controller.set(SettingId.FilmSimulation, acros)
        advanceTimeBy(2_000)
        assertEquals(CameraMode.Remote, s.camera.mode.value)
        assertEquals(acros, s.remote().settings.value[SettingId.FilmSimulation]?.current)
        assertTrue(s.state.live)
        assertTrue(s.events.isEmpty())
    }

    @Test
    fun `when something else keeps the camera, live view pauses and can be resumed`() = runTest {
        val s = setup()
        s.goLive()
        s.camera.openGallery()
        advanceTimeBy(1_500)
        assertEquals(Phase.Paused, s.state.phase)
        s.controller.connect()
        s.controller.state.first { it.live }
    }

    @Test
    fun `a new value shows at once and stays`() = runTest {
        val s = setup()
        s.goLive()
        val iso = option(X100VSettings.isos, "800")
        val shown = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            s.controller.state.collect { state ->
                val label = state.settings[SettingId.Iso]?.current?.label
                if (shown.lastOrNull() != label) shown += label
            }
        }
        s.controller.set(SettingId.Iso, iso)
        assertEquals("800", s.state.settings[SettingId.Iso]?.current?.label)
        advanceTimeBy(2_000)
        assertEquals(listOf("Auto", "800"), shown)
        assertEquals(iso, s.remote().settings.value[SettingId.Iso]?.current)
    }

    @Test
    fun `a refused value goes back to the camera's own and says so`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.set(SettingId.Iso, SettingOption(raw = 999, label = "999"))
        assertEquals("999", s.state.settings[SettingId.Iso]?.current?.label)
        advanceTimeBy(200)
        assertEquals("Auto", s.state.settings[SettingId.Iso]?.current?.label)
        assertEquals(listOf(RemoteEvent.SettingRefused(SettingId.Iso, "999")), s.events)
    }

    @Test
    fun `read-only settings have no dial, and turning a real dial shows up`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.toggleDial(SettingId.Aperture)
        assertNull(s.state.openDial)
        s.remote().turnDial(SettingId.Aperture, option(X100VSettings.apertures, "f/8"))
        runCurrent()
        assertEquals("f/8", s.state.settings[SettingId.Aperture]?.current?.label)

        s.controller.toggleDial(SettingId.Iso)
        assertEquals(SettingId.Iso, s.state.openDial)
        s.controller.toggleDial(SettingId.Iso)
        assertNull(s.state.openDial)
    }

    @Test
    fun `a lost link says so and comes back by itself, once`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.toggleDial(SettingId.Iso)
        s.lose()
        assertEquals(Phase.Connecting, s.state.phase)
        assertTrue(s.state.reconnecting)
        assertNull(s.state.openDial)
        s.controller.state.first { it.live }
        assertFalse(s.state.reconnecting)
        assertNotNull(s.controller.frames.first())

        s.lose()
        assertEquals("it would only go on like this", Phase.Lost, s.state.phase)
        advanceTimeBy(5_000)
        assertEquals("waits for the user", Phase.Lost, s.state.phase)

        s.controller.connect()
        s.controller.state.first { it.live }
        assertNotNull(s.controller.frames.first())
    }

    @Test
    fun `a link that held for a while is brought back again`() = runTest {
        val s = setup()
        s.goLive()
        repeat(3) {
            advanceTimeBy(20_000)
            s.lose()
            s.controller.state.first { it.live }
        }
    }

    @Test
    fun `when it cannot come back it says why and stops`() = runTest {
        val s = setup()
        s.goLive()
        s.link.nextFailure = LinkError.BluetoothLost
        s.lose()
        s.controller.state.first { it.phase !is Phase.Connecting }
        advanceTimeBy(30_000)
        assertEquals(Phase.Failed(LinkError.BluetoothLost), s.state.phase)
    }

    @Test
    fun `one refusal to open remote mode does not cost the session`() = runTest {
        val s = setup()
        s.quirks.remoteRefusals = 1
        s.goLive()
        assertEquals(1, s.link.attempts)
        assertEquals(0, s.quirks.remoteRefusals)
    }

    @Test
    fun `a refused photo leaves live view running and the button usable`() = runTest {
        val s = setup()
        s.goLive()
        s.quirks.captureRefusals = 1
        s.controller.pressShutter()
        s.controller.press.up()
        s.controller.state.first { !it.capturing }
        assertTrue(RemoteEvent.CaptureFailed in s.events)
        assertTrue(s.state.live)
        assertTrue(s.state.canShoot)
        assertEquals(1, s.link.attempts)
    }

    @Test
    fun `the next photo does not wait for the preview of the last one`() = runTest {
        val s = setup()
        s.quirks.slowDetails = true
        s.goLive()
        repeat(2) {
            assertTrue(s.controller.pressShutter())
            s.controller.press.up()
            assertTrue(s.state.capturing)
            s.controller.state.first { !it.capturing }
        }
        assertNull(s.state.lastShot)
        assertEquals(2, s.state.shots)
        assertEquals(410, s.state.status.shotsRemaining)
        val shot = s.controller.state.first { it.lastShot?.handle != null }.lastShot!!
        advanceTimeBy(30_000)
        assertTrue("never back to an older one", s.state.lastShot!!.handle!!.value >= shot.handle!!.value)
    }

    @Test
    fun `the shot remembers how it was shown`() = runTest {
        val s = setup()
        s.goLive()
        s.remote().turn(CameraOrientation.TurnedRight)
        runCurrent()
        assertEquals(CameraOrientation.TurnedRight, s.state.orientation)
        s.controller.showTurned(LiveViewTurn.TurnedLeft)
        assertEquals(CameraOrientation.TurnedLeft, s.state.orientation)
        s.controller.pressShutter()
        s.controller.press.up()
        s.controller.showTurned(LiveViewTurn.Auto)
        val shot = s.controller.state.first { it.lastShot != null }.lastShot!!
        assertEquals(CameraOrientation.TurnedLeft, shot.orientation)
    }

    @Test
    fun `without a live signal the frame turns with each photo`() = runTest {
        val s = setup(reportsTurns = false)
        s.controller.startFrom(CameraOrientation.TurnedLeft)
        assertEquals("as last time", CameraOrientation.TurnedLeft, s.state.orientation)
        s.goLive()
        assertEquals(CameraOrientation.TurnedLeft, s.state.orientation)

        s.remote().turn(CameraOrientation.TurnedRight)
        runCurrent()
        assertEquals("not known yet", CameraOrientation.TurnedLeft, s.state.orientation)
        val shot = s.shoot()
        assertEquals(CameraOrientation.TurnedRight, s.state.orientation)
        assertEquals("the photo itself is not a photo late", CameraOrientation.TurnedRight, shot.orientation)

        s.remote().turn(CameraOrientation.Landscape)
        s.controller.showTurned(LiveViewTurn.TurnedLeft)
        s.shoot()
        assertEquals("a choice by hand holds", CameraOrientation.TurnedLeft, s.state.orientation)
        s.controller.showTurned(LiveViewTurn.Auto)
        assertEquals("and has not kept us from learning", CameraOrientation.TurnedRight, s.learned.first())
        assertEquals(CameraOrientation.Landscape, s.state.orientation)
        assertEquals(CameraOrientation.Landscape, s.learned.last())

        s.controller.onStop()
        assertEquals("known beyond the end of live view", CameraOrientation.Landscape, s.state.orientation)
    }

    @Test
    fun `a live signal outweighs the photos and is there for next time`() = runTest {
        val s = setup()
        s.goLive()
        s.remote().turn(CameraOrientation.TurnedLeft)
        s.controller.pressShutter()
        s.controller.press.up()
        advanceTimeBy(700) // Taken, but its preview is still to come.
        s.remote().turn(CameraOrientation.Landscape)
        advanceTimeBy(5_000)
        assertNotNull(s.state.lastShot)
        assertEquals(CameraOrientation.Landscape, s.state.orientation)
        s.controller.startFrom(CameraOrientation.TurnedRight)
        assertEquals("too late to matter", CameraOrientation.Landscape, s.state.orientation)
        assertEquals(CameraOrientation.Landscape, s.learned.last())
    }

    @Test
    fun `a tap on the shutter takes a photo and updates the thumbnail`() = runTest {
        val s = setup()
        s.goLive()
        assertTrue(s.controller.pressShutter())
        s.controller.press.up()
        assertTrue(s.state.capturing)
        val shot = s.controller.state.first { it.lastShot != null }.lastShot!!
        assertNotNull(shot.handle)
        assertNotNull(shot.preview)
        assertFalse(s.state.capturing)
        assertEquals(411, s.state.status.shotsRemaining)
        assertEquals(listOf<RemoteEvent>(RemoteEvent.ShutterFired), s.events)
    }

    @Test
    fun `leaving during a half-press lets go of it`() = runTest {
        val s = setup()
        s.goLive()
        val remote = s.remote()
        s.controller.pressShutter()
        advanceTimeBy(600)
        assertEquals(FocusState.Locked, remote.status.value.focus)
        assertEquals(listOf<RemoteEvent>(RemoteEvent.FocusLocked), s.events)
        s.controller.onStop()
        runCurrent()
        assertEquals(FocusState.Idle, remote.status.value.focus)
    }

    @Test
    fun `focus point follows the camera and then goes away`() = runTest {
        val locked = setup()
        locked.goLive()
        locked.controller.focusAt(0.2f, 0.7f)
        assertEquals(FocusState.Focusing, locked.state.focusPoint?.state)
        advanceTimeBy(300)
        assertEquals(FocusState.Locked, locked.state.focusPoint?.state)
        advanceTimeBy(1_500)
        assertNull(locked.state.focusPoint)

        val failing = setup(focusFailureRate = 1f)
        failing.goLive()
        failing.controller.focusAt(0.2f, 0.7f)
        advanceTimeBy(300)
        assertEquals(FocusState.Failed, failing.state.focusPoint?.state)
        assertEquals(listOf<RemoteEvent>(RemoteEvent.FocusFailed), failing.events)
    }

    @Test
    fun `video mode starts and stops a recording`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.setMode(ShootingMode.Video)
        s.controller.pressShutter()
        s.controller.press.up()
        s.controller.state.first { it.recording && !it.busy }
        advanceTimeBy(3_000)
        assertEquals(3, s.state.recordingSince!!.elapsedNow().inWholeSeconds)
        s.controller.setMode(ShootingMode.Photo)
        assertEquals("no switching while recording", ShootingMode.Video, s.state.mode)
        s.controller.pressShutter()
        s.controller.press.up()
        s.controller.state.first { !it.recording && !it.busy }
        assertNull(s.state.recordingSince)
    }

    @Test
    fun `one press during a photo is kept for right after it`() = runTest {
        val s = setup()
        s.goLive()
        repeat(4) {
            assertTrue(s.controller.pressShutter())
            s.controller.press.up()
        }
        assertEquals("each press is felt", 4, s.events.count { it == RemoteEvent.ShutterFired })
        advanceTimeBy(10_000)
        assertEquals("but they do not pile up", 2, s.state.shots)
        assertEquals(410, s.state.status.shotsRemaining)
        assertEquals(2, s.state.exposures)
        assertTrue(s.state.canShoot)
    }

    @Test
    fun `a kept press is forgotten when the screen is left`() = runTest {
        val s = setup()
        s.goLive()
        repeat(2) {
            s.controller.pressShutter()
            s.controller.press.up()
        }
        s.controller.onStop()
        advanceTimeBy(10_000)
        assertEquals(1, s.state.shots)
    }

    @Test
    fun `the self-timer counts down, and the picture dims when it is over`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.set(SettingId.SelfTimer, s.state.settings.getValue(SettingId.SelfTimer).options.first { it.label == "2 s" })
        advanceTimeBy(500)
        val counts = mutableListOf<Int?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            s.controller.state.collect { if (counts.lastOrNull() != it.countdown) counts += it.countdown }
        }
        s.controller.pressShutter()
        s.controller.press.up()
        advanceTimeBy(1_900)
        assertEquals(0, s.state.exposures)
        assertFalse("no second press meanwhile", s.controller.pressShutter())
        advanceTimeBy(200)
        assertEquals(1, s.state.exposures)
        advanceTimeBy(5_000)
        assertEquals(listOf(2, 1, null), counts)
        assertEquals(1, s.state.exposures)
        assertEquals(listOf(RemoteEvent.ShutterFired, RemoteEvent.TimerTick, RemoteEvent.ShutterFired), s.events)
    }

    @Test
    fun `leaving ends the countdown`() = runTest {
        val s = setup()
        s.goLive()
        s.controller.set(SettingId.SelfTimer, s.state.settings.getValue(SettingId.SelfTimer).options.first { it.label == "10 s" })
        advanceTimeBy(500)
        s.controller.pressShutter()
        s.controller.press.up()
        advanceTimeBy(3_500)
        assertEquals(7, s.state.countdown)
        s.controller.onStop()
        runCurrent()
        assertNull(s.state.countdown)
        val events = s.events.size
        advanceTimeBy(20_000)
        assertEquals(events, s.events.size)
    }

    @Test
    fun `the last known settings show until the camera has its own, and cannot be changed`() = runTest {
        val s = setup()
        val before = X100VSettings.isos.first { it.label == "3200" }
        val remembered = mapOf(
            SettingId.Iso to RemoteSetting(SettingId.Iso, before, X100VSettings.isos),
            SettingId.Aperture to RemoteSetting(SettingId.Aperture, null, emptyList()),
        )
        val decoded = decodeSettings(encodeSettings(remembered) + "\nGone\ttrue\t1\tx\nnonsense")
        assertEquals(remembered.keys, decoded.keys)
        assertEquals(before, decoded.getValue(SettingId.Iso).current)
        assertEquals("locked stays locked", listOf(true, false), decoded.values.map { it.options.isNotEmpty() })
        assertTrue(decodeSettings("").isEmpty())

        s.controller.startFrom(decoded)
        s.controller.toggleDial(SettingId.Iso)
        assertNull(s.state.openDial)
        s.controller.set(SettingId.Iso, before)
        assertEquals("3200", s.state.settings[SettingId.Iso]?.current?.label)
        s.goLive()
        s.controller.state.first { it.settings.size > 2 }
        assertEquals("Auto", s.state.settings[SettingId.Iso]?.current?.label)
        s.controller.startFrom(decoded)
        assertEquals("too late", "Auto", s.state.settings[SettingId.Iso]?.current?.label)
    }
}
