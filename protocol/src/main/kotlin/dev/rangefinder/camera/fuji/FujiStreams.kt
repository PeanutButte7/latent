// Socket order and live-view header from petabyt/fudge (libfuji/lib/fuji.c, fujiptp.h).
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraOrientation
import dev.rangefinder.camera.FrameTally
import dev.rangefinder.camera.LiveFrame
import dev.rangefinder.camera.cameraOrientation
import dev.rangefinder.camera.exifOrientation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal fun interface SocketOpener {
    /** Connects to [port] on the camera, blocking for at most the configured timeout. */
    fun open(port: Int): Socket
}

/** Keeps trying to connect for [window], since the camera opens its ports late. */
internal suspend fun SocketOpener.openWithin(window: Duration, port: Int, pause: Duration): Socket {
    val started = TimeSource.Monotonic.markNow()
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return open(port)
        } catch (e: IOException) {
            if (started.elapsedNow() >= window) throw e
        }
        delay(pause)
    }
}

/** An event the camera pushed on its event socket. */
internal class CameraEvent(val code: Int, val params: List<Int>)

/**
 * The event and live-view sockets. They are opened the first time the camera enters remote mode
 * and stay open for the rest of the session, across mode switches, as in Fujifilm's apps.
 * Losing one costs live view or capture notifications, not the session; in remote mode it is opened
 * again once.
 */
internal class FujiStreams(private val session: FujiSession, private val opener: SocketOpener) {
    private val config = session.config
    private val log = session.log

    private val _frames = MutableSharedFlow<LiveFrame>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: SharedFlow<LiveFrame> = _frames.asSharedFlow()

    private val _events = MutableSharedFlow<CameraEvent>(replay = 0, extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<CameraEvent> = _events.asSharedFlow()

    private val eventStream = Stream("events", config.eventPort, MAX_EVENT) { body ->
        val packet = PtpContainer.decode(body)
        log("event ${hex(packet.code)} #${packet.transaction} ${hexDump(packet.payload, 64)}")
        _events.tryEmit(CameraEvent(packet.code, packet.params()))
    }

    private var framesSeen = 0
    private var framesSkipped = 0
    private val liveViewStream = Stream("live view", config.liveViewPort, MAX_FRAME) { body ->
        // Header: total length, zeros, a frame number, zeros; 18 bytes with the length field.
        val jpeg = jpegFrom(body)
        if (jpeg != null) {
            noteFrame()
            noteOrientation(jpeg, body)
            if (framesSeen++ == 0) log("live view: first frame, ${jpeg.size} bytes, header ${hexDump(body, body.size - jpeg.size)}")
            _frames.tryEmit(LiveFrame(jpeg, System.nanoTime()))
        } else if (framesSkipped++ < 5) {
            log("live view: packet without JPEG, ${body.size} bytes: ${hexDump(body, 32)}")
        }
    }

    private val _orientation = MutableStateFlow<CameraOrientation?>(null)

    /**
     * UNVERIFIED: that live-view frames carry an EXIF orientation that follows the camera. Nothing in
     * the events of an X100V looks like one. If "live view: EXIF orientation" never shows up when the
     * camera is turned, see whether "live view: header" or property D109 changes instead.
     */
    val orientation: StateFlow<CameraOrientation?> = _orientation.asStateFlow()
    private var exifSeen: Int? = null
    private var headerSeen: String? = null
    private var headersLogged = 0

    private fun noteOrientation(jpeg: ByteArray, body: ByteArray) {
        val exif = exifOrientation(jpeg)
        if (exif != exifSeen) {
            exifSeen = exif
            log("live view: EXIF orientation $exif")
            _orientation.value = cameraOrientation(exif)
        }
        if (headersLogged >= MAX_HEADERS_LOGGED) return
        // Bytes 4 to 7 count frames.
        val header = hexDump(body.copyOf(body.size - jpeg.size).also { if (it.size >= 8) it.fill(0, 4, 8) })
        if (header != headerSeen) {
            headerSeen = header
            headersLogged++
            log("live view: header $header")
        }
    }

    /** When the wait for the next frame began; null outside remote mode, where none are due. */
    @Volatile
    private var waitingSince: TimeSource.Monotonic.ValueTimeMark? = null

    @Volatile
    private var firstFrameDue = false
    private var tally = FrameTally()

    val areOpen get() = eventStream.isOpen && liveViewStream.isOpen

    fun onRemoteStarted() {
        firstFrameDue = true
        tally = FrameTally()
        waitingSince = TimeSource.Monotonic.markNow()
        eventStream.mayReopen = true
        liveViewStream.mayReopen = true
    }

    fun onRemoteEnding() {
        waitingSince = null
        eventStream.mayReopen = false
        liveViewStream.mayReopen = false
    }

    private fun noteFrame() {
        val waited = waitingSince?.elapsedNow() ?: return
        waitingSince = TimeSource.Monotonic.markNow()
        tally.add(waited)?.let { session.timing("live view received: $it") }
        if (firstFrameDue) {
            firstFrameDue = false
            session.timing("live view: first frame ${waited.inWholeMilliseconds} ms after remote mode started")
        } else if (waited > config.slow) {
            session.timing("live view: no frame for ${waited.inWholeMilliseconds} ms")
        }
    }

    /** Opens whichever of the two is not open. Order matters to the camera. */
    suspend fun ensureOpen() {
        eventStream.ensureOpen()
        liveViewStream.ensureOpen()
    }

    private inner class Stream(
        private val name: String,
        private val port: Int,
        private val maxLength: Int,
        private val onPacket: (ByteArray) -> Unit,
    ) {
        @Volatile
        var isOpen = false
            private set

        /** Whether to open the port again if the camera drops the connection. */
        @Volatile
        var mayReopen = false

        private val opening = Mutex()

        suspend fun ensureOpen() = opening.withLock { open() }

        private suspend fun open() {
            if (isOpen) return
            val socket = try {
                opener.openWithin(config.streamConnectWindow, port, config.streamRetryPause)
            } catch (e: IOException) {
                log("$name: cannot open port $port: $e")
                return
            }
            log("$name: connected to port $port")
            session.adopt(socket)
            isOpen = true
            session.scope.launch { drain(socket) }
        }

        /** Runs whether or not anyone is interested, so that the camera never blocks on a full socket. */
        private fun CoroutineScope.drain(socket: Socket) {
            try {
                val reader = PacketReader(socket)
                while (isActive) {
                    try {
                        onPacket(reader.read(1.minutes, maxLength, aborted = { !isActive }))
                    } catch (_: NoReply) {
                        // Silence is normal outside remote mode.
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session.disconnected.value == null) log("$name: closed: $e")
            } finally {
                isOpen = false
                session.release(socket)
            }
            if (mayReopen && session.disconnected.value == null) {
                mayReopen = false
                log("$name: opening it again")
                session.scope.launch { ensureOpen() }
            }
        }
    }

    private companion object {
        const val MAX_HEADERS_LOGGED = 40
        const val MAX_EVENT = 64 * 1024
        const val MAX_FRAME = 8 * 1024 * 1024
    }
}

internal class ConfiguredOpener(
    private val host: String,
    private val timeout: Duration,
    private val createSocket: () -> Socket,
) : SocketOpener {
    override fun open(port: Int): Socket {
        val socket = createSocket()
        try {
            socket.connect(InetSocketAddress(host, port), timeout.inWholeMilliseconds.toInt())
            socket.tcpNoDelay = true
            return socket
        } catch (e: Exception) {
            socket.closeQuietly()
            throw e as? IOException ?: IOException("Cannot connect: $e", e)
        }
    }
}
