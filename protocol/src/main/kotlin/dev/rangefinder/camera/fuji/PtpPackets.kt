// Packet layouts from petabyt/fudge (libfuji/lib/fujiptp.h, data.c) and gphoto/libgphoto2 (fujiptpip.c).
package dev.rangefinder.camera.fuji

/** Bounds-checked little-endian reader. Running off the end throws [MalformedPacket]. */
internal class LeReader(private val bytes: ByteArray, start: Int = 0, private val end: Int = bytes.size) {
    var position = start
        private set
    val remaining get() = end - position

    fun u8(): Int {
        if (remaining < 1) throw MalformedPacket("Ran out of data at $position of $end")
        return bytes[position++].toInt() and 0xFF
    }

    fun u16(): Int = u8() or (u8() shl 8)
    fun i32(): Int = u16() or (u16() shl 16)
    fun u32(): Long = i32().toLong() and 0xFFFF_FFFFL

    /** Unsigned value of [size] bytes. */
    fun unsigned(size: Int): Long {
        var value = 0L
        repeat(size) { value = value or (u8().toLong() shl (8 * it)) }
        return value
    }

    /** PTP string: a count of UTF-16 units including the terminator, then the units. */
    fun string(): String {
        val units = u8()
        return buildString { repeat(units) { append(u16().toChar()) } }.trimEnd('\u0000')
    }

    fun rest(): ByteArray = bytes.copyOfRange(position, end).also { position = end }
}

internal class MalformedPacket(message: String) : Exception(message)

internal class LeWriter {
    private val out = java.io.ByteArrayOutputStream()

    fun u8(value: Int) = apply { out.write(value) }
    fun u16(value: Int) = u8(value and 0xFF).u8(value ushr 8 and 0xFF)
    fun i32(value: Int) = u16(value and 0xFFFF).u16(value ushr 16)
    fun bytes(value: ByteArray) = apply { out.write(value, 0, value.size) }

    fun unsigned(value: Long, size: Int) = apply { repeat(size) { u8((value ushr (8 * it)).toInt() and 0xFF) } }

