package dev.latent.link.real

import dev.latent.camera.Camera
import dev.latent.camera.CameraConnector
import dev.latent.camera.CameraException
import dev.latent.camera.ConnectParams
import dev.latent.camera.ConnectStatus
import dev.latent.camera.DisconnectReason
import dev.latent.camera.SocketProvider
import dev.latent.camera.fake.FakeCamera
import dev.latent.camera.fake.FakeCameraConnector
import dev.latent.link.BlockReason
import dev.latent.link.DiscoveredCamera
import dev.latent.link.GeotagState
import dev.latent.link.GeotagWait
import dev.latent.link.LinkError
import dev.latent.link.LinkException
import dev.latent.link.LinkState
import dev.latent.link.ShutterAction
import dev.latent.link.WifiStep
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LinkEngineTest {
    private val record = PairingRecord(
        FakeBody.ADDRESS, "X100V-1A2B", "X100V", Bytes.fromHex("a1b2c3d4"), serial = null,
    )

    private inner class Setup(
        val test: TestScope,
        paired: Boolean,
        secure: Boolean = false,
        connector: CameraConnector? = null,
        accessPoint: AccessPoint? = null,
    ) {
        val body = FakeBody(secure).apply { bonded = paired && secure }
        val radio = FakeRadio(body)
        val wifi = FakeWifi()
        val location = FakeLocation()
        val store = FakeStore(record.copy(accessPoint = accessPoint).takeIf { paired })
        val log = mutableListOf<String>()
        var params: ConnectParams? = null
        var inUse = false
        private val cameras = connector ?: FakeCameraConnector(
            encoder = { _, _, _, _ -> ByteArray(4) },
            dispatcher = StandardTestDispatcher(test.testScheduler),
            timeSource = test.testScheduler.timeSource,
        )
        val link = LinkEngine(
            scope = test.backgroundScope,
            radio = radio,
            wifi = wifi,
            location = location,
            store = store,
            connector = object : CameraConnector {
                override suspend fun connect(
                    sockets: SocketProvider,
                    params: ConnectParams,
                    onStatus: (ConnectStatus) -> Unit,
                ): Camera {
                    this@Setup.params = params
                    return cameras.connect(sockets, params, onStatus)
                }
            },
            phoneName = "Pixel",
            log = { tag, message -> log += "[$tag] $message" },
            clock = { test.currentTime },
            wantsReconnect = { inUse },
        )
        val states = mutableListOf<LinkState>()

        init {
            test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) {
                link.state.toList(states)
            }
        }

        val state get() = link.state.value
        val waitsFor get() = (link.geotagging.value as? GeotagState.Waiting)?.reason

        suspend fun connected() = apply { link.state.first { it is LinkState.Bluetooth } }
        suspend fun findCamera(): DiscoveredCamera = link.discover().first { it.isNotEmpty() }.single()
    }

    private suspend fun failureOf(block: suspend () -> Unit): LinkError? = try {
        block()
        null
    } catch (e: LinkException) {
        e.error
    }

    // ---- Pairing ----

    @Test
    fun `legacy pairing echoes the token, names the phone and is stored`() = runTest {
        val setup = Setup(this, paired = false)
        assertEquals(LinkState.Unpaired, setup.state)
        setup.link.pair(setup.findCamera())
        runCurrent()

        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertEquals(record, setup.store.record)
        assertEquals("X100V", setup.link.paired.value?.model)
        assertEquals(
            listOf(Fuji.legacyToken to "a1b2c3d4", Fuji.legacyIdentifier to "Pixel".encodeToByteArray().toHex()),
            setup.body.writes.take(2),
        )
        assertFalse(setup.body.bonded)
        assertEquals("the pairing connection is kept", 1, setup.body.connections.size)
        assertEquals(listOf(LinkState.Unpaired, LinkState.Bluetooth(80)), setup.states)
    }

    @Test
    fun `a camera that advertises no name is asked for it`() = runTest {
        val setup = Setup(this, paired = false)
        setup.body.advertised.value = setup.body.advertised.value!!.copy(name = null)
        setup.body.exposed += Fuji.deviceName
        setup.body.values[Fuji.deviceName] = "X-T5-1A2B".encodeToByteArray()
        setup.link.pair(setup.findCamera())
        assertEquals("X-T5-1A2B", setup.store.record?.name)
        assertEquals("X-T5", setup.store.record?.model)
    }

    @Test
    fun `secure pairing bonds first and acknowledges the status`() = runTest {
        val setup = Setup(this, paired = false, secure = true)
        setup.link.pair(setup.findCamera())
        assertTrue(setup.body.bonded)
        assertEquals("stale keys are dropped", listOf(FakeBody.ADDRESS), setup.radio.removedBonds)
        assertEquals(listOf("07960020"), setup.body.written(Fuji.secureStatus))
        assertEquals(listOf("0a00"), setup.body.written(Fuji.geotagInterval))
        assertTrue(setup.body.subscriptions.containsAll(Fuji.secureSubscriptions.map { it.ref }))
    }

    @Test
    fun `failed pairing shows briefly and leaves nothing behind`() = runTest {
        val setup = Setup(this, paired = false)
        setup.body.rejectedWrites += Fuji.legacyToken
        val camera = setup.findCamera()
        assertEquals(LinkError.PairingRejected, failureOf { setup.link.pair(camera) })
        assertEquals(LinkState.Failed(LinkError.PairingRejected), setup.state)
        advanceTimeBy(5_000)
        assertEquals(LinkState.Unpaired, setup.state)
        assertNull(setup.store.record)
        assertFalse(setup.body.connection.isOpen)

        assertEquals(
            LinkError.CameraNotInPairingMode,
            failureOf { setup.link.pair(camera.copy(inPairingMode = false)) },
        )
    }

    @Test
    fun `cancelled pairing closes the connection`() = runTest {
        val setup = Setup(this, paired = false)
        val camera = setup.findCamera()
        setup.body.on.value = false
        val pairing = launch { setup.link.pair(camera) }
        runCurrent()
        assertEquals(1, setup.radio.connecting)
        pairing.cancel()
        runCurrent()
        assertEquals(0, setup.radio.connecting)
        assertEquals(LinkState.Unpaired, setup.state)
    }

    @Test
    fun `pairing again replaces the background connection`() = runTest {
        val setup = Setup(this, paired = true).connected()
        val old = setup.body.connection
        setup.link.pair(setup.findCamera())
        runCurrent()
        assertFalse(old.isOpen)
        assertEquals(2, setup.body.connections.size)
        assertTrue(setup.state is LinkState.Bluetooth)
    }

    @Test
    fun `forgetting drops everything`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.link.openWifi()
        assertFalse(setup.wifi.forgotten)
        setup.link.forget()
        runCurrent()
        assertEquals(LinkState.Unpaired, setup.state)
        assertNull(setup.link.paired.value)
        assertNull(setup.store.record)
        assertTrue("the address of its access point", setup.wifi.forgotten)
        assertTrue(setup.wifi.leases.single().released)
        assertFalse(setup.body.connection.isOpen)
        advanceTimeBy(600_000)
        assertEquals(1, setup.body.connections.size)
    }

    // ---- Background link ----

    @Test
    fun `stored pairing is there at once and survives power cycles`() = runTest {
        val setup = Setup(this, paired = true)
        assertEquals("X100V-1A2B", setup.link.paired.value?.name)
        assertEquals(LinkState.Searching, setup.state)
        setup.connected()

        setup.body.powerOff()
        advanceTimeBy(3_600_000)
        assertEquals(LinkState.Searching, setup.state)
        setup.body.on.value = true
        runCurrent()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertEquals(listOf("a1b2c3d4", "a1b2c3d4"), setup.body.written(Fuji.legacyToken))
    }

    @Test
    fun `radio status blocks the link and unblocks it again`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.radio.status.value = RadioStatus.BluetoothOff
        runCurrent()
        assertEquals(LinkState.Blocked(BlockReason.BluetoothOff), setup.state)
        assertFalse(setup.body.connection.isOpen)
        setup.radio.status.value = RadioStatus.MissingPermission
        runCurrent()
        assertEquals(LinkState.Blocked(BlockReason.MissingPermission), setup.state)
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        setup.radio.status.value = RadioStatus.Ready
        setup.connected()
    }

    @Test
    fun `a camera that forgot the phone is reported once and retried slowly`() = runTest {
        val setup = Setup(this, paired = true)
        setup.body.rejectedWrites += Fuji.legacyToken
        advanceTimeBy(600_000)
        val failures = setup.states.count { it is LinkState.Failed }
        assertEquals(1, failures)
        assertEquals(LinkState.Searching, setup.state)
        assertTrue("${setup.body.connections.size}", setup.body.connections.size in 5..15)
        assertTrue(setup.body.connections.none { it.isOpen })
    }

    @Test
    fun `secure camera without a bond is not bonded behind the user's back`() = runTest {
        val setup = Setup(this, paired = true, secure = true)
        setup.body.bonded = false
        runCurrent()
        assertEquals(LinkState.Failed(LinkError.PairingRejected), setup.state)
        assertFalse(setup.body.bonded)
    }

    @Test
    fun `time is written when the camera asks, but not in a loop`() = runTest {
        val setup = Setup(this, paired = true).connected()
        repeat(3) { setup.body.connection.notify(Fuji.timeRequest, 2, 0) }
        runCurrent()
        assertEquals(1, setup.body.written(Fuji.time).size)
        assertEquals(14, setup.body.written(Fuji.time).single().length)
        advanceTimeBy(10_000)
        setup.body.connection.notify(Fuji.timeRequest, 2, 0)
        runCurrent()
        assertEquals(2, setup.body.written(Fuji.time).size)
    }

    @Test
    fun `shutter sends command and parameter`() = runTest {
        val setup = Setup(this, paired = true).connected()
        ShutterAction.entries.forEach { setup.link.bluetoothShutter(it) }
        assertEquals(
            listOf("0100", "0300", "0100", "0200", "0100", "0000"),
            setup.body.written(Fuji.shutter),
        )
        setup.body.powerOff()
        runCurrent()
        assertEquals(
            LinkError.BluetoothLost,
            failureOf { setup.link.bluetoothShutter(ShutterAction.FullPress) },
        )
    }

    // ---- Geotagging ----

    @Test
    fun `location is sent once per request, and only while enabled`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        setup.location.fix.value = GeoFix(47.5, 19.0, 100.0, currentTime)
        runCurrent()
        assertEquals(GeotagState.Off, setup.link.geotagging.value)
        assertEquals(0, setup.body.written(Fuji.geotag).size)

        setup.link.setGeotagging(true)
        runCurrent()
        assertEquals(GeotagState.Active(currentTime), setup.link.geotagging.value)
        assertEquals(1, setup.body.written(Fuji.geotag).size)
        advanceTimeBy(20_000)
        assertEquals("no request, nothing sent", 1, setup.body.written(Fuji.geotag).size)
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        runCurrent()
        assertEquals(2, setup.body.written(Fuji.geotag).size)

        setup.body.powerOff()
        runCurrent()
        assertEquals(GeotagWait.Camera, setup.waitsFor)
        setup.link.setGeotagging(false)
        runCurrent()
        assertEquals(GeotagState.Off, setup.link.geotagging.value)
    }

    @Test
    fun `neither the pairing token, the location nor what identifies the camera is logged`() = runTest {
        val setup = Setup(this, paired = false)
        setup.link.pair(setup.findCamera())
        setup.link.openWifi()
        setup.link.closeWifi()
        setup.link.setGeotagging(true)
        setup.location.fix.value = GeoFix(47.4979, 19.0402, 102.4, currentTime)
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        runCurrent()
        setup.link.forget()
        val geotag = setup.body.written(Fuji.geotag).single()
        for (secret in listOf("a1b2c3d4", geotag.take(8), geotag.drop(8).take(8), "47.49", "19.04", "1A2B", "AA:BB")) {
            assertTrue(secret, setup.log.none { secret in it })
        }
    }

    @Test
    fun `a camera without battery service is mentioned once`() = runTest {
        val setup = Setup(this, paired = true)
        setup.body.exposed -= Fuji.battery
        setup.connected()
        assertEquals(1, setup.log.count { "no battery" in it })

        val unreadable = Setup(this, paired = true)
        unreadable.body.values -= Fuji.battery
        unreadable.connected()
        assertTrue("still listens for changes", Fuji.battery in unreadable.body.subscriptions)
    }

    @Test
    fun `old locations and missing permission keep geotagging waiting`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.link.setGeotagging(true)
        setup.location.access.value = LocationAccess.NoPermission
        setup.location.fix.value = GeoFix(47.5, 19.0, null, currentTime - 3_600_000)
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        runCurrent()
        assertEquals(GeotagWait.LocationPermission, setup.waitsFor)
        assertTrue(setup.location.looks.isEmpty())
        setup.location.access.value = LocationAccess.Available
        runCurrent()
        assertEquals(GeotagWait.Fix, setup.waitsFor)
        setup.location.fix.value = GeoFix(47.5, 19.0, null, currentTime)
        advanceTimeBy(31_000)
        assertTrue(setup.link.geotagging.value is GeotagState.Active)
    }

    @Test
    fun `without a location the state says so, since when, and what was sent last`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.link.setGeotagging(true)
        setup.location.fix.value = GeoFix(47.5, 19.0, null, currentTime)
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        runCurrent()
        val sent = (setup.link.geotagging.value as GeotagState.Active).lastSyncMillis

        setup.location.fix.value = null
        setup.location.moved.emit(Unit)
        advanceTimeBy(6 * 60_000)
        val asked = currentTime
        setup.body.connection.notify(Fuji.geotagRequest, 1, 0)
        runCurrent()
        // It may have offered one unasked in between, which is as good as a request.
        val waiting = setup.link.geotagging.value as GeotagState.Waiting
        assertEquals(GeotagWait.Fix, waiting.reason)
        assertTrue(waiting.sinceMillis in sent..asked)
        assertTrue(waiting.lastSyncMillis!! >= sent)
        advanceTimeBy(60_000)
        assertEquals("the time it began is kept", waiting, setup.link.geotagging.value)
    }

    @Test
    fun `what keeps the location from the app is told apart, and does not matter in Wi-Fi mode`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.link.setGeotagging(true)
        for ((access, reason) in listOf(
            LocationAccess.SwitchedOff to GeotagWait.LocationOff,
            LocationAccess.NotInBackground to GeotagWait.Background,
            LocationAccess.NoService to GeotagWait.Service,
            LocationAccess.Available to GeotagWait.Request,
        )) {
            setup.location.access.value = access
            runCurrent()
            assertEquals(reason, setup.waitsFor)
        }
        setup.location.access.value = LocationAccess.SwitchedOff
        setup.link.openWifi()
        runCurrent()
        assertEquals(GeotagWait.Wifi, setup.waitsFor)
        assertTrue("nothing looks for the location meanwhile", setup.location.looks.isEmpty())
    }

    // ---- Wi-Fi ----

    @Test
    fun `wifi handover goes through every step`() = runTest {
        val setup = Setup(this, paired = true, secure = true).connected()
        val camera = setup.link.openWifi()

        assertEquals(LinkState.Wifi(camera), setup.state)
        assertEquals(
            WifiStep.entries - WifiStep.WaitingForCameraConfirmation,
            setup.states.filterIsInstance<LinkState.WifiStarting>().map { it.step },
        )
        assertEquals(listOf("0400"), setup.body.written(Fuji.wifiTrigger))
        assertEquals("FUJIFILM-X100V-1A2B", setup.wifi.joined?.ssid)
        assertEquals("secret123", setup.wifi.joined?.password)
        assertTrue(setup.params!!.viaBluetoothHandover)
        assertEquals("10.0.0.1", setup.params!!.host)
        assertArrayEquals(setup.store.clientGuid(), setup.params!!.clientGuid)
        assertSame(camera, setup.link.openWifi())

        // The camera may drop Bluetooth now.
        setup.body.powerOff()
        runCurrent()
        assertEquals(LinkState.Wifi(camera), setup.state)
        setup.link.closeWifi()
        assertEquals(LinkState.Searching, setup.state)
        assertEquals(DisconnectReason.ClosedByApp, camera.disconnected.value)
        assertTrue(setup.wifi.leases.single().released)
        assertTrue(setup.log.none { "secret123" in it || "secret123".encodeToByteArray().toHex() in it })
    }

    @Test
    fun `with the phone's wifi off the camera is left alone`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.wifi.isOn = false
        assertEquals(LinkError.PhoneWifiOff, failureOf { setup.link.openWifi() })
        assertEquals(LinkState.Failed(LinkError.PhoneWifiOff), setup.state)
        assertEquals(0, setup.body.written(Fuji.wifiTrigger).size)
        setup.wifi.isOn = true
        assertEquals(LinkState.Wifi(setup.link.openWifi()), setup.state)
    }

    @Test
    fun `once joined it no longer says joining`() = runTest {
        val connector = object : CameraConnector {
            override suspend fun connect(
                sockets: SocketProvider,
                params: ConnectParams,
                onStatus: (ConnectStatus) -> Unit,
            ): Camera {
                onStatus(ConnectStatus.OpeningSocket)
                awaitCancellation()
            }
        }
        val setup = Setup(this, paired = true, connector = connector).connected()
        val opening = async { failureOf { setup.link.openWifi() } }
        advanceTimeBy(2_000)
        assertEquals(LinkState.WifiStarting(WifiStep.Configuring), setup.state)
        setup.link.closeWifi()
        opening.await()
    }

    @Test
    fun `a photo taken over bluetooth while joining starts the access point again`() = runTest {
        val setup = Setup(this, paired = true).connected()
        var joins = 0
        setup.wifi.beforeJoin = { if (joins++ == 0) awaitCancellation() }
        val opening = async { setup.link.openWifi() }
        advanceTimeBy(3_000)
        assertEquals(LinkState.WifiStarting(WifiStep.JoiningNetwork), setup.state)
        setup.link.bluetoothShutter(ShutterAction.FullPress)
        setup.link.bluetoothShutter(ShutterAction.Release)
        runCurrent()
        // The join gets a moment more, in case the camera was wrong about its access point.
        assertEquals(LinkState.WifiStarting(WifiStep.JoiningNetwork), setup.state)
        advanceTimeBy(3_001)
        assertEquals(LinkState.WifiStarting(WifiStep.AskingCamera), setup.state)
        assertEquals(LinkState.Wifi(opening.await()), setup.state)
        assertEquals(2, setup.body.written(Fuji.wifiTrigger).size)
        assertTrue(setup.states.none { it is LinkState.Failed })
    }

    @Test
    fun `an access point that will not stay up is a failure`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.wifi.beforeJoin = {
            setup.body.connection.notify(Fuji.wifiStatus, 0, 0x80.toByte())
            awaitCancellation()
        }
        assertEquals(LinkError.WifiJoinFailed, failureOf { setup.link.openWifi() })
        assertEquals(2, setup.body.written(Fuji.wifiTrigger).size)
    }

    @Test
    fun `background setup does not slow down a handover that has started`() = runTest {
        val setup = Setup(this, paired = true)
        // As when connecting ahead of use: right after the handshake, before the rest of the setup.
        val opening = launch(UnconfinedTestDispatcher(testScheduler)) { setup.link.openWifi() }
        advanceTimeBy(500)
        assertEquals(LinkState.WifiStarting(WifiStep.AskingCamera), setup.state)
        assertTrue(setup.body.connection.hurried)
        opening.join()
        assertFalse(setup.body.connection.hurried)
    }

    @Test
    fun `losing the camera or the network falls back to bluetooth`() = runTest {
        val setup = Setup(this, paired = true).connected()
        val first = setup.link.openWifi() as FakeCamera
        first.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
        runCurrent()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertTrue(setup.wifi.leases[0].released)

        val second = setup.link.openWifi()
        setup.wifi.leases[1].lost.value = true
        runCurrent()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertTrue(setup.wifi.leases[1].released)
        assertEquals(DisconnectReason.ClosedByApp, second.disconnected.value)
    }

    @Test
    fun `a lost session comes back once on the network that is still there`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.inUse = true
        val first = setup.link.openWifi() as FakeCamera
        setup.states.clear()
        first.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
        runCurrent()
        assertEquals(LinkState.WifiStarting(WifiStep.Configuring), setup.state)
        // Whoever asks meanwhile gets the same camera.
        val second = setup.link.openWifi() as FakeCamera
        assertEquals(LinkState.Wifi(second), setup.state)
        assertTrue(setup.states.none { it is LinkState.Failed || it is LinkState.Bluetooth })
        assertEquals(1, setup.wifi.leases.size)
        assertFalse(setup.wifi.leases.single().released)

        // Breaking again at once is not worth a third try.
        second.disconnect(DisconnectReason.Failed(CameraException.Io("gone")))
        runCurrent()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertTrue(setup.wifi.leases.single().released)
    }

    @Test
    fun `a lost network is joined again from the start`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.inUse = true
        setup.link.openWifi()
        setup.wifi.leases[0].lost.value = true
        runCurrent()
        assertEquals(LinkState.WifiStarting(WifiStep.AskingCamera), setup.state)
        assertTrue(setup.wifi.leases[0].released)
        setup.link.state.first { it is LinkState.Wifi }
        assertEquals(2, setup.wifi.leases.size)

        // One that lasted earns another try.
        advanceTimeBy(60_000)
        setup.wifi.leases[1].lost.value = true
        runCurrent()
        assertTrue(setup.state is LinkState.WifiStarting)
        setup.link.closeWifi()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        advanceTimeBy(60_000)
        assertEquals("closing ends the reconnecting too", LinkState.Bluetooth(80), setup.state)
    }

    @Test
    fun `whoever waits for a lost link hears why it did not come back`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.inUse = true
        setup.link.openWifi()
        setup.wifi.leases[0].lost.value = true
        // Before the link itself has noticed.
        val waiting = async { runCatching { setup.link.openWifi() } }
        runCurrent()
        setup.link.closeWifi()
        assertTrue(waiting.await().exceptionOrNull() is LinkException)
        assertEquals("no attempt of its own on top", 1, setup.wifi.leases.size)
        assertEquals(LinkState.Bluetooth(80), setup.state)
    }

    @Test
    fun `closing on purpose does not reconnect`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.inUse = true
        setup.link.openWifi().close()
        runCurrent()
        assertEquals(LinkState.Bluetooth(80), setup.state)
    }

    @Test
    fun `a trigger that is lost is sent again`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.body.lostTriggers = 1
        val started = currentTime
        setup.link.openWifi()
        assertEquals(2, setup.body.written(Fuji.wifiTrigger).size)
        assertTrue("${currentTime - started}", currentTime - started < 5_000)
    }

    @Test
    fun `an access point that is still up is given time to stop`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.link.openWifi()
        setup.link.closeWifi()
        setup.body.writes.clear()
        val started = currentTime
        setup.body.onWrite = { ref, _ ->
            if (ref == Fuji.wifiTrigger) {
                assertEquals("1 s after the release, 1 s after it has stopped", 2_000, currentTime - started)
                setup.body.connection.notify(Fuji.wifiStatus, 1, 0)
            }
        }
        setup.link.openWifi()
        assertEquals(1, setup.body.written(Fuji.wifiTrigger).size)
    }

    @Test
    fun `losing bluetooth while the access point starts does not end the attempt`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.body.onWrite = { ref, _ -> if (ref == Fuji.wifiTrigger) setup.body.connection.close() }
        val started = currentTime
        val camera = setup.link.openWifi()
        assertTrue("${currentTime - started}", currentTime - started < 12_000)
        assertEquals(LinkState.Wifi(camera), setup.state)
    }

    @Test
    fun `a bluetooth blip leaves wifi alone and is over quickly`() = runTest {
        val setup = Setup(this, paired = true).connected()
        val camera = setup.link.openWifi()
        advanceTimeBy(60_000)
        setup.states.clear()
        setup.body.connection.close()
        advanceTimeBy(500)
        assertEquals(2, setup.body.connections.size)
        assertTrue(setup.body.connection.isOpen)
        assertEquals("directly, not when Android gets round to it", false, setup.radio.attempts.last())
        assertTrue(setup.states.isEmpty())
        assertNull(camera.disconnected.value)
    }

    @Test
    fun `coming back to the app looks for the camera at once`() = runTest {
        val setup = Setup(this, paired = true)
        setup.body.on.value = false
        runCurrent()
        assertEquals(listOf(true), setup.radio.attempts)
        setup.link.hurry()
        runCurrent()
        assertEquals(listOf(true, false), setup.radio.attempts)
        advanceTimeBy(9_000)
        assertEquals("and then goes back to waiting", listOf(true, false, true), setup.radio.attempts)
        assertEquals(1, setup.radio.connecting)
        setup.body.on.value = true
        setup.connected()
    }

    @Test
    fun `cancelling at any moment unwinds without a failure`() = runTest {
        val setup = Setup(this, paired = true).connected()
        for (cancelAfter in 0L..3_000L step 100) {
            val opening = async { setup.link.openWifi() }
            advanceTimeBy(cancelAfter)
            runCurrent()
            opening.cancel()
            runCurrent()
            if (setup.state is LinkState.Wifi) setup.link.closeWifi() // It had already succeeded.
            assertEquals("after $cancelAfter ms", LinkState.Bluetooth(80), setup.state)
            assertTrue(setup.wifi.leases.all { it.released })
        }
        assertTrue(setup.states.none { it is LinkState.Failed })
        assertTrue(setup.link.openWifi().disconnected.value == null)
    }

    @Test
    fun `closing wifi aborts an attempt in progress`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.wifi.beforeJoin = { awaitCancellation() }
        val opening = async { failureOf { setup.link.openWifi() } }
        advanceTimeBy(5_000)
        assertEquals(LinkState.WifiStarting(WifiStep.JoiningNetwork), setup.state)
        setup.link.closeWifi()
        assertEquals(LinkState.Bluetooth(80), setup.state)
        assertEquals(LinkError.Unknown, opening.await())
    }

    @Test
    fun `wifi failures are named, shown and then settle`() = runTest {
        val setup = Setup(this, paired = true).connected()
        suspend fun expect(error: LinkError) {
            assertEquals(error, failureOf { setup.link.openWifi() })
            assertEquals(LinkState.Failed(error), setup.state)
            advanceTimeBy(5_000)
            assertEquals(LinkState.Bluetooth(80), setup.state)
            assertTrue(setup.wifi.leases.all { it.released })
        }
        setup.wifi.beforeJoin = { throw LinkException(LinkError.WifiJoinDeclined) }
        expect(LinkError.WifiJoinDeclined)
        setup.wifi.beforeJoin = {}
        setup.body.rejectedWrites += Fuji.wifiTrigger
        expect(LinkError.CameraRefused)
    }

    @Test
    fun `protocol failures and a silent camera are told apart`() = runTest {
        var outcome: suspend () -> Camera = { throw CameraException.Refused("no") }
        val connector = object : CameraConnector {
            override suspend fun connect(
                sockets: SocketProvider,
                params: ConnectParams,
                onStatus: (ConnectStatus) -> Unit,
            ) = outcome()
        }
        val setup = Setup(this, paired = true, connector = connector).connected()
        assertEquals(LinkError.CameraRefused, failureOf { setup.link.openWifi() })
        outcome = { throw CameraException.Io("reset") }
        assertEquals(LinkError.WifiJoinFailed, failureOf { setup.link.openWifi() })
        outcome = { awaitCancellation() }
        assertEquals(LinkError.Timeout, failureOf { setup.link.openWifi() })
        assertEquals(3, setup.wifi.leases.count { it.released })
    }

    @Test
    fun `wifi needs the camera in range`() = runTest {
        val setup = Setup(this, paired = true)
        setup.body.on.value = false
        val started = currentTime
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        assertEquals(15_000, currentTime - started)
    }

    // ---- A camera that is still in Wi-Fi mode ----

    private val network = AccessPoint("FUJIFILM-X100V-1A2B", "secret123")

    /** The app starts afresh; the camera does not answer over Bluetooth. */
    private fun TestScope.leftInWifiMode(alreadyUp: Boolean = true) = Setup(this, paired = true, accessPoint = network).apply {
        body.on.value = false
        wifi.alreadyUp = alreadyUp
    }

    @Test
    fun `the access point is remembered with the pairing before it is joined`() = runTest {
        val setup = Setup(this, paired = true).connected()
        setup.wifi.beforeJoin = { awaitCancellation() }
        val opening = async { failureOf { setup.link.openWifi() } }
        advanceTimeBy(5_000)
        assertEquals(network.copy(password = null), setup.store.record?.accessPoint)
        assertEquals("the link to the camera is not started over", 1, setup.body.connections.size)
        setup.link.closeWifi()
        opening.await()
        setup.link.forget()
        assertNull(setup.store.record)
    }

    @Test
    fun `a camera left in wifi mode is joined directly, and looked for again afterwards`() = runTest {
        val setup = leftInWifiMode()
        setup.inUse = true
        val camera = setup.link.openWifi()
        assertEquals(LinkState.Wifi(camera), setup.state)
        assertEquals(listOf(network), setup.wifi.rejoins)
        assertTrue(setup.params!!.viaBluetoothHandover)
        assertEquals(
            listOf(WifiStep.JoiningNetwork, WifiStep.Configuring),
            setup.states.filterIsInstance<LinkState.WifiStarting>().map { it.step }.distinct().take(2),
        )

        setup.link.closeWifi()
        assertEquals(LinkState.Searching, setup.state)
        assertEquals(DisconnectReason.ClosedByApp, camera.disconnected.value)
        assertTrue(setup.wifi.leases.single().released)
        setup.body.on.value = true
        setup.connected()
    }

    @Test
    fun `without somebody waiting the state stays honest until the camera is found`() = runTest {
        val absent = leftInWifiMode(alreadyUp = false)
        assertNull(absent.link.recoverWifi(mayAsk = false))
        assertEquals("one try per search", null, absent.link.recoverWifi(mayAsk = false))
        assertEquals(1, absent.wifi.rejoins.size)
        assertEquals(listOf<LinkState>(LinkState.Searching), absent.states)

        val present = leftInWifiMode()
        val camera = present.link.recoverWifi(mayAsk = false)
        assertEquals(LinkState.Wifi(camera!!), present.state)
        assertTrue(LinkState.WifiStarting(WifiStep.JoiningNetwork) !in present.states)
    }

    @Test
    fun `an access point that would need a dialog waits for the user`() = runTest {
        val setup = leftInWifiMode().apply { wifi.quiet = false }
        assertNull(setup.link.recoverWifi(mayAsk = false))
        assertEquals(0, setup.wifi.rejoins.size)
        assertEquals(LinkState.Wifi(setup.link.recoverWifi(mayAsk = true)!!), setup.state)
    }

    @Test
    fun `an access point that is not there is tried once and the camera stays missing`() = runTest {
        val setup = leftInWifiMode(alreadyUp = false)
        val started = currentTime
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        assertEquals(15_000, currentTime - started)
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        assertEquals(1, setup.wifi.rejoins.size)

        // Coming back to the app starts a new search.
        setup.link.hurry()
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        assertEquals(2, setup.wifi.rejoins.size)
    }

    @Test
    fun `joining directly is bounded and can be cancelled`() = runTest {
        val setup = leftInWifiMode()
        setup.wifi.beforeRejoin = { awaitCancellation() }
        val opening = async { setup.link.openWifi() }
        advanceTimeBy(10_000)
        assertEquals(LinkState.WifiStarting(WifiStep.JoiningNetwork), setup.state)
        opening.cancel()
        runCurrent()
        assertEquals(LinkState.Searching, setup.state)

        setup.link.hurry()
        val started = currentTime
        assertEquals(LinkError.BluetoothLost, failureOf { setup.link.openWifi() })
        assertTrue(currentTime - started < 60_000)
    }

    @Test
    fun `a camera that answers over bluetooth after all is asked the usual way`() = runTest {
        val early = leftInWifiMode()
        val asking = async { early.link.recoverWifi(mayAsk = true) }
        advanceTimeBy(2_000)
        early.body.on.value = true
        assertNull(asking.await())
        assertEquals(0, early.wifi.rejoins.size)

        val late = leftInWifiMode()
        late.wifi.beforeRejoin = { awaitCancellation() }
        val opening = async { late.link.openWifi() }
        advanceTimeBy(10_000)
        late.body.on.value = true
        assertEquals(LinkState.Wifi(opening.await()), late.state)
        assertEquals(listOf("0400"), late.body.written(Fuji.wifiTrigger))
    }
}
