// Connection steps from petabyt/fudge (libfuji/lib/fuji.c: fuji_setup) and gphoto/libgphoto2
// (camlibs/ptp2/fujiptpip.c).
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraInfo
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.camera.DisconnectReason
import dev.rangefinder.camera.SocketProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.net.Socket
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Connects to a Fujifilm camera over its own Wi-Fi network.
 * [log] receives a trace of everything said on the wire, except image data; [timing] one line for
 * each step with how long it took.
 */
class FujiCameraConnector internal constructor(
    private val config: FujiConfig,
    private val log: (String) -> Unit,
    private val timing: (String) -> Unit = {},
) : CameraConnector {
    constructor(log: (String) -> Unit = {}, timing: (String) -> Unit = {}) : this(FujiConfig(), log, timing)

    private val orientationTrust = OrientationWatch.Trust()

    override suspend fun connect(
        sockets: SocketProvider,
        params: ConnectParams,
        onStatus: (ConnectStatus) -> Unit,
    ): Camera = withContext(Dispatchers.IO) {
        require(params.clientGuid.size == 16) { "clientGuid must be 16 bytes" }
        val status = StatusReporter(onStatus)
        val opener = ConfiguredOpener(params.host, config.socketConnectTimeout, sockets::createSocket)
        val greeting = greet(opener, params, status)
        val session = FujiSession(PtpConnection(greeting.socket, log), config, log, timing)
        // The handshake used its own connection object, so its reader must have consumed exactly
        // the packets it returned; [PacketReader] does not read ahead.
        try {
            setUp(session, opener, greeting.cameraName, params, status)
        } catch (e: Throwable) {
            val closedByCamera = session.disconnected.value == DisconnectReason.ClosedByCamera
            // Given up halfway, the camera must still hear that it can stop its access point.
            withContext(NonCancellable) {
                withTimeoutOrNull(config.closeTimeout) { session.exclusiveToClose { session.closePolitely() } }
            }
            session.end(DisconnectReason.ClosedByApp)
            if (closedByCamera && status.last == ConnectStatus.WaitingForCameraConfirmation) {
                throw CameraException.Refused("The connection was declined on the camera")
            }
            throw e
        }
    }

    private suspend fun setUp(
        session: FujiSession,
        opener: SocketOpener,
        cameraName: String,
        params: ConnectParams,
        status: StatusReporter,
    ): Camera {
        val started = TimeSource.Monotonic.markNow()
        delay(config.openSessionPause)
        val opened = session.transact(Op.OPEN_SESSION, 1, abortable = true)
        if (opened.code != Rc.OK && opened.code != Rc.SESSION_ALREADY_OPEN) {
            throw session.rejected(Op.OPEN_SESSION, opened.code)
        }
        val streams = FujiStreams(session, opener, OrientationWatch(log, orientationTrust))
        val modes = FujiModes(session, streams)
        modes.awaitAccess { status.report(ConnectStatus.WaitingForCameraConfirmation) }
        val allowed = started.elapsedNow()
        status.report(ConnectStatus.ConfiguringSession)
        modes.setUp(params.viaBluetoothHandover) { step ->
            waitingFor(status, step)
            status.report(ConnectStatus.ConfiguringSession)
        }
        modes.established = true
        val info = CameraInfo(
            name = cameraName,
            model = cameraModel(cameraName),
            supportsRemote = modes.dialect != Dialect.ViewOnly,
            supportsGallery = true,
        )
        val camera = FujiCamera(info, session, streams, modes)
        camera.start()
        val total = started.elapsedNow()
        timing("session: open and allowed ${allowed.inWholeMilliseconds} ms, set up ${(total - allowed).inWholeMilliseconds} ms (${modes.dialect})")
        status.report(ConnectStatus.Ready)
        return camera
    }

    /** Runs [step], reporting that the camera wants an answer if it takes suspiciously long. */
    private suspend fun <T> waitingFor(status: StatusReporter, step: suspend () -> T): T = coroutineScope {
        val hint = launch {
            delay(config.confirmationHint)
            status.report(ConnectStatus.WaitingForCameraConfirmation)
        }
        try {
            step()
        } finally {
            hint.cancel()
        }
    }

    // ---- Handshake ------------------------------------------------------------------------------

    private class Greeting(val socket: Socket, val cameraName: String)

    /**
     * Introduces us until the camera accepts. It can refuse for a while as "busy" when it is still
     * starting up or its OK prompt has not been answered.
     */
    private suspend fun greet(opener: SocketOpener, params: ConnectParams, status: StatusReporter): Greeting {
        val started = TimeSource.Monotonic.markNow()
        var guid = params.clientGuid
        var dropped = 0
        while (true) {
            status.report(ConnectStatus.OpeningSocket)
            val attempt = TimeSource.Monotonic.markNow()
            val socket = try {
                opener.openWithin(config.socketConnectWindow, config.commandPort, config.socketRetryPause)
            } catch (e: IOException) {
                log("cannot open port ${config.commandPort}: $e")
                throw CameraException.Io("Cannot reach the camera", e)
            }
            val connected = attempt.elapsedNow()
            var accepted = false
            try {
                status.report(ConnectStatus.Handshake)
                when (val reply = waitingFor(status) { sayHello(socket, guid, params.clientName) }) {
                    is Handshake.Reply.Accepted -> {
                        log("handshake: accepted")
                        accepted = true
                        val total = attempt.elapsedNow()
                        timing("socket ${connected.inWholeMilliseconds} ms, handshake ${(total - connected).inWholeMilliseconds} ms")
                        return Greeting(socket, reply.cameraName)
                    }
                    is Handshake.Reply.Failed -> {
                        log("handshake: refused, reason ${hex(reply.reason)}")
                        when {
                            reply.reason == Rc.DEVICE_BUSY -> {
                                status.report(ConnectStatus.WaitingForCameraConfirmation)
                                if (started.elapsedNow() > config.confirmationTimeout) {
                                    throw CameraException.Refused("Nobody confirmed the connection on the camera")
                                }
                            }
                            guid === params.clientGuid -> guid = withKnownPrefix(guid)
                            else -> throw CameraException.Refused("The camera refused the connection")
                        }
                    }
                }
            } catch (e: EOFException) {
                log("handshake: $e")
                if (++dropped == 2) throw CameraException.Refused("The camera closed the connection")
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                log("handshake: $e")
                throw CameraException.Io("The connection to the camera failed", e)
            } catch (e: NoReply) {
                throw CameraException.Refused("Nobody confirmed the connection on the camera")
            } catch (e: MalformedPacket) {
                log("handshake: ${e.message}")
                throw CameraException.Protocol("The camera's greeting was unreadable", e)
            } finally {
                if (!accepted) socket.closeQuietly()
            }
            delay(REFUSED_PAUSE)
        }
    }

    private suspend fun sayHello(socket: Socket, guid: ByteArray, name: String): Handshake.Reply {
        val context = currentCoroutineContext()
        return PtpConnection(socket, log).handshake(
            Handshake.request(guid, name), config.confirmationTimeout, aborted = { !context.isActive },
        )
    }

    /**
     * UNVERIFIED: whether the camera accepts any client id. The other open-source clients all send
     * the 12 bytes below, taken from Fujifilm's app, followed by 4 of their own. If the trace shows
     * a refusal and then an acceptance, the camera insists on them.
     */
    private fun withKnownPrefix(guid: ByteArray): ByteArray =
        LeWriter().i32(0x5D48A5AD).i32(0x0B7FB287).i32(0xD0DED5D3.toInt()).bytes(guid.copyOfRange(12, 16)).toByteArray()

    private class StatusReporter(private val onStatus: (ConnectStatus) -> Unit) {
        @Volatile
        var last: ConnectStatus? = null
            private set

        /** Repeats are left out; so is falling back to an earlier step while the camera is waiting. */
        @Synchronized
        fun report(status: ConnectStatus) {
            val retrying = last == ConnectStatus.WaitingForCameraConfirmation && status < ConnectStatus.WaitingForCameraConfirmation
            if (status == last || retrying) return
            last = status
            onStatus(status)
        }
    }

    private companion object {
        /** After the camera answered but did not want us yet. */
        val REFUSED_PAUSE = 1000.milliseconds
    }
}

/** The handshake name is the model, or the model followed by a serial or a name the owner chose. */
internal fun cameraModel(name: String): String =
    Regex("""(?:X-Pro|X-?[A-Z]*|GFX ?)\d+[A-Z]*(?: ?II+)?""").find(name)?.value ?: name.ifBlank { "Fujifilm" }