    fun string(value: String) = apply {
        if (value.isEmpty()) {
            u8(0)
        } else {
            u8(value.length + 1)
            value.forEach { u16(it.code) }
            u16(0)
        }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Everything after the Fuji handshake uses the USB container layout over TCP:
 * length (4), type (2), code (2), transaction id (4), then parameters or data.
 */
internal class PtpContainer(val type: Int, val code: Int, val transaction: Int, val payload: ByteArray) {
    fun params(): List<Int> = LeReader(payload).run { List(payload.size / 4) { i32() } }

    fun encode(): ByteArray = LeWriter()
        .i32(HEADER + payload.size).u16(type).u16(code).i32(transaction).bytes(payload)
        .toByteArray()

    companion object {
        const val HEADER = 12
        const val COMMAND = 1
        const val DATA = 2
        const val RESPONSE = 3
        const val EVENT = 4

        fun command(code: Int, transaction: Int, params: List<Int>) = PtpContainer(
            COMMAND, code, transaction,
            LeWriter().apply { params.forEach { i32(it) } }.toByteArray(),
        )

        /** [body] is the packet without its length field. */
        fun decode(body: ByteArray): PtpContainer = LeReader(body).run {
            PtpContainer(u16(), u16(), i32(), rest())
        }
    }
}

internal object Handshake {
    private const val PACKET_SIZE = 82
    private const val PROTOCOL_VERSION = 0x8F53E4F2.toInt()
    private const val INIT_COMMAND_REQUEST = 1
    private const val INIT_COMMAND_ACK = 2
    private const val INIT_FAIL = 5

    /** 27 UTF-16 units, the last of which must stay zero. */
    private const val MAX_NAME = 26

    /** Always 82 bytes: some bodies drop the connection when the request has any other size. */
    fun request(guid: ByteArray, name: String): ByteArray {
        require(guid.size == 16) { "clientGuid must be 16 bytes" }
        val packet = LeWriter().i32(PACKET_SIZE).i32(INIT_COMMAND_REQUEST).i32(PROTOCOL_VERSION).bytes(guid)
        name.take(MAX_NAME).forEach { packet.u16(it.code) }
        return packet.toByteArray().copyOf(PACKET_SIZE)
    }

    sealed interface Reply {
        data class Accepted(val cameraName: String) : Reply
        data class Failed(val reason: Int) : Reply
    }

    /** [body] is the packet without its length field. */
    fun parseReply(body: ByteArray): Reply = LeReader(body).run {
        when (val type = i32()) {
            INIT_COMMAND_ACK -> {
                repeat(5) { i32() } // connection number and camera GUID
                Reply.Accepted(buildString { while (remaining >= 2) append(u16().toChar()) }.substringBefore('\u0000'))
            }
            INIT_FAIL -> Reply.Failed(if (remaining >= 4) i32() else 0)
            else -> throw MalformedPacket("Unexpected handshake reply type $type")
        }
    }
}

/** One entry of the [Prop.EVENTS] list: a property and its new value. */
internal data class PropChange(val code: Int, val value: Long)

/** Entries of six bytes after a 16-bit count. A quiet camera sends a zero count or nothing. */
internal fun parsePropChanges(payload: ByteArray): List<PropChange> {
    if (payload.isEmpty()) return emptyList()
    val reader = LeReader(payload)
    return List(reader.u16()) { PropChange(reader.u16(), reader.u32()) }
}

internal data class ObjectInfo(
    val format: Int,
    val size: Long,
    val width: Int,
    val height: Int,
    val fileName: String,
    /** `yyyyMMddTHHmmss`, or empty. */
    val dateCreated: String,
    val keywords: String = "",
)

internal fun parseObjectInfo(payload: ByteArray): ObjectInfo = LeReader(payload).run {
    i32() // storage id
    val format = u16()
    u16() // protection
    val size = u32()
    u16() // thumbnail format
    i32() // thumbnail size
    i32() // thumbnail width
    i32() // thumbnail height
    val width = i32()
    val height = i32()
    i32() // bit depth
    i32() // parent
    u16() // association type
    i32() // association description
    i32() // sequence number
    val name = string()
    fun more() = if (remaining > 0) string() else ""
    val created = more()
    more() // modification date
    ObjectInfo(format, size, width, height, name, created, keywords = more())
}

/** One property as described by [Op.GET_PROPERTY_DESCRIPTORS]. Values are unsigned, as on the wire. */
internal data class PropDescriptor(
    val code: Int,
    val type: Int,
    val writable: Boolean,
    val current: Long,
    /** Allowed values in camera order; empty when the camera gives a range or nothing. */
    val values: List<Long>,
    val range: ValueRange?,
) {
    data class ValueRange(val min: Long, val max: Long, val step: Long)
}

/** Bytes per value of a PTP integer type, or null for arrays and strings. */
internal fun ptpTypeSize(type: Int): Int? = when (type) {
    1, 2 -> 1
    3, 4 -> 2
    5, 6 -> 4
    7, 8 -> 8
    else -> null
}

/**
 * A 32-bit count, then entries that each start with their own length (length field included).
 * Entries that cannot be read are reported to [onSkipped] and left out.
 */
internal fun parsePropDescriptors(
    payload: ByteArray,
    onSkipped: (entry: ByteArray, why: String) -> Unit = { _, _ -> },
): List<PropDescriptor> {
    if (payload.size < 4) return emptyList()
    val result = mutableListOf<PropDescriptor>()
    // The count is only a hint: the entries themselves say where they end.
    var position = 4
    while (position + 4 <= payload.size) {
        val length = LeReader(payload, position).i32()
        if (length < 8 || length > payload.size - position) {
            onSkipped(payload.copyOfRange(position, payload.size), "bad entry length $length")
            break
        }
        val end = position + length
        try {
            result += parseDescriptor(LeReader(payload, position + 4, end))
        } catch (e: MalformedPacket) {
            onSkipped(payload.copyOfRange(position, end), e.message.orEmpty())
        }
        position = end
    }
    return result
}

private fun parseDescriptor(reader: LeReader): PropDescriptor = with(reader) {
    val code = u16()
    val type = u16()
    val size = ptpTypeSize(type) ?: throw MalformedPacket("type ${hex(type)} of ${hex(code)}")
    val writable = u8() == 1
    unsigned(size) // factory default
    val current = unsigned(size)
    val form = if (remaining > 0) u8() else 0
    PropDescriptor(
        code, type, writable, current,
        values = if (form == 2) List(u16()) { unsigned(size) } else emptyList(),
        range = if (form == 1) PropDescriptor.ValueRange(unsigned(size), unsigned(size), unsigned(size)) else null,
    )
}

/** The first JPEG in [data] when it starts within the first [within] bytes, else null. */
internal fun jpegFrom(data: ByteArray, within: Int = 64): ByteArray? {
    for (i in 0..minOf(within, data.size - 3)) {
        if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte() && data[i + 2] == 0xFF.toByte()) {
            return if (i == 0) data else data.copyOfRange(i, data.size)
        }
    }
    return null
}
