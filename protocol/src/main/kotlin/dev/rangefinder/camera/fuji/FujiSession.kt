// Session behaviour from petabyt/fudge (libfuji/lib/fuji.c) and its logs of real cameras.
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.DisconnectReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.IOException
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * An open command connection: operations, properties and the event list.
 *
 * Except for [exclusive] and [end], every function assumes the caller is inside [exclusive]
 * (or is the connector, which has the session to itself).
 */
internal class FujiSession(
    private val connection: PtpConnection,
    val config: FujiConfig,
    val log: (String) -> Unit,
    val timing: (String) -> Unit = {},
) {
    private val mutex = Mutex()

    /** Lives as long as the connection. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _disconnected = MutableStateFlow<DisconnectReason?>(null)
    val disconnected: StateFlow<DisconnectReason?> = _disconnected.asStateFlow()

    /** Last value of every property the camera has reported through its event list. */
    val props: MutableMap<Int, Long> = ConcurrentHashMap()

    /** Called with each non-empty batch of property changes, inside the lock. */
    var onChanges: (List<PropChange>) -> Unit = {}

    /** Called once, when the session has ended for whatever reason. */
    @Volatile
    var onEnd: () -> Unit = {}

    private var lastBatch: List<PropChange>? = null

    /** Properties that are read regularly. */
    val polled: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /** Properties the camera did not tell when asked, or was asked once out of curiosity. Not worth asking again. */
    val askedInVain: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val lastReads = HashMap<Int, String>()

    private val sockets = CopyOnWriteArrayList<Socket>()

    val lastTransaction get() = connection.lastTransaction

    /** Set when the app is closing, so that a long transfer gives up the connection. */
    @Volatile
    var closing = false

    /** Runs [block] with the connection to itself. Not reentrant. */
    suspend fun <T> exclusive(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureOpen()
            block()
        }
    }

    /** Like [exclusive], but gets in while [closing] is keeping everyone else out. */
    suspend fun exclusiveToClose(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            closing = false
            block()
        }
    }

    fun ensureOpen() {
        if (closing || disconnected.value != null) throw CameraException.Io("The camera connection is closed")
    }

    /**
     * Sends one operation and returns whatever the camera answers.
     *
     * A transaction that has started always runs to its end, because abandoning it would leave the
     * stream out of sync. Cancellation takes effect right after, except with [abortable], where it
     * ends the whole session. An operation that is only a try goes without being [patient]: it is not
     * sent again if the camera ignores it. Exceptions from [onBytes] are thrown after the transaction.
     */
    suspend fun transact(
        op: Int,
        vararg params: Int,
        data: ByteArray? = null,
        idle: Duration = config.replyTimeout,
        abortable: Boolean = false,
        patient: Boolean = true,
        onBytes: ((received: Int, total: Int) -> Unit)? = null,
    ): PtpReply {
        ensureOpen()
        currentCoroutineContext().ensureActive()
        val list = params.toList()
        if (isPoll(op, list)) {
            // One ignored poll is no reason to give up a session that took this long to set up.
            val reply = sendOnce(op, list, data, idle, abortable, onBytes)
                ?: sendOnce(op, list, data, config.optionalReplyTimeout, abortable, onBytes)
                ?: throw fatal(IOException("The camera stopped answering"))
            currentCoroutineContext().ensureActive()
            return reply
        }
        val reply = sendOnce(op, list, data, idle, abortable, onBytes)
            // Newer bodies silently ignore an operation now and then. Reading the event list both
            // tells whether the camera is still there and gets it to listen again.
            ?: run {
                pollEvents()
                if (patient && op in Op.repeatable) sendOnce(op, list, data, idle, abortable, onBytes) else null
            }
            ?: throw CameraException.Unsupported("The camera ignored ${Op.name(op)}")
        currentCoroutineContext().ensureActive()
        return reply
    }

    /** [transact], but anything other than OK throws [CameraException.Rejected]. */
    suspend fun request(
        op: Int,
        vararg params: Int,
        data: ByteArray? = null,
        idle: Duration = config.replyTimeout,
        patient: Boolean = true,
        onBytes: ((received: Int, total: Int) -> Unit)? = null,
    ): PtpReply = transact(op, *params, data = data, idle = idle, patient = patient, onBytes = onBytes)
        .also { if (it.code != Rc.OK) throw rejected(op, it.code) }

    fun rejected(op: Int, code: Int) =
        CameraException.Rejected(code, "The camera answered ${Op.name(op)} with ${Rc.name(code)}")

    /** Null when the camera sent nothing at all. Every other failure ends the session. */
    private suspend fun sendOnce(
        op: Int,
        params: List<Int>,
        data: ByteArray?,
        idle: Duration,
        abortable: Boolean,
        onBytes: ((Int, Int) -> Unit)?,
    ): PtpReply? {
        val job = currentCoroutineContext()
        var callbackFailure: Throwable? = null
        val guarded = onBytes?.let { callback ->
            { received: Int, total: Int ->
                if (callbackFailure == null) {
                    try {
                        callback(received, total)
                    } catch (e: Throwable) {
                        callbackFailure = e
                    }
                }
            }
        }
        val description = describe(op, params, data)
        val isPoll = isPoll(op, params)
        val started = TimeSource.Monotonic.markNow()
        val reply = withContext(Dispatchers.IO + NonCancellable) {
            try {
                connection.transact(op, params, data, idle, { abortable && !job.isActive }, guarded)
            } catch (e: NoReply) {
                log("$description -> no reply")
                null
            } catch (e: ReadAborted) {
                end(DisconnectReason.ClosedByApp)
                null
            } catch (e: IOException) {
                log("$description -> $e")
                throw fatal(e)
            } catch (e: MalformedPacket) {
                log("$description -> $e")
                throw fatal(e)
            }
        }
        val took = started.elapsedNow()
        // File transfers take as long as the files are big.
        if (took > config.slow && op != Op.GET_PARTIAL_OBJECT) {
            timing("slow: $description took ${took.inWholeMilliseconds} ms${if (reply == null) ", no reply" else ""}")
        }
        job.ensureActive()
        // Event polls are logged by pollEvents, and only when they bring something new.
        if (reply != null && (!isPoll || reply.code != Rc.OK)) {
            val line = "$description -> ${Rc.name(reply.code)}${describeReply(op, reply)}"
            // Nor are values that are read over and over worth more than a line per change.
            val repeated = op == Op.GET_PROP && lastReads.put(params.first(), line) == line && params.first() in polled
            if (!repeated) log(line)
        }
        callbackFailure?.let { throw it }
        return reply
    }

    private fun isPoll(op: Int, params: List<Int>) = op == Op.GET_PROP && params.first() == Prop.EVENTS

    private fun describe(op: Int, params: List<Int>, data: ByteArray?): String {
        val isProperty = op == Op.GET_PROP || op == Op.SET_PROP
        val arguments = params.joinToString(",") { if (isProperty) hex(it) else hex(it.toLong() and 0xFFFF_FFFFL) }
        val value = data?.let { " = ${valueText(it)}" }.orEmpty()
        return "${Op.name(op)} $arguments$value"
    }

    private fun describeReply(op: Int, reply: PtpReply): String = when {
        op == Op.GET_PROP -> " ${valueText(reply.data)}"
        reply.data.isNotEmpty() -> " ${reply.data.size} bytes"
        reply.params.isNotEmpty() -> " " + reply.params.joinToString(",") { hex(it) }
        else -> ""
    }

    private fun valueText(data: ByteArray): String = when (data.size) {
        0 -> "(empty)"
        1, 2, 4 -> "0x${hex(LeReader(data).unsigned(data.size))} (${data.size}b)"
        else -> hexDump(data, 64)
    }

    /** Ends the session because of [cause] and returns what to throw. */
    private fun fatal(cause: Exception): CameraException {
        val exception = when (cause) {
            is MalformedPacket -> CameraException.Protocol("The camera sent something unreadable", cause)
            else -> CameraException.Io(cause.message ?: "Connection failed", cause)
        }
        // A camera that is switched off mid-sentence resets the connection instead of closing it.
        val closed = cause is EOFException ||
            cause is SocketException && listOf("reset", "Broken pipe").any { it in cause.message.orEmpty() }
        end(if (closed) DisconnectReason.ClosedByCamera else DisconnectReason.Failed(exception))
        return exception
    }

    /** Closes the connection and everything that depends on it. Only the first reason counts. */
    fun end(reason: DisconnectReason) {
        if (_disconnected.compareAndSet(null, reason)) {
            log("session ended: $reason")
            connection.close()
            sockets.forEach { it.closeQuietly() }
            scope.cancel()
            onEnd()
        }
    }

    /** Hands [socket] to the session, which closes it when it ends (at once if it already has). */
    fun adopt(socket: Socket) {
        sockets += socket
        if (disconnected.value != null) socket.closeQuietly()
    }

    fun release(socket: Socket) {
        sockets -= socket
        socket.closeQuietly()
    }

    // ---- Properties -----------------------------------------------------------------------------

    suspend fun getProp(code: Int, idle: Duration = config.replyTimeout, patient: Boolean = true): ByteArray =
        request(Op.GET_PROP, code, idle = idle, patient = patient).data

    /** An integer property, or null when the camera does not have it. */
    suspend fun getInt(code: Int, idle: Duration = config.replyTimeout, patient: Boolean = true): Long? = try {
        // Bodies answer OK with no data for properties they do not know.
        getProp(code, idle, patient).let { if (it.size in setOf(1, 2, 4)) LeReader(it).unsigned(it.size) else null }
    } catch (_: CameraException.Rejected) {
        null
    } catch (_: CameraException.Unsupported) {
        null
    }

    suspend fun setProp(code: Int, value: Long, size: Int) {
        request(Op.SET_PROP, code, data = encodeValue(value, size))
    }

    fun encodeValue(value: Long, size: Int): ByteArray = LeWriter().unsigned(value, size).toByteArray()

    /** Sets a property the session can live without. Returns whether the camera took it. */
    suspend fun trySetProp(code: Int, value: Long, size: Int): Boolean = attempt { setProp(code, value, size) } != null

    /** Runs a step the session can live without; null if the camera refuses or ignores it. */
    suspend fun <T : Any> attempt(step: suspend () -> T): T? = try {
        step()
    } catch (e: CameraException.Rejected) {
        log("  going on without: ${e.message}")
        null
    } catch (e: CameraException.Unsupported) {
        log("  going on without: ${e.message}")
        null
    }

    // ---- Events ---------------------------------------------------------------------------------

    /** Reads and applies the list of changed properties. Also what keeps the connection alive. */
    suspend fun pollEvents(idle: Duration = config.replyTimeout): List<PropChange> {
        val reply = transact(Op.GET_PROP, Prop.EVENTS, idle = idle)
        if (reply.code != Rc.OK) return emptyList()
        val changes = try {
            parsePropChanges(reply.data)
        } catch (e: MalformedPacket) {
            log("unreadable event list (${e.message}): ${hexDump(reply.data)}")
            return emptyList()
        }
        if (changes.isEmpty()) return changes
        // In remote mode the camera repeats the full list on every read.
        if (changes != lastBatch) {
            log("events: " + changes.joinToString(" ") { "${hex(it.code)}=${hex(it.value)}" })
            lastBatch = changes
        }
        changes.forEach { props[it.code] = it.value }
        onChanges(changes)
        return changes
    }

    /** Says goodbye and closes. Never throws. */
    suspend fun closePolitely() {
        if (disconnected.value == null) {
            try {
                sendOnce(Op.CLOSE_SESSION, emptyList(), null, config.closeTimeout, false, null)
                withContext(Dispatchers.IO) { connection.sayGoodbye() }
            } catch (e: CameraException) {
                log("closing: ${e.message}")
            } catch (e: IOException) {
                log("closing: $e")
            }
        }
        end(DisconnectReason.ClosedByApp)
    }
}
