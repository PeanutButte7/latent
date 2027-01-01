package dev.latent.camera.fuji

import dev.latent.camera.jpegTurned
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * A Fujifilm camera on localhost that speaks the wire protocol over real sockets. It is strict
 * where real bodies are: object and shooting operations only work in the matching mode, thumbnails
 * are never answered without object info first, and the side ports open only with remote mode.
 */
class FakeFujiServer(
    /** 2000A is what the X100V's generation reports. */
    var remoteVersion: Long? = 0x2000A,
    /** Polls that report "waiting for access" before the photographer presses OK. */
    var pollsUntilAccess: Int = 0,
) : AutoCloseable {
    class File(val id: Int, val name: String, val format: Int, val date: String, val content: ByteArray, val preview: ByteArray?, val keywords: String = "Orientation:1")

    /** Oldest first. */
    val files = CopyOnWriteArrayList<File>()
    val operations = CopyOnWriteArrayList<String>()
    val props = ConcurrentHashMap<Int, Pair<Int, Long>>() // code -> size, value

    /** Handshake answers to give before accepting. */
    val handshakeFailures = ArrayDeque<Int>()
    val seenGuids = CopyOnWriteArrayList<ByteArray>()
    var declineAccess = false
    var rejectClientState = emptySet<Int>()

    /** Operation -> response code to refuse it with. */
    val refusals = ConcurrentHashMap<Int, Int>()
    /** Properties missing from the events and descriptors. */
    val unlisted: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    val propRefusals = ConcurrentHashMap<Int, Int>()

    /** Operations that are swallowed without any answer. */
    val ignored: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /** Operation -> how many more times to swallow it. */
    val ignoredOnce = ConcurrentHashMap<Int, Int>()

    /** Which events a capture sends; see [capture]. */
    var announcesPreview = true
    var announcesFile = true

    /** Whether a capture lowers the shots remaining. */
    var countsShots = true

    /** How long after a capture its events come. */
    var writeTimeMs = 0L

    /** Captures still to be answered with "busy". */
    var busyAnswers = 0

    /** Captures that are accepted but fail, as an X100V does when it finds no focus. */
    var failingCaptures = 0

    /** How soon after a photo the next one fails like that. */
    var recoveryMs = 0L
    private var lastTakenAt = 0L

    /** Photos taken while the preview of the one before was still waiting, which no client should try. */
    var clashes = 0
        private set

    /** In XApp, list files as 1..n with the newest first, as an X100V does, rather than by handle. */
    var numbersFiles = false

    /** How long the preview of a capture takes to send. */
    var previewDelayMs = 0L

    /** Put before the image data of live-view frames; see `jpegTurned`. */
    @Volatile
    var frameExif = ByteArray(0)

    /** Put before the image data of capture previews. */
    var previewExif = ByteArray(0)

    /** Whether files can be read in remote mode, and what the info of new ones says besides. */
    var readsFilesInRemote = false
    var captureKeywords = ""
    var captureDate: LocalDateTime = LocalDateTime.now()

    var clientStateDelayMs = 0L
    var focusResult = 2
    var chunkDelayMs = 0L
    var oldestFirst = false

    /** Names of files whose object info is cut short. */
    val unreadable: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** How long starting a movie takes to answer. */
    var movieStartDelayMs = 0L

    var clientState = 0
        private set
    var remoteOpen = false
        private set
    var focusLocked: Int? = null
        private set
    var recording = false
        private set
    var goodbyeSeen = false
        private set
    var sessionClosed = false
        private set

    private val commandServer = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val commandPort = commandServer.localPort
    val eventPort = freePort()
    val liveViewPort = freePort()

    private val sockets = CopyOnWriteArrayList<AutoCloseable>()
    private val pendingChanges = LinkedHashMap<Int, Long>()
    private var eventSocket: Socket? = null
    private var lastInfo = 0
    private var openCaptureId = 0
    private var movieId = 0
    @Volatile
    private var previewReady = false

    @Volatile
    private var writing = false

    @Volatile
    private var liveViewSocket: Socket? = null

    @Volatile
    private var closed = false

    init {
        prop(Prop.CLIENT_STATE, 2, 0)
        prop(Prop.CAMERA_STATE, 2, 0)
        prop(Prop.REMOTE_GET_OBJECT_VERSION, 4, 4)
        prop(Prop.PHOTO_VIEW_EX_VERSION, 4, 1)
        prop(Prop.REMOTE_EX_VERSION, 4, 1)
        prop(Prop.GET_OBJECT_VERSION, 4, 5)
        prop(Prop.STORAGE_ID, 1, 0)
        prop(Prop.UNKNOWN_D22B, 4, 0)
        prop(Prop.COMPRESS_SMALL, 2, 0)
        prop(Prop.CORRECT_FILE_SIZE, 2, 0)
        prop(Prop.SHOTS_REMAINING, 4, 412)
        prop(Prop.BATTERY, 2, 10)
        prop(Prop.ISO, 4, 400)
        prop(Prop.SHUTTER_SPEED, 4, 0x8003D090) // 1/250
        prop(Prop.F_NUMBER, 2, 280)
        prop(Prop.EXPOSURE_BIAS, 2, 0)
        prop(Prop.WHITE_BALANCE, 2, 2)
        prop(Prop.FILM_SIMULATION, 2, 1)
        prop(Prop.FOCUS_MODE, 2, 0x8001)
        prop(Prop.EXPOSURE_MODE, 2, 3)
        prop(Prop.FOCUS_POINT, 4, 0x03020705)
        prop(Prop.AF_STATUS, 2, 0)
        prop(Prop.DEVICE_ERROR, 2, 0)
        thread(isDaemon = true, name = "fake-fuji") { acceptCommands() }
    }

    private fun prop(code: Int, size: Int, value: Long) {
        props[code] = size to value
    }

    fun value(code: Int) = props.getValue(code).second

    fun addFile(
        name: String,
        size: Int,
        format: Int = 0x3801,
        preview: ByteArray? = jpeg(5000, 7),
        keywords: String = "Orientation:1",
    ): File {
        val n = files.size + 1
        val content = if (format == 0x3801) jpeg(size, n) else ByteArray(size) { (it * n).toByte() }
        return File(0x10000000 + n * 3, name, format, "20260102T1501%02d".format(n % 60), content, preview, keywords).also {
            files += it
            synchronized(pendingChanges) { pendingChanges[Prop.OBJECT_COUNT] = files.size.toLong() }
        }
    }

    /** Changes a property as if someone had turned a dial. */
    fun turnDial(code: Int, value: Long) {
        props[code] = props.getValue(code).first to value
    }

    fun dropConnections() = sockets.forEach {
        try {
            it.close()
        } catch (_: IOException) {
            // Already gone.
        }
    }

    fun dropLiveView() = liveViewSocket!!.close()

    fun sent(op: Int) = operations.count { it.startsWith(hex(op)) }

    override fun close() {
        closed = true
        commandServer.close()
        dropConnections()
    }

    // ---- Command socket -------------------------------------------------------------------------

    private fun acceptCommands() {
        while (!closed) {
            val socket = try {
                commandServer.accept()
            } catch (_: IOException) {
                return
            }
            sockets += socket
            try {
                if (greet(socket)) serve(socket)
            } catch (_: IOException) {
                // Client went away.
            } finally {
                socket.close()
            }
        }
    }

    private fun readBody(input: DataInputStream): ByteArray {
        val length = Integer.reverseBytes(input.readInt())
        return ByteArray(length - 4).also(input::readFully)
    }

    private fun greet(socket: Socket): Boolean {
        val request = readBody(DataInputStream(socket.getInputStream()))
        check(request.size == 78) { "handshake must be 82 bytes" }
        seenGuids += request.copyOfRange(8, 24)
        val failure = synchronized(handshakeFailures) { handshakeFailures.removeFirstOrNull() }
        if (failure != null) {
            socket.getOutputStream().write(LeWriter().i32(12).i32(5).i32(failure).toByteArray())
            return false
        }
        val name = LeWriter().apply { "X100V".forEach { u16(it.code) } }.toByteArray().copyOf(54)
        socket.getOutputStream().write(LeWriter().i32(82).i32(2).i32(1).bytes(ByteArray(16)).bytes(name).toByteArray())
        return true
    }

    private class Answer(val code: Int = Rc.OK, val data: ByteArray? = null)

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        while (true) {
            val body = readBody(input)
            if (body.size == 4) {
                goodbyeSeen = true
                return
            }
            val command = PtpContainer.decode(body)
            val params = command.params()
            val data = if (command.code == Op.SET_PROP) PtpContainer.decode(readBody(input)).payload else null
            operations += "${hex(command.code)} ${params.joinToString(",") { hex(it) }}" +
                data?.let { " = ${hex(LeReader(it).unsigned(it.size))}/${it.size}" }.orEmpty()
            if (command.code in ignored) continue
            val swallow = ignoredOnce[command.code] ?: 0
            if (swallow > 0) {
                ignoredOnce[command.code] = swallow - 1
                continue
            }
            val refusal = refusals[command.code]
            val answer = (if (refusal != null) Answer(refusal) else handle(command.code, params, data, command.transaction)) ?: continue
            val output = socket.getOutputStream()
            answer.data?.let { output.write(PtpContainer(PtpContainer.DATA, command.code, command.transaction, it).encode()) }
            output.write(PtpContainer(PtpContainer.RESPONSE, answer.code, command.transaction, ByteArray(0)).encode())
        }
    }

    private val browsing get() = clientState == ClientState.REMOTE_GALLERY || clientState == ClientState.XAPP_GALLERY || clientState == ClientState.VIEW_ALL
    private val xapp get() = clientState == ClientState.XAPP_GALLERY || clientState == ClientState.XAPP_LIVE_VIEW

    private fun handle(op: Int, params: List<Int>, data: ByteArray?, id: Int): Answer? {
        val remoteOps = setOf(
            Op.INITIATE_CAPTURE, Op.LOCK_S1, Op.UNLOCK_S1, Op.START_MOVIE, Op.STOP_MOVIE, Op.GET_CAPTURE_PREVIEW,
            Op.STEP_F_NUMBER, Op.STEP_EXPOSURE_BIAS, Op.STEP_SHUTTER_SPEED,
        )
        val objectOps = setOf(Op.GET_OBJECT_INFO, Op.GET_THUMB, Op.GET_PARTIAL_OBJECT)
        if (op in remoteOps && !remoteOpen || op in objectOps && !(browsing && !remoteOpen || remoteOpen && readsFilesInRemote)) return Answer(0x2002)
        return when (op) {
            Op.OPEN_SESSION -> Answer(if (id == 1 && params == listOf(1)) Rc.OK else 0x2002)
            Op.CLOSE_SESSION -> Answer().also { sessionClosed = true }
            Op.GET_PROP -> if (params[0] == Prop.EVENTS) events() else getProp(params[0])
            Op.SET_PROP -> setProp(params[0], data!!)
            Op.GET_OBJECT_INFO -> file(params[0])?.let { lastInfo = params[0]; Answer(data = objectInfo(it)) } ?: Answer(Rc.INVALID_OBJECT_HANDLE)
            Op.GET_THUMB -> if (lastInfo != params[0]) null else Answer(data = jpeg(800, file(params[0])!!.id))
            Op.GET_PARTIAL_OBJECT -> partial(params)
            Op.GET_PROPERTY_DESCRIPTORS -> Answer(data = descriptors())
            Op.INITIATE_OPEN_CAPTURE -> {
                if (clientState != ClientState.REMOTE && clientState != ClientState.XAPP_LIVE_VIEW) return Answer(0x2002)
                openCaptureId = id
                remoteOpen = true
                if (eventSocket == null) openSidePorts()
                Answer()
            }
            Op.TERMINATE_OPEN_CAPTURE -> if (params == listOf(openCaptureId)) Answer().also { remoteOpen = false } else Answer(0x201D)
            Op.LOCK_S1 -> {
                focusLocked = params[0]
                turnDial(Prop.AF_STATUS, focusResult.toLong())
                Answer()
            }
            Op.UNLOCK_S1 -> {
                focusLocked = null
                turnDial(Prop.AF_STATUS, 0)
                Answer()
            }
            Op.INITIATE_CAPTURE -> capture()
            Op.GET_CAPTURE_PREVIEW -> {
                Thread.sleep(previewDelayMs)
                if (previewReady) Answer(data = previewExif + jpeg(3000 - previewExif.size, 9)).also { previewReady = false } else Answer()
            }
            Op.START_MOVIE -> {
                recording = true
                movieId = id
                Thread.sleep(movieStartDelayMs)
                Answer()
            }
            Op.STOP_MOVIE -> if (params == listOf(movieId)) Answer().also { recording = false } else Answer(0x201D)
            Op.STEP_F_NUMBER -> {
                val now = apertures.indexOf(value(Prop.F_NUMBER))
                turnDial(Prop.F_NUMBER, apertures[(now + if (params[0] == 1) 1 else -1).coerceIn(apertures.indices)])
                Answer()
            }
            Op.GET_PREVIEW_OBJECT_INFO -> Answer(if (files.isEmpty()) Rc.STORE_NOT_AVAILABLE else Rc.OK)
            Op.GET_PREVIEW_THUMB, Op.GET_FILTER_PROPS, Op.GET_IMPORT_DATES -> Answer(data = ByteArray(16))
            else -> Answer(Rc.OPERATION_NOT_SUPPORTED)
        }
    }

    // ---- Properties -----------------------------------------------------------------------------

    private fun events(): Answer? {
        if (value(Prop.CAMERA_STATE) == 0L && clientState == 0) {
            if (declineAccess && pollsUntilAccess == 0) throw IOException("declined")
            if (pollsUntilAccess > 0) {
                pollsUntilAccess--
                return Answer(data = eventList(mapOf(Prop.CAMERA_STATE to 0L)))
            }
            turnDial(Prop.CAMERA_STATE, if (remoteVersion == null) 2 else 6)
            return Answer(
                data = eventList(
                    mapOf(Prop.CAMERA_STATE to value(Prop.CAMERA_STATE), 0xD220 to 1L, Prop.OBJECT_COUNT to files.size.toLong()),
                ),
            )
        }
        val changes = synchronized(pendingChanges) { pendingChanges.toMap().also { pendingChanges.clear() } }
        val always = if (remoteOpen) {
            listOf(
                Prop.SHOTS_REMAINING, Prop.BATTERY, Prop.ISO, Prop.SHUTTER_SPEED, Prop.F_NUMBER, Prop.EXPOSURE_BIAS,
                Prop.WHITE_BALANCE, Prop.FILM_SIMULATION, Prop.FOCUS_MODE, Prop.EXPOSURE_MODE, Prop.FOCUS_POINT, Prop.AF_STATUS,
                Prop.DEVICE_ERROR, Prop.SELF_TIMER,
            ).filter { props.containsKey(it) && it !in unlisted }.associateWith(::value).also { turnDial(Prop.DEVICE_ERROR, 0) }
        } else {
            emptyMap()
        }
        return Answer(data = eventList(always + changes))
    }

    private fun eventList(changes: Map<Int, Long>) = LeWriter().u16(changes.size)
        .apply { changes.forEach { (code, value) -> u16(code).unsigned(value, 4) } }.toByteArray()

    private fun getProp(code: Int): Answer = when (code) {
        Prop.REMOTE_VERSION -> remoteVersion?.let { Answer(data = LeWriter().unsigned(it, 4).toByteArray()) } ?: Answer(data = ByteArray(0))
        Prop.FILTERED_COUNT -> Answer(data = LeWriter().i32(files.size).toByteArray())
        Prop.FILTERED_HANDLES -> Answer(data = LeWriter().i32(files.size).apply { files.reversed().forEachIndexed { i, it -> i32(if (numbersFiles) i + 1 else it.id) } }.toByteArray())
        else -> props[code]?.let { (size, value) -> Answer(data = LeWriter().unsigned(value, size).toByteArray()) } ?: Answer(0x200A)
    }

    private fun setProp(code: Int, data: ByteArray): Answer {
        propRefusals[code]?.let { return Answer(it) }
        val value = LeReader(data).unsigned(data.size)
        if (code == Prop.REMOTE_VERSION) return Answer().also { remoteVersion = value }
        val size = props[code]?.first ?: return Answer(0x200A)
        if (size != data.size) return Answer(Rc.INVALID_PROP_FORMAT)
        if (code == Prop.CLIENT_STATE) {
            Thread.sleep(clientStateDelayMs)
            if (value.toInt() in rejectClientState) return Answer(Rc.ACCESS_DENIED)
            check(!remoteOpen) { "mode changed while remote mode was still open" }
            clientState = value.toInt()
            synchronized(pendingChanges) { pendingChanges[Prop.OBJECT_COUNT] = files.size.toLong() }
        }
        props[code] = size to value
        return Answer()
    }

    private val isos = listOf(0x80000C80L, 200, 400, 800, 1600)
    private val apertures = listOf(200L, 220, 250, 280, 320, 360, 400)

    private fun descriptors(): ByteArray {
        fun entry(code: Int, type: Int, form: LeWriter.(size: Int) -> Unit): ByteArray {
            val (size, value) = props.getValue(code)
            val body = LeWriter().u16(code).u16(type).u8(1).unsigned(value, size).unsigned(value, size).apply { form(size) }.toByteArray()
            return LeWriter().i32(body.size + 4).bytes(body).toByteArray()
        }
        fun list(code: Int, type: Int, vararg values: Long) = entry(code, type) { size ->
            u8(2).u16(values.size)
            values.forEach { unsigned(it, size) }
        }
        val entries = listOfNotNull(
            list(Prop.ISO, 6, *isos.toLongArray()),
            // In shutter priority the ring no longer decides the aperture.
            if (Prop.F_NUMBER in unlisted) null else list(Prop.F_NUMBER, 4, *(if (value(Prop.EXPOSURE_MODE) == 4L) longArrayOf() else apertures.toLongArray())),
            list(Prop.EXPOSURE_BIAS, 3, 0),
            list(Prop.WHITE_BALANCE, 4, 2, 4, 0x8006, 0x8007),
            list(Prop.FILM_SIMULATION, 4, 1, 2, 3, 11, 6, 7),
            list(Prop.EXPOSURE_MODE, 4, 1, 2, 3, 4),
            entry(Prop.FOCUS_POINT, 6) { u8(1).i32(0x01010101).i32(0x10090D09).i32(1) },
            // A string property, which the client cannot use and must step over.
            LeWriter().i32(12).u16(0xD999).u16(0xFFFF).i32(0).toByteArray(),
        )
        return LeWriter().i32(entries.size).apply { entries.forEach(::bytes) }.toByteArray()
    }

    // ---- Files ----------------------------------------------------------------------------------

    private fun file(wire: Int): File? = when {
        xapp && !numbersFiles -> files.find { it.id == wire }
        oldestFirst -> files.getOrNull(wire - 1)
        else -> files.getOrNull(files.size - wire)
    }

    private fun content(file: File): ByteArray =
        if (value(Prop.COMPRESS_SMALL) == 1L && file.preview != null) file.preview else file.content

    private fun objectInfo(file: File): ByteArray {
        val exact = value(Prop.CORRECT_FILE_SIZE) == 1L || value(Prop.COMPRESS_SMALL) != 0L
        return LeWriter().i32(0x10000001).u16(file.format).u16(0).i32(if (exact) content(file).size else 0x18000)
            .u16(0x3808).i32(0).i32(160).i32(120).i32(6240).i32(4160).i32(0).i32(0).u16(0).i32(0).i32(0)
            .string(file.name).string(file.date).string("").string(file.keywords).toByteArray()
            .let { if (file.name in unreadable) it.copyOf(20) else it }
    }

    private fun partial(params: List<Int>): Answer {
        val file = file(params[0]) ?: return Answer(Rc.INVALID_OBJECT_HANDLE)
        if (file.format == 0xB103 && value(Prop.COMPRESS_SMALL) != 1L) return Answer(Rc.ACCESS_DENIED)
        Thread.sleep(chunkDelayMs)
        val bytes = content(file)
        val from = params[1].coerceAtMost(bytes.size)
        return Answer(data = bytes.copyOfRange(from, minOf(bytes.size, from + params[2])))
    }

    // ---- Remote ---------------------------------------------------------------------------------

    /** As an X100V does it: accept, count the shot, name the file, and offer the preview last. */
    private fun capture(): Answer {
        if (busyAnswers-- > 0) return Answer(Rc.DEVICE_BUSY)
        if (focusLocked == null && focusResult == 3) return Answer(0x2002)
        if (failingCaptures-- > 0 || System.nanoTime() / 1_000_000 - lastTakenAt < recoveryMs) {
            turnDial(Prop.DEVICE_ERROR, 4)
            return Answer()
        }
        if (previewReady || writing) clashes++
        lastTakenAt = System.nanoTime() / 1_000_000
        val n = files.size + 1
        val date = captureDate.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
        val file = File(0x10000000 + n * 3, "DSCF%04d.JPG".format(n), 0x3801, date, jpegTurned(8) + jpeg(20_000, n), null, captureKeywords)
        files += file
        synchronized(pendingChanges) { pendingChanges[Prop.OBJECT_COUNT] = files.size.toLong() }
        if (countsShots) turnDial(Prop.SHOTS_REMAINING, value(Prop.SHOTS_REMAINING) - 1)
        writing = true
        fun finish() {
            if (announcesFile) event(Ev.FUJI_OBJECT_ADDED, if (xapp && !numbersFiles) file.id else 0x149)
            previewReady = true
            writing = false
            if (announcesPreview) event(Ev.FUJI_PREVIEW_AVAILABLE, 0x14B, 0x14B, 3000, 0)
        }
        if (writeTimeMs == 0L) finish() else thread(isDaemon = true) { Thread.sleep(writeTimeMs); finish() }
        return Answer()
    }

    private fun event(code: Int, vararg params: Int) {
        try {
            eventSocket?.getOutputStream()
                ?.write(PtpContainer(PtpContainer.EVENT, code, 0, LeWriter().apply { params.forEach { i32(it) } }.toByteArray()).encode())
        } catch (_: IOException) {
            // The client has gone.
        }
    }

    private fun openSidePorts() {
        thread(isDaemon = true) {
            Thread.sleep(150) // the client has to keep trying
            val events = ServerSocket(eventPort, 1, InetAddress.getLoopbackAddress()).also { sockets += it }
            val video = ServerSocket(liveViewPort, 1, InetAddress.getLoopbackAddress()).also { sockets += it }
            try {
                eventSocket = events.accept().also { sockets += it }
                var frame = 0
                while (!closed) {
                    val socket = video.accept().also { sockets += it }
                    liveViewSocket = socket
                    try {
                        while (!closed) {
                            Thread.sleep(20)
                            if (!remoteOpen) continue
                            val jpeg = frameExif + jpeg(2000 - frameExif.size, frame)
                            val packet = LeWriter().i32(18 + jpeg.size).i32(0).i32(frame++).i32(0).u16(0).bytes(jpeg).toByteArray()
                            socket.getOutputStream().write(packet)
                        }
                    } catch (_: IOException) {
                        // Dropped; the client may come back.
                    }
                }
            } catch (_: IOException) {
                // Closed.
            }
        }
    }

    companion object {
        /** Below the range the system hands out on its own, since it is only bound later. */
        private fun freePort(): Int {
            while (true) {
                val port = Random.nextInt(20_000, 45_000)
                try {
                    ServerSocket(port, 1, InetAddress.getLoopbackAddress()).close()
                    return port
                } catch (_: IOException) {
                    // Taken.
                }
            }
        }

        /** Not decodable, but starts and ends like a JPEG and differs by [seed]. */
        fun jpeg(size: Int, seed: Int) = ByteArray(size) { (it * 31 + seed).toByte() }.also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
            it[2] = 0xFF.toByte()
            it[size - 2] = 0xFF.toByte()
            it[size - 1] = 0xD9.toByte()
        }
    }
}
