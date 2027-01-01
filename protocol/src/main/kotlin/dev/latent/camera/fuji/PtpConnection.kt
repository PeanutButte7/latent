package dev.latent.camera.fuji

import java.io.EOFException
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.time.Duration
import kotlin.time.TimeSource

internal class PtpReply(val code: Int, val params: List<Int>, val data: ByteArray)

/** The camera sent nothing at all in time. The byte stream is still in sync. */
internal class NoReply(message: String) : Exception(message)

/** The caller was cancelled during a read. The byte stream is no longer in sync. */
internal class ReadAborted : IOException("Cancelled")

/**
 * Reads length-prefixed packets from one of the camera's sockets. Blocking; every read wakes at
 * least every [SLICE_MS] to check its deadline and [aborted], so no read can hang.
 */
internal class PacketReader(private val socket: Socket) {
    private val input = socket.getInputStream()
    private val lengthField = ByteArray(4)

    /**
     * Returns a packet without its length field. [idle] is how long the camera may stay silent,
     * not a limit on the whole packet. Throws [NoReply] if not a single byte arrives.
     */
    fun read(
        idle: Duration,
        maxLength: Int,
        aborted: () -> Boolean = { false },
        onBytes: ((received: Int, total: Int) -> Unit)? = null,
    ): ByteArray {
        fill(lengthField, idle, aborted, nothingYet = true, onBytes = null)
        val length = LeReader(lengthField).u32()
        if (length < 8 || length > maxLength) throw MalformedPacket("Packet length $length (${hexDump(lengthField)})")
        val body = ByteArray(length.toInt() - 4)
        fill(body, idle, aborted, nothingYet = false, onBytes)
        return body
    }

    private fun fill(
        target: ByteArray,
        idle: Duration,
        aborted: () -> Boolean,
        nothingYet: Boolean,
        onBytes: ((Int, Int) -> Unit)?,
    ) {
        socket.soTimeout = SLICE_MS
        var filled = 0
        var lastByte = TimeSource.Monotonic.markNow()
        while (filled < target.size) {
            if (aborted()) throw ReadAborted()
            val count = try {
                input.read(target, filled, target.size - filled)
            } catch (_: SocketTimeoutException) {
                if (lastByte.elapsedNow() < idle) continue
                if (nothingYet && filled == 0) throw NoReply("No reply within $idle")
                throw SocketTimeoutException("The camera stopped in the middle of a packet")
            }
            if (count < 0) throw EOFException("The camera closed the connection")
            filled += count
            lastByte = TimeSource.Monotonic.markNow()
            onBytes?.invoke(filled, target.size)
        }
    }

    private companion object {
        const val SLICE_MS = 100
    }
}

/** Command socket: one blocking transaction at a time. Callers serialise access. */
internal class PtpConnection(private val socket: Socket, private val log: (String) -> Unit) {
    private val reader = PacketReader(socket)
    private val output = socket.getOutputStream()

    // Fuji's apps number the first transaction 1, where the PTP standard says 0.
    private var nextTransaction = 1

    /** Transactions given up on; a late answer to one of these must not be taken for a newer one. */
    private val abandoned = mutableSetOf<Int>()

    /** Id of the most recent transaction, which some later operations refer to. */
    val lastTransaction get() = nextTransaction - 1

    fun handshake(request: ByteArray, idle: Duration, aborted: () -> Boolean): Handshake.Reply {
        output.write(request)
        return Handshake.parseReply(reader.read(idle, MAX_HANDSHAKE, aborted))
    }

    fun transact(
        op: Int,
        params: List<Int>,
        data: ByteArray?,
        idle: Duration,
        aborted: () -> Boolean = { false },
        onBytes: ((received: Int, total: Int) -> Unit)? = null,
    ): PtpReply {
        val id = nextTransaction++
        output.write(PtpContainer.command(op, id, params).encode())
        if (data != null) output.write(PtpContainer(PtpContainer.DATA, op, id, data).encode())
        var received: ByteArray? = null
        while (true) {
            val packet = try {
                next(idle, aborted, onBytes)
            } catch (e: NoReply) {
                if (received != null) throw SocketTimeoutException("Data for ${Op.name(op)} came without a response")
                abandoned += id
                throw e
            }
            if (packet.transaction != id) {
                if (packet.transaction in abandoned) {
                    log("late packet for #${packet.transaction} dropped (type ${packet.type}, ${hex(packet.code)})")
                    continue
                }
                log("reply to #$id carries #${packet.transaction}")
            }
            when (packet.type) {
                PtpContainer.DATA -> received = packet.payload
                PtpContainer.RESPONSE -> return PtpReply(packet.code, packet.params(), received ?: ByteArray(0))
                else -> log("unexpected packet type ${packet.type} ${hex(packet.code)}: ${hexDump(packet.payload)}")
            }
        }
    }

    private fun next(idle: Duration, aborted: () -> Boolean, onBytes: ((Int, Int) -> Unit)?): PtpContainer {
        val body = reader.read(idle, MAX_PACKET, aborted) { received, total ->
            // Skip command-sized packets: progress is only interesting for data.
            if (total > PROGRESS_FROM) onBytes?.invoke((received - HEADER_REST).coerceAtLeast(0), total - HEADER_REST)
        }
        // UNVERIFIED: this 8-byte packet is what clients send to say goodbye. fuji-cam-wifi-tool notes
        // the camera sends it too, for "an error or busy". Check the trace for when it appears.
        if (body.contentEquals(GOODBYE_BODY)) throw EOFException("The camera said goodbye")
        return PtpContainer.decode(body)
    }

    /** Tells the camera we are leaving. It does not answer. */
    fun sayGoodbye() = output.write(LeWriter().i32(8).bytes(GOODBYE_BODY).toByteArray())

    fun close() = socket.closeQuietly()

    private companion object {
        const val MAX_HANDSHAKE = 1024

        /** Far more than any answer, files being read in pieces, yet little enough for a phone to set aside. */
        const val MAX_PACKET = 16 * 1024 * 1024
        const val PROGRESS_FROM = 1024
        const val HEADER_REST = PtpContainer.HEADER - 4
        val GOODBYE_BODY = ByteArray(4) { 0xFF.toByte() }
    }
}

internal fun Socket.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // Nothing useful to do about a socket that will not close.
    }
}
